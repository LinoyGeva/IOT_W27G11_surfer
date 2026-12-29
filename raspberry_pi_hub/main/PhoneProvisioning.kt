package org.aerovision.hub

import org.json.JSONObject

/** Shared request namespace and operation gate for Wi-Fi and equipment on one phone lease. */
class PhoneProvisioning(private val wifiPort: ProvisioningWifi, private val equipmentPort: ProvisioningEquipment,
                        accountPort: ProvisioningAccount? = null,
                        private val health: () -> List<SetupHealth> = { emptyList() },
                        now: () -> Long = { System.nanoTime() / 1_000_000 },
                        utc: () -> java.time.Instant? = { null }) : AutoCloseable {
    private val wifi = WifiProvisioning(wifiPort)
    private val equipment = EquipmentProvisioning(equipmentPort)
    private val account = accountPort?.let(::AccountProvisioning)
    private val diagnostics = SetupDiagnostics(now, utc)
    private var diagnosticTarget = accountPort?.snapshot()?.optString("current_user_id")?.takeIf { it != "null" && it.isNotEmpty() }
    private val families = linkedMapOf<String, String>()
    private var error: WifiSetupError? = null
    private var closed = false
    var onChange: () -> Unit = {}
    init {
        wifi.onChange = { error = null; observe(); onChange() }
        equipment.onChange = { error = null; observe(); onChange() }
        account?.onChange = { error = null; observe(); onChange() }
    }
    private fun observe() {
        diagnostics.observe("wifi", JSONObject(wifi.state.json()))
        diagnostics.observe("equipment", equipment.snapshot())
        account?.let { diagnostics.observe("account", it.snapshot().put("request_id", it.diagnosticRequestId ?: JSONObject.NULL)) }
    }
    fun diagnosticPage(after: Long): ByteArray {
        check(!closed)
        return diagnostics.page(after, runCatching(health).getOrElse { listOf(SetupHealth("HEALTH_UNAVAILABLE")) })
    }
    fun snapshot(): ByteArray {
        val identity = account?.snapshot()
        val network = JSONObject(wifi.state.json())
        val gear = equipment.snapshot()
        if (identity?.optJSONObject("challenge") != null) {
            // Preserve the bounded BLE reply during login; engine results remain intact.
            network.put("networks", org.json.JSONArray()); gear.put("candidates", org.json.JSONArray())
        }
        return JSONObject().put("version", 1).put("error", error?.name ?: JSONObject.NULL)
        .put("status", network).put("equipment", gear)
        .put("account", identity ?: JSONObject.NULL)
        .put("wifi_link", wifiPort.link().json())
        .put("capabilities", wifiPort.capabilities().let { JSONObject().put("scan_available", it.scan)
            .put("configure_available", it.configure).put("wifi_reason", it.reason?.name ?: JSONObject.NULL) })
        .toString().toByteArray(Charsets.UTF_8)
    }
    fun submit(bytes: ByteArray, authorized: Boolean) {
        applyCommand(bytes, authorized)
        if (authorized && !closed) error?.let {
            val id = runCatching { JSONObject(String(bytes, Charsets.UTF_8)).optString("request_id") }.getOrNull()
            diagnostics.rejected("setup", it, id)
        }
    }
    private fun applyCommand(bytes: ByteArray, authorized: Boolean) {
        if (!authorized) { error = WifiSetupError.UNAUTHORIZED; return }
        if (closed) { error = WifiSetupError.CLOSED; return }
        if (bytes.size !in 1..WifiProvisioning.MAX_COMMAND_BYTES) { error = WifiSetupError.INVALID_REQUEST; return }
        val body = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
        val op = body?.opt("op") as? String
        val id = body?.opt("request_id") as? String
        val family = when (op) {
            "scan_equipment", "connect_equipment", "remove_equipment", "finish_equipment", "cancel_equipment" -> "equipment"
            "scan_wifi", "connect_wifi", "connect_saved_wifi", "cancel", "get_status" -> "wifi"
            "prepare_surfer_login", "connect_surfer", "cancel_surfer_login" -> if (account != null) "account" else {
                error = WifiSetupError.DEVICE_SETUP_UNAVAILABLE; return
            }
            else -> { error = WifiSetupError.INVALID_REQUEST; return }
        }
        val old = families[id]
        if (old != null && old != family) { error = WifiSetupError.ID_CONFLICT; return }
        val cancel = op in setOf("cancel", "cancel_equipment", "cancel_surfer_login")
        if (old == null && op != "get_status") {
            if (families.size >= if (cancel) 32 else 29) { error = WifiSetupError.REQUEST_LIMIT; return }
            if ((family != "wifi" && wifi.working || family != "equipment" && equipment.working || family != "account" && account?.working == true) && !cancel) {
                error = WifiSetupError.BUSY; return
            }
        }
        if (op == "prepare_surfer_login") {
            val target = body?.optString("user_id")?.takeIf { runCatching { java.util.UUID.fromString(it).toString() == it }.getOrDefault(false) }
            if (target != null) {
                if (diagnosticTarget != null && diagnosticTarget != target) diagnostics.clear()
                diagnosticTarget = target
            }
        }
        error = when (family) { "wifi" -> wifi.submit(bytes, true).error; "equipment" -> equipment.submit(bytes, true); else -> account!!.submit(bytes) }
        if (id != null && op != "get_status" && (wifi.knowsRequest(id) || equipment.knowsRequest(id) || account?.knowsRequest(id) == true)) families[id] = family
    }
    override fun close() {
        if (closed) return
        closed = true
        wifi.onChange = {}; equipment.onChange = {}; account?.onChange = {}
        wifi.close(); equipment.close(); account?.close(); families.clear()
    }
}
