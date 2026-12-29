package org.aerovision.hub

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID

interface ProvisioningAccount {
    fun snapshot(): JSONObject
    fun prepare(target: String, done: (Result<Unit>) -> Unit)
    fun connect(grant: JSONObject, confirmEnd: Boolean, done: (Result<Unit>) -> Unit)
    fun cancel()
}

/** Bounded protocol ledger; no credentials or raw grants in results/errors. */
class AccountProvisioning(private val port: ProvisioningAccount) : AutoCloseable {
    private var state = "IDLE"
    private var error: WifiSetupError? = null
    private var closed = false
    internal var diagnosticRequestId: String? = null; private set
    private var generation = 0L
    private data class Request(val digest: ByteArray, var error: WifiSetupError? = null)
    private val requests = linkedMapOf<String, Request>()
    var onChange: () -> Unit = {}
    val working get() = state in setOf("PREPARING", "CONNECTING")
    fun knowsRequest(id: String) = id in requests
    fun snapshot(): JSONObject = port.snapshot().put("state", state).put("error", error?.name ?: JSONObject.NULL)
    fun submit(bytes: ByteArray): WifiSetupError? {
        if (closed) return WifiSetupError.CLOSED
        if (bytes.size !in 1..WifiProvisioning.MAX_COMMAND_BYTES) return WifiSetupError.INVALID_REQUEST
        val body = runCatching {
            JSONObject(Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString())
        }.getOrNull() ?: return WifiSetupError.INVALID_REQUEST
        val id = body.opt("request_id") as? String ?: return WifiSetupError.INVALID_REQUEST
        if (body.opt("version") != 1 || runCatching { UUID.fromString(id).toString() != id }.getOrDefault(true)) return WifiSetupError.INVALID_REQUEST
        val op = body.optString("op")
        val fields = setOf("version", "request_id", "op") + when (op) {
            "prepare_surfer_login" -> setOf("user_id")
            "connect_surfer" -> setOf("grant", "confirm_end")
            "cancel_surfer_login" -> emptySet()
            else -> return WifiSetupError.INVALID_REQUEST
        }
        if (body.keys().asSequence().toSet() != fields) return WifiSetupError.INVALID_REQUEST
        val target = if (op == "prepare_surfer_login") body.opt("user_id") as? String else null
        if (op == "prepare_surfer_login" && (target == null || runCatching { UUID.fromString(target).toString() != target }.getOrDefault(true))) return WifiSetupError.INVALID_REQUEST
        if (op == "connect_surfer" && (body.opt("grant") !is JSONObject || body.opt("confirm_end") !is Boolean)) return WifiSetupError.INVALID_REQUEST
        val digest = MessageDigest.getInstance("SHA-256").digest(org.json.JSONArray(fields.sorted().map { body.get(it) }).toString().toByteArray())
        requests[id]?.let { return if (it.digest.contentEquals(digest)) it.error else WifiSetupError.ID_CONFLICT }
        if (working || requests.size >= 32) return if (working) WifiSetupError.BUSY else WifiSetupError.REQUEST_LIMIT
        val entry = Request(digest); requests[id] = entry
        diagnosticRequestId = id
        val epoch = ++generation
        state = if (op == "prepare_surfer_login") "PREPARING" else if (op == "connect_surfer") "CONNECTING" else "IDLE"
        error = null; onChange()
        if (closed || generation != epoch) return WifiSetupError.CLOSED
        fun done(result: Result<Unit>) {
            if (closed || generation != epoch) return
            error = result.exceptionOrNull()?.let { (it as? WifiSetupException)?.code ?: WifiSetupError.INVALID_GRANT }
            entry.error = error
            state = if (error != null) "ERROR" else if (op == "prepare_surfer_login") "PREPARED" else if (op == "connect_surfer") "CONNECTED" else "IDLE"
            onChange()
        }
        try {
            when (op) {
                "prepare_surfer_login" -> port.prepare(target!!, ::done)
                "connect_surfer" -> port.connect(body.getJSONObject("grant"), body.getBoolean("confirm_end"), ::done)
                else -> { port.cancel(); done(Result.success(Unit)) }
            }
        } catch (failure: Exception) { done(Result.failure(failure)) }
        return error
    }
    override fun close() { closed = true; generation++; requests.clear(); runCatching { port.cancel() } }
}
