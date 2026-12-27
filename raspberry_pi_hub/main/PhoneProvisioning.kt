package org.aerovision.hub

import org.json.JSONObject

/** Shared request namespace and operation gate for Wi-Fi and equipment on one phone lease. */
class PhoneProvisioning(private val wifiPort: ProvisioningWifi, private val equipmentPort: ProvisioningEquipment) : AutoCloseable {
    private val wifi = WifiProvisioning(wifiPort)
    private val equipment = EquipmentProvisioning(equipmentPort)
    private val families = linkedMapOf<String, String>()
    private var error: WifiSetupError? = null
    private var closed = false
    var onChange: () -> Unit = {}
    init {
        wifi.onChange = { error = null; onChange() }
        equipment.onChange = { error = null; onChange() }
    }
    fun snapshot(): ByteArray = JSONObject().put("version", 1).put("error", error?.name ?: JSONObject.NULL)
        .put("status", JSONObject(wifi.state.json())).put("equipment", equipment.snapshot())
        .put("wifi_link", wifiPort.link().json())
        .put("capabilities", wifiPort.capabilities().let { JSONObject().put("scan_available", it.scan)
            .put("configure_available", it.configure).put("wifi_reason", it.reason?.name ?: JSONObject.NULL) })
        .toString().toByteArray(Charsets.UTF_8)
    fun submit(bytes: ByteArray, authorized: Boolean) {
        if (!authorized) { error = WifiSetupError.UNAUTHORIZED; return }
        if (closed) { error = WifiSetupError.CLOSED; return }
        if (bytes.size !in 1..WifiProvisioning.MAX_COMMAND_BYTES) { error = WifiSetupError.INVALID_REQUEST; return }
        val body = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
        val op = body?.opt("op") as? String
        val id = body?.opt("request_id") as? String
        val family = when (op) {
            "scan_equipment", "connect_equipment", "remove_equipment", "finish_equipment", "cancel_equipment" -> "equipment"
            "scan_wifi", "connect_wifi", "connect_saved_wifi", "cancel", "get_status" -> "wifi"
            else -> { error = WifiSetupError.INVALID_REQUEST; return }
        }
        val old = families[id]
        if (old != null && old != family) { error = WifiSetupError.ID_CONFLICT; return }
        val cancel = op in setOf("cancel", "cancel_equipment")
        if (old == null && op != "get_status") {
            if (families.size >= if (cancel) 32 else 30) { error = WifiSetupError.REQUEST_LIMIT; return }
            if ((family == "wifi" && equipment.working || family == "equipment" && wifi.working) && !cancel) {
                error = WifiSetupError.BUSY; return
            }
        }
        error = if (family == "wifi") wifi.submit(bytes, true).error else equipment.submit(bytes, true)
        if (id != null && op != "get_status" && (wifi.knowsRequest(id) || equipment.knowsRequest(id))) families[id] = family
    }
    override fun close() {
        if (closed) return
        closed = true
        wifi.onChange = {}; equipment.onChange = {}
        wifi.close(); equipment.close(); families.clear()
    }
}
