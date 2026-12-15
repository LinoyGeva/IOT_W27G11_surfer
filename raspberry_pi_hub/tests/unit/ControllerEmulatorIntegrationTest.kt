package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateReading
import org.aerovision.hub.vakaros_atlas.AtlasSample
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.Instant

/** Opt-in synthetic end-to-end check. Invoked only by cloud/npm run test:controller. */
class ControllerEmulatorIntegrationTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun durableKotlinQueueReplaysIntoFirebaseAfterOfflineStopResponseLossAndAccountSwitch() {
        assumeTrue(System.getenv("AEROVISION_CONTROLLER_E2E") == "1")
        check(System.getenv("GCLOUD_PROJECT") == "demo-aerovision-test")
        check(System.getenv("FIRESTORE_EMULATOR_HOST") == "127.0.0.1:8180")
        val endpoints = ControllerEndpoints("http://127.0.0.1:5101/demo-aerovision-test/europe-west1/api/api/v1", "http://127.0.0.1:9199")
        val network = UrlControllerTransport()
        val credentials = MemoryControllerCredentials()
        val auth = ControllerAuth(endpoints, network, credentials)
        val email = System.getenv("AEROVISION_TEST_EMAIL")!!
        val otherEmail = System.getenv("AEROVISION_TEST_OTHER_EMAIL")!!
        val password = System.getenv("AEROVISION_TEST_PASSWORD")!!
        val firstOwner = auth.signIn(email, password).ownerId
        auth.token(firstOwner, force = true) // Exercise the actual Auth Emulator refresh endpoint.
        val file = folder.newFile()
        var store = RecordingStore(JdbcRecordingDatabase(file))
        val at = Instant.now().minusSeconds(120)
        val session = store.start(firstOwner, RecordingMode.LIVE, at, 1)
        val hr = RecordedSamples.heartRate(HeartRateReading(120, true, null, listOf(501.5, 498.25)))
        repeat(75) { store.append(session, "heart_rate", at.plusSeconds(it.toLong()), hr) }
        val atlas = RecordedSamples.atlas(AtlasSample(357.5f, -4.5f, null, null, 0f, 12.5f, 12))
        val atlasId = store.append(session, "atlas", at.plusSeconds(80), atlas)
        val stopAt = at.plusSeconds(90)
        store.stop(session.sessionId, stopAt)
        val initial = store.pending()
        var offline = true
        var dropResponse = true
        var endedEarly = false
        val transport = ControllerTransport { method, url, body, token, form ->
            if (offline) throw IOException("Synthetic offline")
            val response = network.send(method, url, body, token, form)
            if (method == "PUT" && !url.endsWith("/end") && response.status == 200 && !endedEarly) {
                val end = initial.single { it.kind == "end" }.payload
                assertEquals(200, network.send("PUT", endpoints.api + "/controller/sessions/${session.sessionId}/end", end, token, false).status)
                endedEarly = true // All following samples arrive after the server's ended_at is set.
            }
            if (url.endsWith("/samples") && response.status == 200 && dropResponse) {
                dropResponse = false; throw IOException("Synthetic lost response after real backend commit")
            }
            response
        }
        var clock = System.currentTimeMillis()
        var sync = ControllerSync(store, auth, endpoints, transport, clock = { clock }, jitter = { 1.0 })
        sync.pass(); assertEquals(initial, store.pending())
        offline = false; sync.networkAvailable(); sync.pass()
        val persisted = RecordingUploads(store).next(firstOwner)!!
        assertEquals("samples", persisted.kind)
        store.close(); store = RecordingStore(JdbcRecordingDatabase(file))
        assertEquals(persisted, RecordingUploads(store).next(firstOwner))
        clock += 5000
        sync = ControllerSync(store, ControllerAuth(endpoints, network, credentials), endpoints, transport, clock = { clock })
        repeat(5) { sync.pass() }
        assertEquals(0L, store.stats().pending)
        fun samples(stream: String): List<JSONObject> {
            val result = network.send("GET", endpoints.api + "/sessions/${session.sessionId}/samples?stream=$stream&from=${at}&to=$stopAt", null, auth.token(firstOwner), false)
            assertEquals(200, result.status)
            val rows = JSONObject(result.body).getJSONArray("items")
            return (0 until rows.length()).map(rows::getJSONObject)
        }
        val heart = samples("heart_rate")
        assertEquals(75, heart.size)
        assertEquals(initial.filter { it.kind == "heart_rate" }.map { it.operationId }.toSet(), heart.map { it.getString("sample_id") }.toSet())
        val board = samples("atlas").single()
        assertEquals(atlasId, board.getString("sample_id"))
        assertEquals(0.0, board.getDouble("sog_mps"), 0.0)
        assertEquals(357.5, board.getDouble("trim_raw_deg"), 0.0)
        val me = network.send("GET", endpoints.api + "/sessions/${session.sessionId}", null, auth.token(firstOwner), false)
        assertEquals(stopAt.toEpochMilli(), Instant.parse(JSONObject(me.body).getJSONObject("session").getString("ended_at")).toEpochMilli())
        val old = store.start(firstOwner, RecordingMode.LIVE, at, 1)
        store.append(old, "heart_rate", at, hr); store.stop(old.sessionId, at)
        val secondOwner = auth.signIn(otherEmail, password).ownerId
        val second = store.start(secondOwner, RecordingMode.LIVE, at, 1)
        store.append(second, "heart_rate", at, hr); store.stop(second.sessionId, at)
        sync = ControllerSync(store, auth, endpoints, network)
        repeat(3) { sync.pass() }
        assertTrue(store.pending().isNotEmpty() && store.pending().all { it.ownerId == firstOwner })
        assertEquals(404, network.send("GET", endpoints.api + "/sessions/${session.sessionId}", null, auth.token(secondOwner), false).status)
        auth.signIn(email, password)
        repeat(3) { sync.pass() }
        assertEquals(0L, store.stats().pending)
        store.close()
    }
}
