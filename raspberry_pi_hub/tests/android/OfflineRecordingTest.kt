package org.aerovision.hub

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.aerovision.hub.garmin_hrm.HeartRateReading
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic offline boot and sensor inputs in a separate native SQLite DB. Never uploaded. */
@RunWith(AndroidJUnit4::class)
class OfflineRecordingTest {
    @Test fun offlineBootRecordsPausesResumesAndEndsWithUnverifiedTime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "synthetic-offline-${UUID.randomUUID()}.db"
        val closed = CountDownLatch(1)
        val native = AndroidRecordingDatabase(context, name)
        val database = object : RecordingDatabase by native {
            override fun close() { native.close(); closed.countDown() }
        }
        val mono = AtomicLong(100)
        val piDate = Instant.parse("2026-12-13T08:00:00Z")
        val source = ControllerEndpoints.cloud("clock-tests")
        val cache = object : ClockStorage {
            override fun load() = ClockAnchor(source.api, 6, piDate.plusSeconds(86400), 0, 1)
            override fun save(anchor: ClockAnchor) = error("No online calibration expected")
        }
        val clock = ControllerClock(source, 7, cache, mono::get,
            ControllerTransport { _, _, _, _, _ -> throw IOException("Synthetic offline network") }, wallClock = { piDate })
        clock.refreshIfDue()
        assertFalse(clock.ready)
        val worker = RecordingWorker({ RecordingStore(database) }, { RecordingWorker.SYNTHETIC_OWNER }, { it() }, {},
            monotonicClock = mono::get, liveTime = clock::recordingTime)
        fun control(action: ((Result<Unit>) -> Unit) -> Unit) {
            val done = CountDownLatch(1)
            var result: Result<Unit>? = null
            action { result = it; done.countDown() }
            assertTrue(done.await(5, TimeUnit.SECONDS)); result!!.getOrThrow()
        }
        try {
            val started = CountDownLatch(1)
            var result: Result<LocalRecording>? = null
            worker.start(RecordingMode.LIVE) { result = it; started.countDown() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val session = result!!.getOrThrow()
            assertEquals(RecordingTimeQuality.DEVICE_UNVERIFIED, session.timeQuality)
            val sample = RecordedSamples.heartRate(HeartRateReading(120, true, null, emptyList()))
            worker.capture(session.sessionId, "heart_rate", sample, 1_000_000_100)
            mono.set(2_000_000_100)
            control { worker.pause(session.sessionId, it) }
            mono.set(3_000_000_100)
            control { worker.resume(session.sessionId, it) }
            worker.capture(session.sessionId, "heart_rate", sample, 4_000_000_100)
            mono.set(5_000_000_100)
            control { worker.stop(session.sessionId, it) }
            val rows = worker.storeForSync()!!.pending()
            assertEquals(listOf("start", "heart_rate", "heart_rate", "end"), rows.map { it.kind })
            assertEquals("device_unverified", JSONObject(rows.first().payload).getString("time_quality"))
            assertEquals(piDate.plusSeconds(1).toString(), JSONObject(rows[1].payload).getString("received_at"))
            assertEquals(piDate.plusSeconds(4).toString(), JSONObject(rows[2].payload).getString("received_at"))
            assertEquals(piDate.plusSeconds(5).toString(), JSONObject(rows.last().payload).getString("ended_at"))
            assertTrue(rows.all { it.sessionId == session.sessionId })
        } finally {
            worker.close(); assertTrue(closed.await(5, TimeUnit.SECONDS))
            context.deleteDatabase(name)
        }
    }
}
