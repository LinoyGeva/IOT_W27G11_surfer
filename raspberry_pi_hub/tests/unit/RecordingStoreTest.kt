package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateReading
import org.aerovision.hub.vakaros_atlas.AtlasSample
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.DriverManager
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Executes the production SQL against an on-disk SQLite database, without Android/hardware. */
internal class JdbcRecordingDatabase(file: File) : RecordingDatabase {
    private val connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
    var beforeExecute: ((String) -> Unit)? = null
    val closed = CountDownLatch(1)
    init { execute("PRAGMA foreign_keys=ON"); execute("PRAGMA synchronous=FULL") }
    override fun execute(sql: String, vararg args: Any?) {
        beforeExecute?.invoke(sql)
        connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeUpdate()
        }
    }
    override fun query(sql: String, vararg args: String): List<List<String?>> =
        connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, value -> statement.setString(index + 1, value) }
            statement.executeQuery().use { rows -> buildList {
                while (rows.next()) add((1..rows.metaData.columnCount).map(rows::getString))
            } }
        }
    override fun <T> transaction(action: () -> T): T {
        connection.autoCommit = false
        return try { action().also { connection.commit() } }
        catch (error: Throwable) { connection.rollback(); throw error }
        finally { connection.autoCommit = true }
    }
    override fun close() { connection.close(); closed.countDown() }
}

class RecordingStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val owner = "00000000-0000-4000-8000-000000000901"
    private val at = Instant.parse("2026-12-13T08:00:00Z")
    private val hr = RecordedSamples.heartRate(HeartRateReading(120, true, null, listOf(501.5, 498.25)))

    @Test fun offlineStartSamplesStopAndReopenKeepExactIdsPayloadsAndOwner() {
        val file = folder.newFile()
        val db = JdbcRecordingDatabase(file)
        val store = RecordingStore(db)
        val session = store.start(owner, RecordingMode.LIVE, at, 100)
        val first = store.append(session, "heart_rate", at.plusNanos(1), hr)
        val atlas = RecordedSamples.atlas(AtlasSample(357.5f, -4.5f, null, null, 0f, 12.5f, 12))
        store.append(session, "atlas", at.plusSeconds(1), atlas)
        store.append(session, "motion", at.plusSeconds(1), mapOf(
            "acc" to JSONObject().put("x", 0).put("y", -0.5).put("z", 9.81),
            "gyro" to null, "mag" to null, "source_timestamp_ns" to "9007199254740993",
            "source_clock" to "device_monotonic"))
        store.stop(session.sessionId, at.plusSeconds(2))
        val pending = store.pending()
        assertEquals(listOf("start", "heart_rate", "atlas", "motion", "end"), pending.map { it.kind })
        assertEquals(first, pending[1].operationId)
        assertTrue(pending.all { it.ownerId == owner && it.mode == RecordingMode.LIVE })
        assertEquals("2026-12-13T08:00:00.000000001Z", JSONObject(pending[1].payload).getString("received_at"))
        val sample = JSONObject(pending[2].payload)
        assertEquals(357.5, sample.getDouble("trim_raw_deg"), 0.0) // Raw, not the HUD's -2.5.
        assertEquals(0.0, sample.getDouble("sog_mps"), 0.0)
        assertTrue(sample.isNull("latitude"))
        assertEquals(12.5, sample.getDouble("heading_deg"), 0.0)
        val evidence = File("build/reports/recording-contract.json")
        evidence.parentFile.mkdirs()
        evidence.writeText(JSONObject().put("input_mode", "synthetic")
            .put("records", org.json.JSONArray(pending.map { JSONObject().put("kind", it.kind)
                .put("payload", JSONObject(it.payload)) })).toString(2))
        store.close()
        RecordingStore(JdbcRecordingDatabase(file)).use { reopened ->
            assertEquals(0, reopened.recover())
            assertEquals(pending, reopened.pending())
            assertThrows(IllegalStateException::class.java) { reopened.append(session, "heart_rate", at.plusSeconds(3), hr) }
            reopened.stop(session.sessionId, at.plusSeconds(2))
            assertEquals(pending, reopened.pending())
            val next = reopened.start(owner, RecordingMode.LIVE, at.plusSeconds(4), 200)
            assertNotEquals(session.sessionId, next.sessionId)
        }
    }

    @Test fun restartClosesInterruptedSessionAtLatestDurableSampleAndNeverResumes() {
        val file = folder.newFile()
        val original = RecordingStore(JdbcRecordingDatabase(file))
        val session = original.start(owner, RecordingMode.LIVE, at, 100)
        original.append(session, "heart_rate", at.plusSeconds(10), hr)
        original.append(session, "heart_rate", at.plusSeconds(5), hr) // Preserve original times, including late delivery.
        val ids = original.pending().map { it.operationId }
        original.close() // Simulated process restart, not power-loss evidence.
        RecordingStore(JdbcRecordingDatabase(file)).use { reopened ->
            assertEquals(1, reopened.recover())
            assertEquals(ids, reopened.pending().dropLast(1).map { it.operationId })
            val end = JSONObject(reopened.pending().last().payload)
            assertEquals(at.plusSeconds(10).toString(), end.getString("ended_at"))
            assertEquals("process_interrupted", end.getString("reason"))
            val stable = reopened.pending()
            assertEquals(0, reopened.recover())
            assertEquals(stable, reopened.pending())
            assertThrows(IllegalStateException::class.java) { reopened.append(session, "heart_rate", at.plusSeconds(11), hr) }
        }
    }

    @Test fun emptyInterruptedSessionClosesAtStartAndSyntheticOwnershipIsExplicit() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            store.start(RecordingWorker.SYNTHETIC_OWNER, RecordingMode.SYNTHETIC, at, 1)
            assertEquals(1, store.recover())
            val rows = store.pending()
            assertTrue(rows.all { it.mode == RecordingMode.SYNTHETIC })
            assertEquals(at.toString(), JSONObject(rows.last().payload).getString("ended_at"))
        }
    }

    @Test fun failuresRollBackSessionSampleAndStopTogetherWithTheirQueueIntents() {
        val db = JdbcRecordingDatabase(folder.newFile())
        RecordingStore(db).use { store ->
            db.beforeExecute = { if (it.startsWith("INSERT INTO recording_outbox")) error("Injected disk failure") }
            assertThrows(IllegalStateException::class.java) { store.start(owner, RecordingMode.LIVE, at, 1) }
            assertEquals(0L, store.stats().sessions)
            db.beforeExecute = null
            val session = store.start(owner, RecordingMode.LIVE, at, 1)
            val baseline = store.stats()
            db.beforeExecute = { if (it.startsWith("UPDATE recording_usage")) error("Injected write failure after sample insertion") }
            assertThrows(IllegalStateException::class.java) { store.append(session, "heart_rate", at.plusSeconds(1), hr) }
            assertEquals(baseline, store.stats())
            db.beforeExecute = { if (it.startsWith("INSERT INTO recording_outbox")) error("Injected stop queue failure") }
            assertThrows(IllegalStateException::class.java) { store.stop(session.sessionId, at.plusSeconds(2)) }
            assertEquals(baseline, store.stats())
            db.beforeExecute = null
            assertEquals(1, store.recover())
            assertEquals(at.toString(), JSONObject(store.pending().last().payload).getString("ended_at"))
        }
    }

    @Test fun capacityAndOwnershipErrorsRetainExistingDataAndLeaveRoomForStop() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile()), maxSamples = 1).use { store ->
            val session = store.start(owner, RecordingMode.LIVE, at, 1)
            store.append(session, "heart_rate", at, hr)
            val pending = store.pending()
            assertThrows(IllegalStateException::class.java) { store.append(session, "heart_rate", at.plusSeconds(1), hr) }
            assertThrows(IllegalStateException::class.java) { store.append(session.copy(ownerId = RecordingWorker.SYNTHETIC_OWNER), "heart_rate", at, hr) }
            assertThrows(IllegalArgumentException::class.java) { store.append(session, "heart_rate", at.minusNanos(1), hr) }
            assertEquals(pending, store.pending())
            store.failRecording(session.sessionId)
            assertEquals("storage_error", JSONObject(store.pending().last().payload).getString("reason"))
            assertEquals(pending, store.pending().dropLast(1))
        }
        RecordingStore(JdbcRecordingDatabase(folder.newFile()), maxSampleBytes = 1).use { store ->
            val session = store.start(owner, RecordingMode.LIVE, at, 1)
            assertThrows(IllegalStateException::class.java) { store.append(session, "heart_rate", at, hr) }
            store.stop(session.sessionId, at)
        }
    }

    @Test fun workerPreservesReceptionTimesAcrossWallClockChangesAndRejectsOffOrOldGenerationIds() {
        val file = folder.newFile()
        val db = JdbcRecordingDatabase(file)
        val mono = AtomicLong(100)
        var wall = at
        val failures = mutableListOf<String>()
        val worker = RecordingWorker({ RecordingStore(db) }, { owner }, { it() }, failures::add,
            wallClock = { wall }, monotonicClock = mono::get)
        val session = start(worker)
        worker.capture("old-session-id", "heart_rate", hr, 101)
        worker.capture(session.sessionId, "heart_rate", hr, 101)
        wall = at.minusSeconds(3600)
        mono.set(102)
        val stopped = CountDownLatch(1)
        worker.stop(session.sessionId) { assertTrue(it.isSuccess); stopped.countDown() }
        worker.capture(session.sessionId, "heart_rate", hr, 103)
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
        worker.close()
        assertTrue(db.closed.await(5, TimeUnit.SECONDS))
        RecordingStore(JdbcRecordingDatabase(file)).use { store ->
            val pending = store.pending()
            assertEquals(listOf("start", "heart_rate", "end"), pending.map { it.kind })
            assertEquals(at.plusNanos(1).toString(), JSONObject(pending[1].payload).getString("received_at"))
            assertEquals(at.plusNanos(2).toString(), JSONObject(pending[2].payload).getString("ended_at"))
            assertTrue(failures.isEmpty())
        }
    }

    @Test fun workerDiskAndQueueFailuresStopCaptureAndRetainOnlyDurableSamples() {
        for (diskFailure in listOf(true, false)) {
            val file = folder.newFile()
            val db = JdbcRecordingDatabase(file)
            val blocked = CountDownLatch(1)
            val release = CountDownLatch(1)
            val failed = CountDownLatch(1)
            val worker = RecordingWorker({ RecordingStore(db) }, { owner }, { it() }, { failed.countDown() },
                wallClock = { at }, monotonicClock = { 100 }, maxQueuedSamples = 2)
            val session = start(worker)
            db.beforeExecute = { sql -> if (sql.startsWith("INSERT INTO recording_outbox")) {
                blocked.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                if (diskFailure) { db.beforeExecute = null; error("Injected disk failure") }
            } }
            worker.capture(session.sessionId, "heart_rate", hr, 101)
            assertTrue(blocked.await(5, TimeUnit.SECONDS))
            worker.capture(session.sessionId, "heart_rate", hr, 102)
            worker.capture(session.sessionId, "heart_rate", hr, 103)
            release.countDown()
            assertTrue(failed.await(5, TimeUnit.SECONDS))
            worker.close()
            assertTrue(db.closed.await(5, TimeUnit.SECONDS))
            RecordingStore(JdbcRecordingDatabase(file)).use { store ->
                assertEquals(if (diskFailure) 0 else 2, store.pending().count { it.kind == "heart_rate" })
                assertEquals("storage_error", JSONObject(store.pending().last().payload).getString("reason"))
            }
        }
    }

    @Test fun workerPauseResumeKeepsIdentityAndClockAnchorWithoutEndOrPausedSamples() {
        val file = folder.newFile()
        val db = JdbcRecordingDatabase(file)
        val mono = AtomicLong(100)
        var configuredOwner = owner
        val worker = RecordingWorker({ RecordingStore(db) }, { configuredOwner }, { it() }, {},
            wallClock = { at }, monotonicClock = mono::get)
        fun control(action: ((Result<Unit>) -> Unit) -> Unit) {
            val done = CountDownLatch(1)
            var result: Result<Unit>? = null
            action { result = it; done.countDown() }
            assertTrue(done.await(5, TimeUnit.SECONDS))
            result!!.getOrThrow()
        }
        val session = start(worker)
        worker.capture(session.sessionId, "heart_rate", hr, 101)
        mono.set(200)
        control { worker.pause(session.sessionId, it) }
        assertEquals(listOf("start", "heart_rate", "state"), worker.storeForSync()!!.pending().map { it.kind })
        worker.capture(session.sessionId, "heart_rate", hr, 201)
        configuredOwner = "00000000-0000-4000-8000-000000000902"
        mono.set(300)
        control { worker.resume(session.sessionId, it) }
        worker.capture(session.sessionId, "heart_rate", hr, 202) // Delayed callback from the pause.
        worker.capture(session.sessionId, "heart_rate", hr, 301)
        mono.set(400)
        control { worker.pause(session.sessionId, it) }
        mono.set(500)
        control { worker.stop(session.sessionId, it) }
        val next = start(worker)
        assertNotEquals(session.sessionId, next.sessionId)
        assertEquals(configuredOwner, next.ownerId)
        worker.close()
        assertTrue(db.closed.await(5, TimeUnit.SECONDS))
        RecordingStore(JdbcRecordingDatabase(file)).use { store ->
            val pending = store.pending().filter { it.sessionId == session.sessionId }
            assertEquals(listOf("start", "heart_rate", "heart_rate", "end"), pending.map { it.kind })
            assertTrue(pending.all { it.ownerId == owner })
            assertEquals(at.plusNanos(201).toString(), JSONObject(pending[2].payload).getString("received_at"))
            assertEquals(at.plusNanos(400).toString(), JSONObject(pending.last().payload).getString("ended_at"))
        }
    }

    @Test fun liveWorkerNeedsOwnerAndReservedDiskSpaceBeforeClaimingRecording() {
        for ((configured, space) in listOf("" to Long.MAX_VALUE, owner to 0L)) {
            val db = JdbcRecordingDatabase(folder.newFile())
            val worker = RecordingWorker({ RecordingStore(db) }, { configured }, { it() }, {}, freeBytes = { space })
            val done = CountDownLatch(1)
            worker.start(RecordingMode.LIVE) { assertTrue(it.isFailure); done.countDown() }
            assertTrue(done.await(5, TimeUnit.SECONDS))
            worker.close()
            assertTrue(db.closed.await(5, TimeUnit.SECONDS))
        }
    }

    @Test fun failedResumeFinalizesForRecoveryInsteadOfLeavingAnUnreachableOpenSession() {
        val db = JdbcRecordingDatabase(folder.newFile())
        var space = Long.MAX_VALUE
        val worker = RecordingWorker({ RecordingStore(db) }, { owner }, { it() }, {},
            wallClock = { at }, monotonicClock = { 100 }, freeBytes = { space })
        val session = start(worker)
        val paused = CountDownLatch(1)
        worker.pause(session.sessionId) { paused.countDown() }
        assertTrue(paused.await(5, TimeUnit.SECONDS))
        space = 0
        val resumed = CountDownLatch(1)
        var succeeded = true
        worker.resume(session.sessionId) { succeeded = it.isSuccess; resumed.countDown() }
        assertTrue(resumed.await(5, TimeUnit.SECONDS))
        assertFalse(succeeded)
        assertEquals("storage_error", JSONObject(worker.storeForSync()!!.pending().last().payload).getString("reason"))
        worker.close()
        assertTrue(db.closed.await(5, TimeUnit.SECONDS))
    }

    @Test fun offlineStartRecordsUnverifiedTimeAndCalibrationNeverRetimestampsThatSession() {
        val db = JdbcRecordingDatabase(folder.newFile())
        val mono = AtomicLong(100)
        val piTime = at.minusSeconds(500_000)
        val nonce = "00000000-0000-4000-8000-000000000901"
        val clock = ControllerClock(ControllerEndpoints.cloud("clock-tests"), 7, MemoryClockStorage(), mono::get,
            ControllerTransport { _, _, _, _, _ -> ControllerResponse(200, JSONObject()
                .put("contract_version", 1).put("nonce", nonce).put("server_time", at.toString()).toString()) },
            { nonce }, wallClock = { piTime })
        val worker = RecordingWorker({ RecordingStore(db) }, { owner }, { it() }, {},
            wallClock = { piTime }, monotonicClock = mono::get, liveTime = clock::recordingTime)
        val session = start(worker)
        assertFalse(clock.ready)
        assertEquals(piTime, session.startedAt)
        assertEquals(RecordingTimeQuality.DEVICE_UNVERIFIED, session.timeQuality)
        val originalStart = worker.storeForSync()!!.pending().single()
        assertEquals("device_unverified", JSONObject(originalStart.payload).getString("time_quality"))
        worker.capture(session.sessionId, "heart_rate", hr, 1_000_000_100)
        mono.set(2_000_000_100)
        clock.networkAvailable(); clock.refreshIfDue()
        assertEquals(at, clock.now())
        mono.set(3_000_000_100)
        val ended = CountDownLatch(1)
        worker.stop(session.sessionId) { ended.countDown() }
        assertTrue(ended.await(5, TimeUnit.SECONDS))
        val payloads = worker.storeForSync()!!.pending()
        assertEquals(originalStart, payloads.first())
        assertEquals(piTime.plusSeconds(1).toString(), JSONObject(payloads[1].payload).getString("received_at"))
        assertEquals(piTime.plusSeconds(3).toString(), JSONObject(payloads.last().payload).getString("ended_at"))
        val next = start(worker)
        assertEquals(at.plusSeconds(1), next.startedAt)
        assertEquals(RecordingTimeQuality.NETWORK_CALIBRATED, next.timeQuality)
        assertNotEquals(session.sessionId, next.sessionId)
        worker.close()
        assertTrue(db.closed.await(5, TimeUnit.SECONDS))
    }

    @Test fun additiveTimeQualityMigrationPreservesLegacyRowsAndPersistedRetryBodies() {
        val file = folder.newFile()
        val original = RecordingStore(JdbcRecordingDatabase(file))
        val session = original.start(owner, RecordingMode.LIVE, at, 100)
        original.append(session, "heart_rate", at.plusSeconds(1), hr)
        original.stop(session.sessionId, at.plusSeconds(2))
        val before = original.pending()
        val request = RecordingUploads(original).next(owner)!!
        original.close()
        // Reproduce the previous on-disk schema using the test-only modern SQLite driver.
        JdbcRecordingDatabase(file).use { it.execute("ALTER TABLE recordings DROP COLUMN time_quality") }
        RecordingStore(JdbcRecordingDatabase(file)).use { reopened ->
            assertEquals(before, reopened.pending())
            assertEquals(request, RecordingUploads(reopened).next(owner))
            assertFalse(JSONObject(reopened.pending().first().payload).has("time_quality"))
            assertNull(reopened.database.query("SELECT time_quality FROM recordings").single().single())
        }
    }

    @Test fun recordingTimeQualityCannotChangeWithinTheSameSession() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            val session = store.start(owner, RecordingMode.LIVE, at, 100, RecordingTimeQuality.DEVICE_UNVERIFIED)
            assertThrows(IllegalStateException::class.java) {
                store.append(session.copy(timeQuality = RecordingTimeQuality.NETWORK_CALIBRATED),
                    "heart_rate", at.plusSeconds(1), hr)
            }
            store.append(session, "heart_rate", at.plusSeconds(1), hr)
            store.stop(session.sessionId, at.plusSeconds(2))
            val requests = RecordingUploads(store)
            val first = requests.next(owner)!!
            assertEquals("device_unverified", JSONObject(first.payload).getString("time_quality"))
            assertEquals(first, requests.next(owner))
        }
    }

    private fun start(worker: RecordingWorker): LocalRecording {
        var session: LocalRecording? = null
        val done = CountDownLatch(1)
        worker.start(RecordingMode.LIVE) { session = it.getOrThrow(); done.countDown() }
        check(done.await(5, TimeUnit.SECONDS))
        return session!!
    }
}
