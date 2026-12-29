package org.aerovision.hub

import org.json.JSONObject
import java.io.Closeable
import java.time.Instant
import java.util.UUID

/** Small SQL boundary shared by Android SQLite and the real SQLite JVM tests. */
interface RecordingDatabase : Closeable {
    fun execute(sql: String, vararg args: Any?)
    fun query(sql: String, vararg args: String): List<List<String?>>
    fun <T> transaction(action: () -> T): T
}

enum class RecordingMode { LIVE, SYNTHETIC }
enum class RecordingTimeQuality(val wireValue: String) {
    NETWORK_CALIBRATED("network_calibrated"), DEVICE_UNVERIFIED("device_unverified")
}
data class RecordingTime(val utc: Instant, val quality: RecordingTimeQuality)
data class LocalRecording(val sessionId: String, val ownerId: String, val mode: RecordingMode,
                          val startedAt: Instant, val monotonicStartNanos: Long,
                          val timeQuality: RecordingTimeQuality? = null)
data class PendingRecord(val operationId: String, val sessionId: String, val ownerId: String,
                         val mode: RecordingMode, val kind: String, val payload: String)
data class RecordingStats(val sessions: Long, val pending: Long, val sampleBytes: Long)

/** All access belongs to the recorder's one worker. No network or UI dependency. */
class RecordingStore(internal val database: RecordingDatabase,
                     private val maxSamples: Long = 100_000,
                     private val maxSampleBytes: Long = 64L * 1024 * 1024,
                     private val maxSessions: Long = 1_000) : Closeable {
    init {
        database.execute("""CREATE TABLE IF NOT EXISTS recordings (
            session_id TEXT PRIMARY KEY, owner_id TEXT NOT NULL, input_mode TEXT NOT NULL,
            started_at TEXT NOT NULL, ended_at TEXT, latest_at TEXT, end_reason TEXT, time_quality TEXT)""")
        // Additive migration: existing session payloads and retry receipts remain untouched.
        if (database.query("PRAGMA table_info(recordings)").none { it[1] == "time_quality" })
            database.execute("ALTER TABLE recordings ADD COLUMN time_quality TEXT")
        val columns = database.query("PRAGMA table_info(recordings)").map { it[1] }
        for ((name, definition) in listOf("state_sequence" to "INTEGER NOT NULL DEFAULT 0",
            "recording_state" to "TEXT NOT NULL DEFAULT 'recording'", "state_changed_at" to "TEXT"))
            if (name !in columns) database.execute("ALTER TABLE recordings ADD COLUMN $name $definition")
        database.execute("""CREATE TABLE IF NOT EXISTS recording_outbox (
            sequence INTEGER PRIMARY KEY AUTOINCREMENT, operation_id TEXT UNIQUE NOT NULL,
            session_id TEXT NOT NULL REFERENCES recordings(session_id), kind TEXT NOT NULL,
            payload TEXT NOT NULL, sample_bytes INTEGER NOT NULL DEFAULT 0)""")
        database.execute("""CREATE TABLE IF NOT EXISTS recording_usage (
            id INTEGER PRIMARY KEY CHECK(id=1), samples INTEGER NOT NULL, bytes INTEGER NOT NULL)""")
        database.execute("INSERT OR IGNORE INTO recording_usage VALUES (1,0,0)")
        RecordingUploads.createTables(database)
        database.execute("CREATE TABLE IF NOT EXISTS recording_bindings (session_id TEXT PRIMARY KEY REFERENCES recordings(session_id), grant_id TEXT NOT NULL, sequence INTEGER NOT NULL, UNIQUE(grant_id,sequence))")
        database.execute("CREATE TABLE IF NOT EXISTS recording_grant_counters (grant_id TEXT PRIMARY KEY, sequence INTEGER NOT NULL)")
    }

    @Synchronized fun start(ownerId: String, mode: RecordingMode, at: Instant, monotonicNanos: Long,
                            timeQuality: RecordingTimeQuality? = null, grantId: String? = null): LocalRecording {
        require(UUID.fromString(ownerId).toString() == ownerId) { "A configured surfer UUID is required" }
        val session = LocalRecording(UUID.randomUUID().toString(), ownerId, mode, at, monotonicNanos, timeQuality)
        database.transaction {
            check(database.query("SELECT COUNT(*) FROM recordings").single().single()!!.toLong() < maxSessions) {
                "Local session capacity reached; pending data is retained"
            }
            check(database.query("SELECT session_id FROM recordings WHERE ended_at IS NULL").isEmpty()) {
                "Recover the interrupted recording before starting another"
            }
            database.execute("INSERT INTO recordings(session_id,owner_id,input_mode,started_at,time_quality) VALUES (?,?,?,?,?)",
                session.sessionId, ownerId, mode.name, at.toString(), timeQuality?.wireValue)
            if (grantId != null) {
                require(mode == RecordingMode.LIVE && UUID.fromString(grantId).toString() == grantId)
                val sequence = grantSequence(grantId) + 1
                check(sequence <= 1_000_000_000) { "Recording authorization sequence limit reached" }
                database.execute("INSERT OR REPLACE INTO recording_grant_counters(grant_id,sequence) VALUES (?,?)", grantId, sequence)
                database.execute("INSERT INTO recording_bindings(session_id,grant_id,sequence) VALUES (?,?,?)", session.sessionId, grantId, sequence)
            }
            val payload = JSONObject().put("contract_version", 1)
                .put("session_id", session.sessionId).put("started_at", at.toString()).put("state_tracking", true)
            timeQuality?.let { payload.put("time_quality", it.wireValue) }
            enqueue(session.sessionId, "start", payload.toString())
        }
        return session
    }

    /** Keep the latest unsent state; already prepared HTTP bodies remain immutable across retries. */
    @Synchronized fun captureState(sessionId: String, state: String, at: Instant) = database.transaction {
        require(state in listOf("recording", "paused"))
        val row = database.query("SELECT started_at,ended_at,state_sequence,recording_state,state_changed_at FROM recordings WHERE session_id=?", sessionId).single()
        check(row[1] == null) { "Recording is closed" }
        require(!at.isBefore(Instant.parse(row[4] ?: row[0]))) { "Status predates capture state" }
        if (row[3] != state) {
            val sequence = row[2]!!.toLong() + 1
            check(sequence <= 1_000_000_000) { "Capture status sequence limit reached" }
            database.execute("UPDATE recordings SET state_sequence=?,recording_state=?,state_changed_at=? WHERE session_id=?",
                sequence, state, at.toString(), sessionId)
            discardUnsentState(sessionId)
            enqueue(sessionId, "state", JSONObject().put("contract_version", 1).put("session_id", sessionId)
                .put("state_sequence", sequence).put("state", state).put("changed_at", at.toString()).toString())
        }
    }

    @Synchronized fun append(session: LocalRecording, stream: String, receivedAt: Instant, fields: Map<String, Any?>): String {
        require(stream in listOf("atlas", "heart_rate", "motion"))
        require(fields.keys.none { it in listOf("sample_id", "session_id", "received_at", "uploaded_at") })
        val sampleId = UUID.randomUUID().toString()
        val payload = JSONObject().put("sample_id", sampleId).put("session_id", session.sessionId)
            .put("received_at", receivedAt.toString())
        fields.forEach { (key, value) -> payload.put(key, value ?: JSONObject.NULL) }
        val text = payload.toString()
        val size = text.toByteArray(Charsets.UTF_8).size
        require(size <= 120 * 1024) { "Sample exceeds the upload request budget" }
        database.transaction {
            val saved = database.query("SELECT owner_id,input_mode,started_at,ended_at,latest_at,time_quality FROM recordings WHERE session_id=?",
                session.sessionId).single()
            check(saved[0] == session.ownerId && saved[1] == session.mode.name && saved[3] == null &&
                saved[5] == session.timeQuality?.wireValue) {
                "The recording is closed or its owner/input mode changed"
            }
            require(!receivedAt.isBefore(Instant.parse(saved[2]))) { "Sample precedes recording start" }
            val usage = database.query("SELECT samples,bytes FROM recording_usage WHERE id=1").single()
            check(usage[0]!!.toLong() < maxSamples && usage[1]!!.toLong() + size <= maxSampleBytes) {
                "Local sample capacity reached; recording stopped and pending data retained"
            }
            enqueue(session.sessionId, stream, text, sampleId, size)
            database.execute("UPDATE recording_usage SET samples=samples+1,bytes=bytes+? WHERE id=1", size)
            val latest = saved[4]?.let(Instant::parse)
            if (latest == null || receivedAt.isAfter(latest))
                database.execute("UPDATE recordings SET latest_at=? WHERE session_id=?", receivedAt.toString(), session.sessionId)
        }
        return sampleId
    }

    @Synchronized fun stop(sessionId: String, at: Instant, reason: String = "user_stop") = database.transaction {
        require(reason in listOf("user_stop", "process_interrupted", "storage_error"))
        val saved = database.query("SELECT started_at,ended_at,latest_at,end_reason,state_changed_at FROM recordings WHERE session_id=?", sessionId).single()
        if (saved[1] != null) {
            check(Instant.parse(saved[1]) == at && saved[3] == reason) { "Recording end is immutable" }
        } else {
            require(!at.isBefore(latestBoundary(saved[0], saved[2], saved[4]))) { "End precedes durable capture" }
            closeRecording(sessionId, at, reason)
        }
    }

    /** Runs once on worker startup; never silently resumes capture. */
    @Synchronized fun recover(): Int = database.transaction {
        val interrupted = database.query("SELECT session_id,started_at,latest_at,state_changed_at FROM recordings WHERE ended_at IS NULL")
        interrupted.forEach { row -> closeRecording(row[0]!!, latestBoundary(row[1], row[2], row[3]), "process_interrupted") }
        interrupted.size
    }

    @Synchronized fun failRecording(sessionId: String) = database.transaction {
        val row = database.query("SELECT started_at,ended_at,latest_at,state_changed_at FROM recordings WHERE session_id=?", sessionId).single()
        if (row[1] == null) closeRecording(sessionId, latestBoundary(row[0], row[2], row[3]), "storage_error")
    }

    @Synchronized fun pending(limit: Int = 100): List<PendingRecord> {
        require(limit in 1..1000)
        return database.query("""SELECT q.operation_id,q.session_id,s.owner_id,s.input_mode,q.kind,q.payload
            FROM recording_outbox q JOIN recordings s ON q.session_id=s.session_id
            ORDER BY q.sequence LIMIT ?""", limit.toString()).map { row ->
            PendingRecord(row[0]!!, row[1]!!, row[2]!!, RecordingMode.valueOf(row[3]!!), row[4]!!, row[5]!!)
        }
    }

    @Synchronized fun stats() = RecordingStats(
        database.query("SELECT COUNT(*) FROM recordings").single().single()!!.toLong(),
        database.query("SELECT COUNT(*) FROM recording_outbox").single().single()!!.toLong(),
        database.query("SELECT bytes FROM recording_usage WHERE id=1").single().single()!!.toLong())

    /** All owners, including held/retrying records. Synthetic recordings never upload. */
    @Synchronized fun pendingLiveUploads(): Long = database.query("""SELECT COUNT(*)
        FROM recording_outbox q JOIN recordings s ON q.session_id=s.session_id
        WHERE s.input_mode='LIVE'""").single().single()!!.toLong()

    @Synchronized fun grantSequence(id: String?): Long = if (id == null) 0 else
        database.query("SELECT sequence FROM recording_grant_counters WHERE grant_id=?", id).firstOrNull()?.first()?.toLong() ?: 0
    @Synchronized fun grantIds(): Set<String> = database.query("SELECT DISTINCT grant_id FROM recording_bindings").map { it[0]!! }.toSet()
    @Synchronized fun binding(sessionId: String): RecordingBinding? = database.query("SELECT grant_id,sequence FROM recording_bindings WHERE session_id=?", sessionId)
        .firstOrNull()?.let { RecordingBinding(it[0]!!, it[1]!!.toLong()) }

    private fun closeRecording(id: String, at: Instant, reason: String) {
        database.execute("UPDATE recordings SET ended_at=?,end_reason=?,recording_state='ended',state_changed_at=? WHERE session_id=?", at.toString(), reason, at.toString(), id)
        discardUnsentState(id) // Final end supersedes unsent pause/resume notices.
        enqueue(id, "end", JSONObject().put("contract_version", 1).put("session_id", id)
            .put("ended_at", at.toString()).put("reason", reason).toString())
    }
    private fun latestBoundary(vararg values: String?): Instant = values.filterNotNull().map(Instant::parse).max()
    private fun discardUnsentState(id: String) = database.execute("""DELETE FROM recording_outbox WHERE session_id=? AND kind='state'
        AND operation_id NOT IN (SELECT operation_id FROM recording_upload_items)""", id)
    private fun enqueue(sessionId: String, kind: String, payload: String,
                        operationId: String = UUID.randomUUID().toString(), bytes: Int = 0) {
        database.execute("INSERT INTO recording_outbox(operation_id,session_id,kind,payload,sample_bytes) VALUES (?,?,?,?,?)",
            operationId, sessionId, kind, payload, bytes)
    }
    @Synchronized override fun close() = database.close()
}
