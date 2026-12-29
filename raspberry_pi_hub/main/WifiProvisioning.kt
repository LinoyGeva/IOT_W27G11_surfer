package org.aerovision.hub

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

enum class WifiSetupError {
    UNAUTHORIZED, INVALID_REQUEST, UNSUPPORTED_VERSION, ID_CONFLICT, BUSY,
    REQUEST_LIMIT, CLOSED, CANCELLED, WIFI_OFF, PERMISSION_REQUIRED,
    LOCATION_REQUIRED, MANAGED_DEVICE_REQUIRED, SCAN_FAILED, SCAN_THROTTLED,
    CONNECT_FAILED, CONNECT_TIMEOUT, SAVED_NETWORK_EXISTS, UNSUPPORTED_SECURITY,
    SESSION_OPEN, DEVICE_NOT_FOUND, SOURCE_IN_USE, NO_CONNECTED_DEVICE, BLUETOOTH_OFF, LIVE_MODE_REQUIRED, CONFIGURATION_CHANGED,
    SAVED_NETWORK_NOT_FOUND, AMBIGUOUS_NETWORK,
    DEVICE_SETUP_UNAVAILABLE, INVALID_GRANT, LOGIN_EXPIRED, SESSION_CONFIRMATION_REQUIRED, CONFIGURATION_PENDING,
}
class WifiSetupException(val code: WifiSetupError) : Exception(code.name)

data class SetupNetwork(val ssid: String, val security: String, val rssi: Int, val saved: Boolean = false)
data class SetupConnection(val ssid: String, val internetAvailable: Boolean)
enum class WifiLinkState { UNKNOWN, OFF, DISCONNECTED, CONNECTED }
data class SetupWifiLink(val state: WifiLinkState, val ssid: String? = null, val internetAvailable: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("state", state.name).put("ssid", ssid ?: JSONObject.NULL)
        .put("internet_available", internetAvailable)
}
data class WifiSetupCapabilities(val scan: Boolean, val configure: Boolean, val reason: WifiSetupError?)

/** Deliberately not a data class: credentials must not appear in generated diagnostics. */
class WifiSetupCredentials(val ssid: String, val security: String, private val secret: String) {
    init {
        require(WifiProvisioning.validSsid(ssid) && security in setOf("wpa2", "wpa3") &&
            secret.length in 8..63 && secret.all { it.code in 32..126 }) { "Invalid Wi-Fi credentials" }
    }
    internal fun password() = secret
    override fun toString() = "WifiSetupCredentials([redacted])"
}

/** Callbacks and methods run on the owning thread (Android adapter: main). No recording dependency. */
interface ProvisioningWifi {
    fun capabilities(): WifiSetupCapabilities
    fun link(): SetupWifiLink = SetupWifiLink(WifiLinkState.UNKNOWN)
    fun scan(done: (Result<List<SetupNetwork>>) -> Unit)
    fun connect(credentials: WifiSetupCredentials, done: (Result<SetupConnection>) -> Unit)
    fun connectSaved(ssid: String, done: (Result<SetupConnection>) -> Unit) {
        done(Result.failure(WifiSetupException(WifiSetupError.SAVED_NETWORK_NOT_FOUND)))
    }
    fun cancel()
}

data class WifiSetupState(
    val sequence: Long = 0,
    val requestId: String? = null,
    val state: String = "UNCONFIGURED",
    val networks: List<SetupNetwork> = emptyList(),
    val connection: SetupConnection? = null,
    val error: WifiSetupError? = null,
) {
    fun json(): String = JSONObject().put("version", 1).put("sequence", sequence)
        .put("request_id", requestId ?: JSONObject.NULL).put("state", state)
        .put("error", error?.name ?: JSONObject.NULL)
        .put("backend_status", "NOT_CHECKED")
        .put("connection", connection?.let { JSONObject().put("ssid", it.ssid)
            .put("internet_available", it.internetAvailable) } ?: JSONObject.NULL)
        .put("networks", JSONArray(networks.map { JSONObject().put("ssid", it.ssid)
            .put("security", it.security).put("rssi", it.rssi).put("saved", it.saved) })).toString()
}
data class WifiSetupReply(val state: WifiSetupState? = null, val error: WifiSetupError? = null)

/** One authorized provisioning lease. Bounded retries; no passwords in status or exceptions. */
class WifiProvisioning(private val wifi: ProvisioningWifi) : AutoCloseable {
    val working get() = active != null
    var state = WifiSetupState()
        private set
    var onChange: (WifiSetupState) -> Unit = {}
    private class Request(val digest: ByteArray, var result: WifiSetupState)
    private val requests = linkedMapOf<String, Request>()
    internal fun knowsRequest(id: String) = id in requests
    private var active: String? = null
    private var generation = 0L
    private var closed = false

