package org.aerovision.hub

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

data class UploadRequest(val id: String, val sessionId: String, val ownerId: String,
                         val kind: String, val payload: String) {
    val method get() = if (kind == "samples") "POST" else "PUT"
    val path get() = "/controller/sessions/$sessionId" + when (kind) {
        "samples" -> "/samples"; "end" -> "/end"; "state" -> "/state"; else -> ""
    }
}

/** Durable request bodies and exact acknowledgment consumption. Never holds a lock during HTTP. */
class RecordingUploads(private val store: RecordingStore) {
    private val db get() = store.database
    fun next(ownerId: String, requireBinding: Boolean = false): UploadRequest? = synchronized(store) { db.transaction {
        if (db.query("SELECT owner_id FROM recording_sync_blocks WHERE owner_id=?", ownerId).isNotEmpty()) return@transaction null
        val bound = if (requireBinding) " AND session_id IN (SELECT session_id FROM recording_bindings)" else ""
        val saved = db.query("""SELECT id,session_id,owner_id,kind,payload FROM recording_uploads
            WHERE owner_id=? AND status='pending' AND session_id NOT IN
            (SELECT session_id FROM recording_uploads WHERE status='blocked') $bound ORDER BY rowid LIMIT 1""", ownerId)
        if (saved.isNotEmpty()) return@transaction fromRow(saved.single())
        val rows = db.query("""SELECT q.operation_id,q.session_id,q.kind,q.payload FROM recording_outbox q
            JOIN recordings s ON s.session_id=q.session_id
            WHERE s.owner_id=? AND s.input_mode='LIVE'
            AND q.operation_id NOT IN (SELECT operation_id FROM recording_upload_items)
            AND q.session_id NOT IN (SELECT session_id FROM recording_uploads WHERE status='blocked')
            ${if (requireBinding) "AND q.session_id IN (SELECT session_id FROM recording_bindings)" else ""}
            ORDER BY CASE q.kind WHEN 'start' THEN 0 WHEN 'state' THEN 1 ELSE 2 END, q.sequence LIMIT 1""", ownerId)
        if (rows.isEmpty()) return@transaction null
        val first = rows.single()
        val session = first[1]!!
        val kind = first[2]!!
        val ids = mutableListOf<String>()
        val id: String
        val payload: String
        if (kind in listOf("start", "state", "end")) {
            id = first[0]!!; payload = first[3]!!; ids += id
        } else {
            id = UUID.randomUUID().toString()
            val candidates = db.query("""SELECT operation_id,payload FROM recording_outbox
                WHERE session_id=? AND kind=? AND operation_id NOT IN
                (SELECT operation_id FROM recording_upload_items) ORDER BY sequence LIMIT 50""", session, kind)
            val samples = JSONArray()
            val batch = JSONObject().put("contract_version", 1).put("batch_id", id)
                .put("session_id", session).put("stream", kind).put("samples", samples)
            for (row in candidates) {
                samples.put(JSONObject(row[1]!!))
                if (batch.toString().toByteArray(Charsets.UTF_8).size > 131072) {
                    samples.remove(samples.length() - 1); break
                }
                ids += row[0]!!
            }
            check(ids.isNotEmpty()) { "Local sample exceeds the request budget; data retained" }
            payload = batch.toString()
        }
        val request = UploadRequest(id, session, ownerId, if (kind in listOf("start", "state", "end")) kind else "samples", payload)
        db.execute("INSERT INTO recording_uploads(id,session_id,owner_id,kind,payload,status) VALUES (?,?,?,?,?,'pending')",
            id, session, ownerId, request.kind, payload)
        ids.forEach { db.execute("INSERT INTO recording_upload_items(operation_id,request_id) VALUES (?,?)", it, id) }
        request
    } }

    fun acknowledge(request: UploadRequest, receipt: String) = synchronized(store) {
        UploadReceipts.validate(request, receipt)
        db.transaction {
            val saved = db.query("SELECT id,session_id,owner_id,kind,payload FROM recording_uploads WHERE id=?", request.id)
            check(saved.size == 1 && fromRow(saved.single()) == request) { "Upload intent changed; data retained" }
            val items = db.query("""SELECT q.operation_id,q.kind,q.sample_bytes FROM recording_outbox q
                JOIN recording_upload_items i ON i.operation_id=q.operation_id WHERE i.request_id=?""", request.id)
            check(items.isNotEmpty())
            if (request.kind == "samples") {
                val expected = JSONObject(request.payload).getJSONArray("samples")
                check(items.map { it[0] }.toSet() == (0 until expected.length()).map {
                    expected.getJSONObject(it).getString("sample_id") }.toSet())
            }
            db.execute("DELETE FROM recording_upload_items WHERE request_id=?", request.id)
            items.forEach { db.execute("DELETE FROM recording_outbox WHERE operation_id=?", it[0]) }
            val samples = items.filter { it[1] !in listOf("start", "state", "end") }
            db.execute("UPDATE recording_usage SET samples=samples-?,bytes=bytes-? WHERE id=1",
                samples.size, samples.sumOf { it[2]!!.toLong() })
            db.execute("DELETE FROM recording_uploads WHERE id=?", request.id)
            db.execute("""DELETE FROM recording_bindings WHERE session_id=?
                AND EXISTS (SELECT 1 FROM recordings WHERE session_id=? AND ended_at IS NOT NULL)
                AND NOT EXISTS (SELECT 1 FROM recording_outbox WHERE session_id=?)""", request.sessionId, request.sessionId, request.sessionId)
            db.execute("""DELETE FROM recordings WHERE session_id=? AND ended_at IS NOT NULL
                AND NOT EXISTS (SELECT 1 FROM recording_outbox WHERE session_id=?)""", request.sessionId, request.sessionId)
        }
    }

