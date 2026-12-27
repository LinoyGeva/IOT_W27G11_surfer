package org.aerovision.hub

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

enum class EquipmentKind { GLASSES, ATLAS, HR }
data class EquipmentCandidate(val kind: EquipmentKind, val address: String, val name: String, val rssi: Int)
internal fun equipmentName(value: String?): String? {
    var text = value?.filter { it.code >= 32 && it.code != 127 }?.take(48) ?: return null
    while (text.toByteArray(Charsets.UTF_8).size > 48) text = text.dropLast(1)
    return text.ifEmpty { null }
}
data class EquipmentSource(val kind: EquipmentKind, val address: String?, val name: String?,
                           val connected: Boolean, val dataAvailable: Boolean, val status: String)

interface ProvisioningEquipment {
    fun sources(): List<EquipmentSource>
    fun sessionOpen(): Boolean
    fun wifiConnected(): Boolean = false
    fun recoveryProblem(): Boolean = false
    fun configurationPending(): Boolean = false
    fun surferSignedIn(): Boolean? = null
    fun scan(kind: EquipmentKind, done: (Result<List<EquipmentCandidate>>) -> Unit)
    fun connect(candidate: EquipmentCandidate, done: (Result<Unit>) -> Unit)
    fun remove(kind: EquipmentKind): Result<Unit>
    fun finish(): Result<Unit>
    fun cancel()
}