    fun submit(bytes: ByteArray, authorized: Boolean): WifiSetupReply {
        if (!authorized) return WifiSetupReply(error = WifiSetupError.UNAUTHORIZED)
        if (closed) return WifiSetupReply(error = WifiSetupError.CLOSED)
        if (bytes.size !in 1..MAX_COMMAND_BYTES) return WifiSetupReply(error = WifiSetupError.INVALID_REQUEST)
        val command = try { JSONObject(Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()) }
            catch (_: Exception) { return WifiSetupReply(error = WifiSetupError.INVALID_REQUEST) }
        if (command.opt("version") != 1) return WifiSetupReply(error = WifiSetupError.UNSUPPORTED_VERSION)
        val id = command.opt("request_id") as? String
        if (id == null || runCatching { UUID.fromString(id).toString() != id }.getOrDefault(true))
            return WifiSetupReply(error = WifiSetupError.INVALID_REQUEST)
        val op = command.opt("op") as? String
        val fields = setOf("version", "request_id", "op") + when (op) {
            "connect_wifi" -> setOf("ssid", "security", "password")
            "connect_saved_wifi" -> setOf("ssid")
            else -> emptySet()
        }
        if (command.keys().asSequence().toSet() != fields || op !in setOf("get_status", "scan_wifi", "connect_wifi", "connect_saved_wifi", "cancel"))
            return WifiSetupReply(error = WifiSetupError.INVALID_REQUEST)
        if (op == "get_status") return WifiSetupReply(state = state)
        val credentials = if (op == "connect_wifi") parseCredentials(command)
            ?: return WifiSetupReply(error = WifiSetupError.INVALID_REQUEST) else null
        val savedSsid = if (op == "connect_saved_wifi") (command.opt("ssid") as? String)?.takeIf(::validSsid)
            ?: return WifiSetupReply(error = WifiSetupError.INVALID_REQUEST) else null
        // Canonical content fingerprint is memory-only and never returned/logged. Raw passwords are not cached.
        val canonical = JSONArray(fields.sorted().map { command.get(it) }).toString().toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical)
        requests[id]?.let { old ->
            return if (old.digest.contentEquals(digest)) WifiSetupReply(state = old.result)
                else WifiSetupReply(error = WifiSetupError.ID_CONFLICT)
        }
        if (op != "cancel" && active != null) return WifiSetupReply(error = WifiSetupError.BUSY)
        // Reserve one ledger slot so a lease at its operation limit can still cancel work.
        if (requests.size >= MAX_REQUESTS - if (op == "cancel") 0 else 1)
            return WifiSetupReply(error = WifiSetupError.REQUEST_LIMIT)
        if (op == "cancel") {
            val previous = active
            generation++
            active = null
            if (previous != null) runCatching { wifi.cancel() }
            val cancelled = if (previous == null) state else
                state.copy(sequence = state.sequence + 1, state = "ERROR", error = WifiSetupError.CANCELLED)
            previous?.let { requests[it]?.result = cancelled }
            if (previous != null) publish(cancelled)
            if (closed) return WifiSetupReply(state = state)
            requests[id] = Request(digest, cancelled)
            return WifiSetupReply(state = cancelled)
        }
        active = id
        val epoch = ++generation
        val pending = WifiSetupState(state.sequence + 1, id, if (op == "scan_wifi") "SCANNING" else "CONNECTING")
        requests[id] = Request(digest, pending)
        publish(pending)
        if (closed || generation != epoch || active != id) return WifiSetupReply(state = state)
        fun complete(networks: List<SetupNetwork> = emptyList(), connection: SetupConnection? = null, error: WifiSetupError? = null) {
            if (closed || generation != epoch || active != id) return
            active = null
            val result = WifiSetupState(state.sequence + 1, id,
                if (error != null) "ERROR" else if (connection != null) "CONNECTED" else "SCAN_COMPLETE",
                networks, connection, error)
            requests.getValue(id).result = result
            publish(result)
        }
        try {
            if (op == "scan_wifi") wifi.scan { result -> result.fold(
                onSuccess = { rows -> complete(networks = rows.filter { validSsid(it.ssid) }
                    .sortedByDescending { it.rssi }.distinctBy { it.ssid to it.security }.take(MAX_NETWORKS)) },
                onFailure = { complete(error = (it as? WifiSetupException)?.code ?: WifiSetupError.SCAN_FAILED) }) }
            else if (op == "connect_saved_wifi") wifi.connectSaved(savedSsid!!) { result -> result.fold(
                onSuccess = { connection -> complete(connection = connection.takeIf { it.ssid == savedSsid },
                    error = if (connection.ssid != savedSsid) WifiSetupError.CONNECT_FAILED else null) },
                onFailure = { complete(error = (it as? WifiSetupException)?.code ?: WifiSetupError.CONNECT_FAILED) }) }
            else wifi.connect(credentials!!) { result -> result.fold(
                onSuccess = { connection -> complete(connection = connection.takeIf { it.ssid == credentials.ssid },
                    error = if (connection.ssid != credentials.ssid) WifiSetupError.CONNECT_FAILED else null) },
                onFailure = { complete(error = (it as? WifiSetupException)?.code ?: WifiSetupError.CONNECT_FAILED) }) }
        } catch (error: Exception) {
            complete(error = (error as? WifiSetupException)?.code ?:
                if (op == "scan_wifi") WifiSetupError.SCAN_FAILED else WifiSetupError.CONNECT_FAILED)
        }
        return WifiSetupReply(state = requests[id]?.result ?: state)
    }

    private fun publish(next: WifiSetupState) { state = next; onChange(next) }
    override fun close() {
        if (closed) return
        closed = true; generation++; active = null
        runCatching { wifi.cancel() }; requests.clear()
        publish(WifiSetupState(sequence = state.sequence + 1, state = "CLOSED"))
    }

    companion object {
        const val MAX_COMMAND_BYTES = 4096
        const val MAX_REQUESTS = 32
        const val MAX_NETWORKS = 32
        internal fun validSsid(ssid: String) = ssid.toByteArray(Charsets.UTF_8).size in 1..32 &&
            ssid.none { it.code < 32 || it.code == 127 }
        private fun parseCredentials(json: JSONObject): WifiSetupCredentials? {
            val ssid = json.opt("ssid") as? String ?: return null
            val security = json.opt("security") as? String ?: return null
            val password = json.opt("password") as? String ?: return null
            return runCatching { WifiSetupCredentials(ssid, security, password) }.getOrNull()
        }
    }
}