    fun quarantine(request: UploadRequest, code: String) = synchronized(store) {
        db.execute("UPDATE recording_uploads SET status='blocked',error_code=? WHERE id=?", code, request.id)
    }
    fun blockOwner(ownerId: String, code: String) = synchronized(store) {
        db.execute("INSERT OR REPLACE INTO recording_sync_blocks(owner_id,error_code) VALUES (?,?)", ownerId, code)
    }
    fun authorized(ownerId: String) = synchronized(store) {
        db.execute("DELETE FROM recording_sync_blocks WHERE owner_id=?", ownerId)
    }
    fun retryHeld(ownerId: String) = synchronized(store) { db.transaction {
        db.execute("DELETE FROM recording_sync_blocks WHERE owner_id=?", ownerId)
        db.execute("UPDATE recording_uploads SET status='pending',error_code=NULL WHERE owner_id=?", ownerId)
        db.execute("DELETE FROM recording_sync_backoff WHERE owner_id=? AND server_delay=0", ownerId)
    } }
    fun delay(ownerId: String, until: Long, serverDelay: Boolean) = synchronized(store) {
        db.execute("INSERT OR REPLACE INTO recording_sync_backoff(owner_id,retry_at,server_delay) VALUES (?,?,?)",
            ownerId, until, if (serverDelay) 1 else 0)
    }
    fun retryAt(ownerId: String): Long = synchronized(store) {
        db.query("SELECT retry_at FROM recording_sync_backoff WHERE owner_id=?", ownerId).firstOrNull()?.first()?.toLong() ?: 0
    }
    fun clearDelay(ownerId: String, transientOnly: Boolean = false) = synchronized(store) {
        db.execute("DELETE FROM recording_sync_backoff WHERE owner_id=?" + if (transientOnly) " AND server_delay=0" else "", ownerId)
    }
    fun blocked(ownerId: String): Boolean = synchronized(store) {
        db.query("SELECT owner_id FROM recording_sync_blocks WHERE owner_id=?", ownerId).isNotEmpty() ||
            db.query("SELECT id FROM recording_uploads WHERE owner_id=? AND status='blocked' LIMIT 1", ownerId).isNotEmpty()
    }
    private fun fromRow(row: List<String?>) = UploadRequest(row[0]!!, row[1]!!, row[2]!!, row[3]!!, row[4]!!)
    companion object {
        fun createTables(db: RecordingDatabase) {
            db.execute("""CREATE TABLE IF NOT EXISTS recording_uploads (id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL REFERENCES recordings(session_id), owner_id TEXT NOT NULL,
                kind TEXT NOT NULL, payload TEXT NOT NULL, status TEXT NOT NULL, error_code TEXT)""")
            db.execute("""CREATE TABLE IF NOT EXISTS recording_upload_items (
                operation_id TEXT PRIMARY KEY REFERENCES recording_outbox(operation_id),
                request_id TEXT NOT NULL REFERENCES recording_uploads(id))""")
            db.execute("""CREATE TABLE IF NOT EXISTS recording_sync_blocks (
                owner_id TEXT PRIMARY KEY,error_code TEXT NOT NULL)""")
            db.execute("""CREATE TABLE IF NOT EXISTS recording_sync_backoff (
                owner_id TEXT PRIMARY KEY,retry_at INTEGER NOT NULL,server_delay INTEGER NOT NULL)""")
        }
    }
}

object UploadReceipts {
    fun validate(request: UploadRequest, text: String) {
        val receipt = JSONObject(text)
        check(receipt.get("contract_version") == 1 && receipt.get("session_id") == request.sessionId)
        Instant.parse(receipt.getString("accepted_at"))
        if (request.kind == "state") {
            val body = JSONObject(request.payload)
            check(receipt.keys().asSequence().toSet() == setOf("contract_version", "session_id", "operation", "accepted_at", "state_sequence", "state"))
            check(receipt.getString("operation") == "state" && receipt.get("state_sequence") == body.get("state_sequence") && receipt.get("state") == body.get("state"))
        } else if (request.kind != "samples") {
            check(receipt.keys().asSequence().toSet() == setOf("contract_version", "session_id", "operation", "accepted_at"))
            check(receipt.get("operation") == request.kind)
        } else {
            check(receipt.keys().asSequence().toSet() == setOf("contract_version", "session_id", "stream", "batch_id", "accepted_at", "accepted_ids", "existing_ids"))
            val body = JSONObject(request.payload)
            check(receipt.get("batch_id") == request.id && receipt.get("stream") == body.get("stream"))
            fun ids(array: JSONArray) = (0 until array.length()).map { array.get(it).also { value -> check(value is String) } as String }
            val received = ids(receipt.getJSONArray("accepted_ids")) + ids(receipt.getJSONArray("existing_ids"))
            val samples = body.getJSONArray("samples")
            val expected = (0 until samples.length()).map { samples.getJSONObject(it).getString("sample_id") }
            check(received.size == received.toSet().size && received.toSet() == expected.toSet())
        }
    }
}