data class EquipmentSetupState(val sequence: Long = 0, val requestId: String? = null,
    val state: String = "IDLE", val kind: EquipmentKind? = null,
    val candidates: List<EquipmentCandidate> = emptyList(), val error: WifiSetupError? = null) {
    fun json(sources: List<EquipmentSource>, sessionOpen: Boolean, wifiConnected: Boolean): JSONObject = JSONObject()
        .put("version", 1).put("sequence", sequence).put("request_id", requestId ?: JSONObject.NULL)
        .put("state", state).put("kind", kind?.name ?: JSONObject.NULL).put("error", error?.name ?: JSONObject.NULL)
        .put("session_open", sessionOpen)
        .put("wifi_connected", wifiConnected).put("review_token", reviewToken(sources, wifiConnected))
        .put("can_continue", !sessionOpen && state !in setOf("SCANNING", "CONNECTING") && sources.any { it.connected })
        .put("candidates", JSONArray(candidates.map { JSONObject().put("kind", it.kind.name)
            .put("address", it.address).put("name", it.name).put("rssi", it.rssi) }))
        .put("sources", JSONArray(sources.map { JSONObject().put("kind", it.kind.name)
            .put("address", it.address ?: JSONObject.NULL).put("name", it.name ?: JSONObject.NULL)
            .put("connected", it.connected).put("data_available", it.dataAvailable).put("status", it.status) }))
    companion object {
        fun reviewToken(sources: List<EquipmentSource>, wifiConnected: Boolean): String {
            val canonical = JSONArray(sources.sortedBy { it.kind.name }.map {
                JSONArray(listOf(it.kind.name, it.address, it.connected, it.dataAvailable))
            }).put(wifiConnected).toString()
            return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }
}

/** One protected phone lease. Candidates come from this Pi's bounded scan, never a browser assertion. */
class EquipmentProvisioning(private val port: ProvisioningEquipment) : AutoCloseable {
    var state = EquipmentSetupState(); private set
    var onChange: () -> Unit = {}
    private class Request(val digest: ByteArray, var result: EquipmentSetupState)
    private val requests = linkedMapOf<String, Request>()
    internal fun knowsRequest(id: String) = id in requests
    private var generation = 0L
    private var closed = false
    val working get() = state.state in setOf("SCANNING", "CONNECTING")
    fun snapshot() = state.json(port.sources(), port.sessionOpen(), port.wifiConnected())
        .put("recovery_failed", port.recoveryProblem())
        .put("configuration_pending", port.configurationPending())
        .put("surfer_signed_in", port.surferSignedIn() ?: JSONObject.NULL)

    fun submit(bytes: ByteArray, authorized: Boolean): WifiSetupError? {
        if (!authorized) return WifiSetupError.UNAUTHORIZED
        if (closed) return WifiSetupError.CLOSED
        val command = try {
            require(bytes.size in 1..WifiProvisioning.MAX_COMMAND_BYTES)
            JSONObject(Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString())
        } catch (_: Exception) { return WifiSetupError.INVALID_REQUEST }
        if (command.opt("version") != 1) return WifiSetupError.UNSUPPORTED_VERSION
        val id = command.opt("request_id") as? String ?: return WifiSetupError.INVALID_REQUEST
        if (runCatching { UUID.fromString(id).toString() != id }.getOrDefault(true)) return WifiSetupError.INVALID_REQUEST
        val op = command.opt("op") as? String
        val fields = setOf("version", "request_id", "op") + when (op) {
            "scan_equipment", "remove_equipment" -> setOf("kind")
            "connect_equipment" -> setOf("kind", "address")
            "finish_equipment" -> setOf("review_token")
            "cancel_equipment" -> emptySet()
            else -> return WifiSetupError.INVALID_REQUEST
        }
        if (command.keys().asSequence().toSet() != fields) return WifiSetupError.INVALID_REQUEST
        if (op == "finish_equipment" && (command.opt("review_token") !is String ||
            !command.getString("review_token").matches(Regex("[0-9a-f]{64}")))) return WifiSetupError.INVALID_REQUEST
        val kind = if ("kind" in fields) EquipmentKind.entries.firstOrNull { it.name == command.opt("kind") }
            ?: return WifiSetupError.INVALID_REQUEST else null
        val address = if (op == "connect_equipment") command.opt("address") as? String
            ?: return WifiSetupError.INVALID_REQUEST else null
        val digest = MessageDigest.getInstance("SHA-256").digest(JSONArray(fields.sorted().map { command.get(it) })
            .toString().toByteArray(Charsets.UTF_8))
        requests[id]?.let { return if (it.digest.contentEquals(digest)) it.result.error else WifiSetupError.ID_CONFLICT }
        if (working && op != "cancel_equipment") return WifiSetupError.BUSY
        if (port.sessionOpen()) return WifiSetupError.SESSION_OPEN
        if (requests.size >= 32 - if (op == "cancel_equipment") 0 else 1) return WifiSetupError.REQUEST_LIMIT
        val candidate = if (op == "connect_equipment") state.candidates.firstOrNull { it.kind == kind && it.address == address }
            ?: return WifiSetupError.DEVICE_NOT_FOUND else null
        val previousCandidates = state.candidates
        if (op == "cancel_equipment" && working) state.requestId?.let { previous ->
            requests[previous]?.result = state.copy(state = "ERROR", error = WifiSetupError.CANCELLED)
        }
        val epoch = ++generation
        state = EquipmentSetupState(state.sequence + 1, id,
            when (op) { "scan_equipment" -> "SCANNING"; "connect_equipment" -> "CONNECTING"; else -> "IDLE" },
            kind, if (op == "scan_equipment") emptyList() else previousCandidates)
        requests[id] = Request(digest, state); onChange()
        fun complete(result: Result<Unit>, candidates: List<EquipmentCandidate> = state.candidates) {
            if (closed || epoch != generation) return
            state = state.copy(sequence = state.sequence + 1, state = if (result.isFailure) "ERROR" else when (op) {
                "finish_equipment" -> "SAVED"; "cancel_equipment" -> "IDLE"; else -> "READY" },
                candidates = if (result.isSuccess && op in setOf("finish_equipment", "cancel_equipment")) emptyList() else candidates,
                error = result.exceptionOrNull()?.let { (it as? WifiSetupException)?.code ?: WifiSetupError.CONNECT_FAILED })
            requests.getValue(id).result = state; onChange()
        }
        try {
            when (op) {
                "scan_equipment" -> port.scan(kind!!) { result -> result.fold(
                    onSuccess = { rows -> complete(Result.success(Unit), rows.filter { it.kind == kind && validAddress(it.address) &&
                        it.name.toByteArray(Charsets.UTF_8).size <= 48 && it.name.none { c -> c.code < 32 || c.code == 127 } }
                        .distinctBy { it.address }.take(MAX_CANDIDATES)) }, onFailure = { complete(Result.failure(it)) }) }
                "connect_equipment" -> port.connect(candidate!!) { complete(it) }
                "remove_equipment" -> complete(port.remove(kind!!))
                "finish_equipment" -> complete(when {
                    port.sources().none { it.connected } -> Result.failure(WifiSetupException(WifiSetupError.NO_CONNECTED_DEVICE))
                    command.getString("review_token") != EquipmentSetupState.reviewToken(port.sources(), port.wifiConnected()) ->
                        Result.failure(WifiSetupException(WifiSetupError.CONFIGURATION_CHANGED))
                    else -> port.finish()
                })
                "cancel_equipment" -> { port.cancel(); complete(Result.success(Unit)) }
            }
        } catch (error: Exception) { complete(Result.failure(error)) }
        return state.error
    }
    override fun close() {
        if (closed) return
        closed = true; generation++; requests.clear(); runCatching { port.cancel() }
    }
    companion object {
        const val MAX_CANDIDATES = 16
        fun validAddress(address: String) = address.matches(Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}"))
    }
}
