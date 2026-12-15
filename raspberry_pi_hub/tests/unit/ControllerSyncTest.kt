package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateReading
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Synthetic accounts/readings only; no real Firebase project or hardware. */
internal class MemoryControllerCredentials(var value: ControllerAccount? = null) : ControllerCredentials {
    override fun load() = value
    override fun save(account: ControllerAccount) { value = account }
    override fun clear() { value = null }
}
internal fun syntheticAccount(owner: String) = ControllerAccount("synthetic-$owner", owner, "synthetic@example.test",
    "synthetic-id-token", "synthetic-refresh-token", Long.MAX_VALUE)
internal fun receipt(request: UploadRequest): String {
    val body = JSONObject(request.payload)
    val result = JSONObject().put("contract_version", 1).put("session_id", request.sessionId)
        .put("accepted_at", "2026-12-13T09:00:00Z")
    if (request.kind == "samples") {
        val samples = body.getJSONArray("samples")
        result.put("batch_id", request.id).put("stream", body.getString("stream"))
            .put("accepted_ids", JSONArray((0 until samples.length()).map { samples.getJSONObject(it).getString("sample_id") }))
            .put("existing_ids", JSONArray())
    } else result.put("operation", request.kind)
    return result.toString()
}

class ControllerSyncTest {
    @get:Rule val folder = TemporaryFolder()
    private val owner = "00000000-0000-4000-8000-000000000901"
    private val other = "00000000-0000-4000-8000-000000000902"
    private val endpoints = ControllerEndpoints("http://127.0.0.1:5101/demo-aerovision-test/europe-west1/api/api/v1", "http://127.0.0.1:9199")
    private val at = Instant.parse("2026-12-13T08:00:00Z")
    private val hr = RecordedSamples.heartRate(HeartRateReading(120, true, null, listOf(501.5)))
    private fun recording(store: RecordingStore, count: Int = 3, ownerId: String = owner): LocalRecording {
        val session = store.start(ownerId, RecordingMode.LIVE, at, 1)
        repeat(count) { store.append(session, "heart_rate", at.plusSeconds(it.toLong()), hr) }
        store.stop(session.sessionId, at.plusSeconds(count.toLong()))
        return session
    }
    private fun request(url: String, text: String): UploadRequest {
        val body = JSONObject(text)
        val kind = if (url.endsWith("/samples")) "samples" else if (url.endsWith("/end")) "end" else "start"
        return UploadRequest(if (kind == "samples") body.getString("batch_id") else "unused",
            body.getString("session_id"), owner, kind, text)
    }
    private fun auth(http: ControllerTransport, credentials: MemoryControllerCredentials = MemoryControllerCredentials(syntheticAccount(owner))) =
        ControllerAuth(endpoints, http, credentials)

    @Test fun offlineRestartAndLostResponseRetryTheExactPersistedBatchAndReclaimOnlyAcknowledgedData() {
        val file = folder.newFile()
        var store = RecordingStore(JdbcRecordingDatabase(file))
        recording(store, 75)
        val original = store.pending()
        var offline = true
        var loseResponse = true
        val remote = mutableSetOf<String>()
        val receipts = mutableMapOf<String, String>()
        val http = ControllerTransport { _, url, body, _, _ ->
            if (offline) throw IOException("Synthetic offline")
            val req = request(url, body!!)
            if (req.kind == "samples") {
                val values = JSONObject(body).getJSONArray("samples")
                repeat(values.length()) { remote += values.getJSONObject(it).getString("sample_id") }
                val reply = receipts.getOrPut(req.id) { receipt(req) }
                if (loseResponse) { loseResponse = false; throw IOException("Synthetic response lost after remote commit") }
                ControllerResponse(200, reply)
            } else ControllerResponse(200, receipt(req))
        }
        var sync = ControllerSync(store, auth(http), endpoints, http, clock = { 1000 }, jitter = { 1.0 })
        sync.pass()
        assertEquals(original, store.pending())
        offline = false
        sync.networkAvailable(); sync.pass()
        val queued = RecordingUploads(store).next(owner)!!
        assertEquals("samples", queued.kind)
        assertEquals(50, JSONObject(queued.payload).getJSONArray("samples").length())
        store.close()
        store = RecordingStore(JdbcRecordingDatabase(file))
        assertEquals(queued, RecordingUploads(store).next(owner))
        sync = ControllerSync(store, auth(http), endpoints, http, clock = { 5000 }, jitter = { 1.0 })
        repeat(3) { sync.pass() }
        assertEquals(original.filter { it.kind == "heart_rate" }.map { it.operationId }.toSet(), remote)
        assertEquals(0L, store.stats().pending)
        assertEquals(0L, store.stats().sampleBytes)
        assertEquals(0L, store.stats().sessions)
        store.close()
    }

