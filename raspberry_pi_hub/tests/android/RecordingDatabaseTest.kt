package org.aerovision.hub

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/** Synthetic Android SQLite check, runnable later on an emulator or the Pi. */
@RunWith(AndroidJUnit4::class)
class RecordingDatabaseTest {
    @Test fun androidSqliteReopenPreservesQueueAndRecoversAnInterruptedRecording() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "synthetic-recording-test-${UUID.randomUUID()}.db"
        try {
            val at = Instant.parse("2026-12-13T08:00:00Z")
            val original = RecordingStore(AndroidRecordingDatabase(context, name))
            val session = original.start(RecordingWorker.SYNTHETIC_OWNER, RecordingMode.SYNTHETIC, at, 1)
            original.append(session, "heart_rate", at.plusSeconds(1), RecordedSamples.heartRate(
                org.aerovision.hub.garmin_hrm.HeartRateReading(120, true, null, emptyList())))
            val expected = original.pending()
            original.close()
            RecordingStore(AndroidRecordingDatabase(context, name)).use { reopened ->
                assertEquals(expected, reopened.pending())
                assertEquals(1, reopened.recover())
                assertEquals(expected, reopened.pending().dropLast(1))
                assertEquals("process_interrupted", JSONObject(reopened.pending().last().payload).getString("reason"))
                assertEquals(0, reopened.recover())
            }
        } finally { context.deleteDatabase(name) }
    }
}
