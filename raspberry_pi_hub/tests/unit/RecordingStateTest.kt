package org.aerovision.hub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** Real on-disk SQLite, synthetic sessions; no hardware or cloud writes. */
class RecordingStateTest {
    @get:Rule val folder = TemporaryFolder()
    private val owner = "00000000-0000-4000-8000-000000000901"
    private val at = Instant.parse("2026-12-13T08:00:00Z")
    private fun ack(request: UploadRequest) = JSONObject().put("contract_version", 1)
        .put("session_id", request.sessionId).put("operation", request.kind).put("accepted_at", at.toString())
        .also { if (request.kind == "state") {
            val body = JSONObject(request.payload)
            it.put("state_sequence", body.getLong("state_sequence")).put("state", body.getString("state"))
        } }.toString()

    @Test fun latestUnsentStateIsBoundedPrioritizedAndFrozenRetrySurvivesReopen() {
        val file = folder.newFile()
        var store = RecordingStore(JdbcRecordingDatabase(file))
        val session = store.start(owner, RecordingMode.LIVE, at, 0)
        store.append(session, "heart_rate", at.plusSeconds(1), mapOf("bpm" to 80))
        store.captureState(session.sessionId, "paused", at.plusSeconds(5))
        var queue = RecordingUploads(store)
        val start = queue.next(owner)!!; assertEquals("start", start.kind); queue.acknowledge(start, ack(start))
        val pause = queue.next(owner)!!; assertEquals("state", pause.kind)
        assertTrue(pause.path.endsWith("/state"))
        val bytes = store.stats().sampleBytes
        repeat(100) { i -> store.captureState(session.sessionId, if (i % 2 == 0) "recording" else "paused", at.plusSeconds(6L + i)) }
        assertEquals(2, store.pending().count { it.kind == "state" }) // Frozen original + latest unsent.
        store.close(); store = RecordingStore(JdbcRecordingDatabase(file)); queue = RecordingUploads(store)
        assertEquals(pause, queue.next(owner))
        val wrong = JSONObject(ack(pause)).put("state_sequence", 999).toString()
        assertThrows(IllegalStateException::class.java) { queue.acknowledge(pause, wrong) }
        assertEquals(pause, queue.next(owner))
        queue.acknowledge(pause, ack(pause))
        val latest = queue.next(owner)!!; assertEquals(101, JSONObject(latest.payload).getInt("state_sequence"))
        queue.acknowledge(latest, ack(latest))
        assertEquals(bytes, store.stats().sampleBytes)
        assertEquals("samples", queue.next(owner)!!.kind)
        store.close()
    }

    @Test fun recoveryEndCannotPredateAQueuedOrAcceptedPause() {
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            val session = store.start(owner, RecordingMode.LIVE, at, 0)
            store.append(session, "heart_rate", at.plusSeconds(1), mapOf("bpm" to 80))
            store.captureState(session.sessionId, "paused", at.plusSeconds(20))
            assertThrows(IllegalArgumentException::class.java) { store.stop(session.sessionId, at.plusSeconds(10)) }
            assertEquals(1, store.recover())
            val end = JSONObject(store.pending().last().payload)
            assertEquals(at.plusSeconds(20).toString(), end.getString("ended_at"))
            assertEquals("process_interrupted", end.getString("reason"))
            assertEquals(0, store.pending().count { it.kind == "state" }) // Unsent state superseded by End.
            assertEquals(1, store.pending().count { it.kind == "heart_rate" })
        }
    }
}