    @Test fun malformedMissingDuplicateOrForeignReceiptsNeverConsumeAnySample() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            recording(store)
            val queue = RecordingUploads(store)
            val start = queue.next(owner)!!
            queue.acknowledge(start, receipt(start))
            val batch = queue.next(owner)!!
            val baseline = store.pending()
            val valid = JSONObject(receipt(batch))
            val ids = valid.getJSONArray("accepted_ids")
            val changes = listOf<(JSONObject) -> Unit>(
                { it.put("session_id", other) }, { it.put("batch_id", UUID.randomUUID().toString()) },
                { it.put("stream", "atlas") }, { it.put("accepted_ids", JSONArray()) },
                { it.put("existing_ids", JSONArray().put(ids.getString(0))) },
                { it.put("accepted_ids", JSONArray().put(ids.getString(0)).put(ids.getString(0))) },
                { it.put("accepted_at", "09:00") }, { it.put("contract_version", "1") },
                { it.put("extra", true) })
            for (change in changes) {
                val bad = JSONObject(valid.toString()); change(bad)
                assertThrows(Exception::class.java) { queue.acknowledge(batch, bad.toString()) }
                assertEquals(baseline, store.pending())
                assertEquals(batch, queue.next(owner))
            }
            queue.acknowledge(batch, valid.put("existing_ids", ids).put("accepted_ids", JSONArray()).toString())
            assertEquals(listOf("end"), store.pending().map { it.kind })
        }
    }

    @Test fun localAckTransactionFailureRetainsTheOriginalIntentAndSampleBudget() {
        val db = JdbcRecordingDatabase(folder.newFile())
        RecordingStore(db).use { store ->
            recording(store)
            val queue = RecordingUploads(store)
            val next = queue.next(owner)!!
            val baseline = store.stats()
            db.beforeExecute = { if (it.startsWith("UPDATE recording_usage")) error("Injected ack disk failure") }
            assertThrows(IllegalStateException::class.java) { queue.acknowledge(next, receipt(next)) }
            db.beforeExecute = null
            assertEquals(baseline, store.stats())
            assertEquals(next, queue.next(owner))
        }
    }

    @Test fun accountSwitchingNeverUploadsOtherOwnersOrSyntheticRecordings() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            val first = recording(store, ownerId = owner)
            val second = recording(store, ownerId = other)
            val synthetic = store.start(RecordingWorker.SYNTHETIC_OWNER, RecordingMode.SYNTHETIC, at, 1)
            store.stop(synthetic.sessionId, at)
            val sent = mutableListOf<String>()
            val http = ControllerTransport { _, url, body, _, _ ->
                val req = request(url, body!!); sent += req.sessionId
                ControllerResponse(200, receipt(req))
            }
            val credentials = MemoryControllerCredentials(syntheticAccount(other))
            ControllerSync(store, auth(http, credentials), endpoints, http).pass()
            assertTrue(sent.isNotEmpty() && sent.all { it == second.sessionId })
            assertTrue(store.pending().any { it.sessionId == first.sessionId })
            assertTrue(store.pending().any { it.mode == RecordingMode.SYNTHETIC })
            assertNull(RecordingUploads(store).next(other))
            assertNotNull(RecordingUploads(store).next(owner))
        }
    }

    @Test fun retryAfterSurvivesRestartAndNetworkWakeButTransientBackoffCanRetryOnReconnect() {
        val file = folder.newFile()
        var store = RecordingStore(JdbcRecordingDatabase(file))
        recording(store)
        var now = 1000L
        var calls = 0
        var rateLimited = true
        val http = ControllerTransport { _, url, body, _, _ ->
            calls++
            if (rateLimited) ControllerResponse(429, "{}", 120_000)
            else ControllerResponse(200, receipt(request(url, body!!)))
        }
        ControllerSync(store, auth(http), endpoints, http, clock = { now }, jitter = { 1.0 }).pass()
        assertEquals(121000L, RecordingUploads(store).retryAt(owner))
        store.close(); store = RecordingStore(JdbcRecordingDatabase(file))
        val sync = ControllerSync(store, auth(http), endpoints, http, clock = { now }, jitter = { 1.0 })
        sync.networkAvailable(); sync.pass()
        assertEquals(1, calls)
        now = 121000; rateLimited = false; sync.pass()
        assertEquals(0L, store.stats().pending)
        store.close()
    }

    @Test fun forbiddenOwnerStopsRetryingWhileConflictedSessionDoesNotBlockAnotherSession() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            val first = recording(store)
            val second = recording(store)
            var calls = 0
            var forbidden = false
            val http = ControllerTransport { _, url, body, _, _ ->
                calls++
                val req = request(url, body!!)
                when {
                    forbidden -> ControllerResponse(403, "{}")
                    req.sessionId == first.sessionId -> ControllerResponse(409, "{}")
                    else -> ControllerResponse(200, receipt(req))
                }
            }
            val sync = ControllerSync(store, auth(http), endpoints, http)
            repeat(3) { sync.pass() }
            assertTrue(store.pending().all { it.sessionId == first.sessionId })
            assertFalse(store.pending().any { it.sessionId == second.sessionId })
            assertTrue(RecordingUploads(store).blocked(owner))
            val heldCalls = calls
            sync.signedIn(); sync.pass()
            assertEquals(heldCalls, calls) // Reauthentication does not silently retry conflicts.
            forbidden = true; sync.retryHeld(); sync.pass()
            val stopped = calls
            repeat(3) { sync.networkAvailable(); sync.pass() }
            assertEquals(stopped, calls)
            assertTrue(store.stats().pending > 0)
        }
    }

    @Test fun expiredOrRejectedTokenRefreshesOnceAndRevalidatesTheOriginalSurferBeforeUpload() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            recording(store)
            var refreshed = 0
            var verified = 0
            val http = ControllerTransport { _, url, body, token, _ ->
                when {
                    url.contains("/token?") -> {
                        refreshed++
                        ControllerResponse(200, JSONObject().put("user_id", "synthetic-$owner").put("id_token", "synthetic-new-token")
                            .put("refresh_token", "synthetic-rotated-refresh").put("expires_in", "3600").toString())
                    }
                    url.endsWith("/me") -> {
                        verified++
                        ControllerResponse(200, JSONObject().put("email_verified", true).put("email", "synthetic@example.test")
                            .put("user", JSONObject().put("user_id", owner).put("user_type", "surfer")).toString())
                    }
                    token == "synthetic-id-token" -> ControllerResponse(401, "{}")
                    else -> ControllerResponse(200, receipt(request(url, body!!)))
                }
            }
            val credentials = MemoryControllerCredentials(syntheticAccount(owner))
            ControllerSync(store, auth(http, credentials), endpoints, http).pass()
            assertEquals(1, refreshed); assertEquals(1, verified)
            assertEquals("synthetic-rotated-refresh", credentials.value!!.refreshToken)
            assertEquals(0L, store.stats().pending)
            assertFalse(credentials.value.toString().contains("synthetic-new-token"))
        }
    }

    @Test fun changedOwnerOrRoleDuringRefreshCannotRelabelOrConsumePendingData() {
        for (wrongRole in listOf(true, false)) RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            recording(store)
            val baseline = store.pending()
            val http = ControllerTransport { _, url, _, _, _ -> when {
                url.contains("/token?") -> ControllerResponse(200, JSONObject().put("user_id", "synthetic-$owner")
                    .put("id_token", "synthetic-new").put("refresh_token", "synthetic-refresh").put("expires_in", "3600").toString())
                url.endsWith("/me") -> ControllerResponse(200, JSONObject().put("email_verified", true).put("email", "synthetic@example.test")
                    .put("user", JSONObject().put("user_id", if (wrongRole) owner else other)
                        .put("user_type", if (wrongRole) "coach" else "surfer")).toString())
                else -> ControllerResponse(401, "{}")
            } }
            val credentials = MemoryControllerCredentials(syntheticAccount(owner))
            ControllerSync(store, auth(http, credentials), endpoints, http).pass()
            assertEquals(owner, credentials.value!!.ownerId)
            assertEquals(baseline, store.pending())
            assertTrue(RecordingUploads(store).blocked(owner))
        }
    }

    @Test fun diskCaptureContinuesWhileTheNetworkRequestIsWaiting() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            val session = store.start(owner, RecordingMode.LIVE, at, 1)
            val wrote = CountDownLatch(1)
            val http = ControllerTransport { _, url, body, _, _ ->
                if (!url.endsWith("/samples") && !url.endsWith("/end")) {
                    Thread { store.append(session, "heart_rate", at.plusSeconds(1), hr); wrote.countDown() }.start()
                    assertTrue("HTTP held the recording database lock", wrote.await(3, TimeUnit.SECONDS))
                }
                ControllerResponse(200, receipt(request(url, body!!)))
            }
            ControllerSync(store, auth(http), endpoints, http).pass()
            assertEquals(0L, store.stats().pending)
            assertEquals(1L, store.stats().sessions) // Active metadata survives sample acknowledgment.
            store.stop(session.sessionId, at.plusSeconds(2))
        }
    }

    @Test fun requestByteLimitSplitsLargeRecordsWithoutChangingTheirIdsAndEndpointsRejectProduction() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            val session = store.start(owner, RecordingMode.LIVE, at, 1)
            repeat(3) { store.append(session, "motion", at, mapOf("acc" to null, "gyro" to null, "mag" to null,
                "source_timestamp_ns" to null, "source_clock" to "synthetic-${"x".repeat(70000)}")) }
            store.stop(session.sessionId, at)
            val queue = RecordingUploads(store)
            queue.next(owner)!!.also { queue.acknowledge(it, receipt(it)) }
            val first = queue.next(owner)!!
            assertEquals(1, JSONObject(first.payload).getJSONArray("samples").length())
            assertTrue(first.payload.toByteArray().size < 131072)
        }
        for (url in listOf("https://example.com/api/v1", "http://127.0.0.1:5001/aerovision-iot/europe-west1/api/api/v1"))
            assertThrows(IllegalArgumentException::class.java) { ControllerEndpoints(url, endpoints.auth) }
        for (host in listOf("10.0.0.1.example.com", "example.127.0.0.1", "010.0.0.1", "192.168.999.1"))
            assertThrows(IllegalArgumentException::class.java) { ControllerEndpoints.local(host) }
    }
}
