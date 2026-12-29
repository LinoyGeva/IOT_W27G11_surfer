package org.aerovision.hub

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import org.aerovision.hub.maverick.HudScene
import org.aerovision.hub.maverick.MaverickDisplay
import org.json.JSONArray
import org.json.JSONObject

/** One SDK/display owner for both the optional Pi screen and phone setup. Main thread only. */
class HubEquipment(private val hub: HubApplication) {
    private val main = Handler(Looper.getMainLooper())
    private val selection = SensorSelection(hub)
    private val preferences = hub.getSharedPreferences("equipment-setup", Context.MODE_PRIVATE)
    private val connections = mutableMapOf<SensorKind, Pair<String?, ConnectionState>>()
    private val links = mutableMapOf<SensorKind, Pair<String?, String>>()
    private val listeners = mutableSetOf<(String) -> Unit>()
    private var checkedRecovery = false
    var recoveryFailed = false; private set
    val hasDraft get() = preferences.contains("pending_baseline")
    var glassesStatus = "Disconnected"; private set
    val glasses = MaverickDisplay(hub, { input ->
        val at = SystemClock.elapsedRealtime()
        if (Looper.myLooper() == Looper.getMainLooper()) hub.controller.sideInput(input, at)
        else main.post { hub.controller.sideInput(input, at) }
    },
        onBatteryChanged = { hub.controller.updateGlassesBattery(it) }) { message ->
        glassesStatus = message
        listeners.toList().forEach { it(message) }
    }
    val glassesDisabled get() = preferences.getBoolean("glasses_disabled", false)
    fun disableGlasses(disabled: Boolean) { preferences.edit().putBoolean("glasses_disabled", disabled).apply() }
    fun listen(listener: (String) -> Unit) { listeners += listener; listener(glassesStatus) }
    fun unlisten(listener: (String) -> Unit) { listeners -= listener }
    fun frame(state: SessionUiState) { glasses.submit(HudScene.frame(state)) }
    fun start() {
        glasses.start()
        if (!checkedRecovery) {
            checkedRecovery = true
            if (hasDraft) {
                hub.controller.configureEquipment(true)
                runCatching { restoreDraft() }.onSuccess { hub.controller.configureEquipment(false) }
                    .onFailure { recoveryFailed = true }
            }
        }
        frame(hub.controller.state)
    }
    fun beginDraft() {
        if (preferences.contains("pending_baseline")) return
        val saved = JSONArray(sources().map { JSONObject().put("kind", it.kind.name)
            .put("address", it.address ?: JSONObject.NULL).put("name", it.name ?: JSONObject.NULL) })
        check(preferences.edit().putString("pending_baseline", saved.toString())
            .putBoolean("baseline_glasses_disabled", glassesDisabled).commit())
    }
    fun finishDraft() {
        check(preferences.edit().remove("pending_baseline").remove("baseline_glasses_disabled").commit())
        recoveryFailed = false
    }
    fun restoreDraft() {
        val saved = preferences.getString("pending_baseline", null) ?: return
        val rows = JSONArray(saved)
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val kind = EquipmentKind.valueOf(row.getString("kind"))
            val address = if (row.isNull("address")) null else row.getString("address")
            val name = if (row.isNull("name")) null else row.getString("name")
            val sensor = sensor(kind)
            if (sensor != null) {
                if (selection.address(sensor) != address) {
                    if (address == null) selection.clear(sensor) else selection.select(sensor, address)
                    links.remove(sensor)
                }
                selection.name(sensor, name)
            } else {
                val disabled = preferences.getBoolean("baseline_glasses_disabled", false)
                if (glasses.address != address || glassesDisabled != disabled) {
                    glasses.disconnect(); glasses.configureTarget(address, name)
                }
                disableGlasses(disabled)
            }
        }
        finishDraft()
    }
    fun failedRecovery() { recoveryFailed = true; hub.controller.configureEquipment(true) }
    fun monitor(reconnect: SensorKind? = null) {
        start()
        hub.controller.monitorEquipment(true)
        if (!glassesDisabled && glasses.address != null) glasses.connect()
        if (LiveSensorService.requiredBluetoothPermissions().all { hub.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            val intent = Intent(hub, LiveSensorService::class.java)
            if (reconnect != null) intent.setAction(LiveSensorService.RECONNECT_SOURCE).putExtra(LiveSensorService.EXTRA_SOURCE, reconnect.name)
            hub.startForegroundService(intent)
        }
    }
    fun sensorConnection(kind: SensorKind, address: String?, state: ConnectionState) { connections[kind] = address to state }
    fun sensorConnection(kind: SensorKind): ConnectionState {
        val address = selection.address(kind) ?: return ConnectionState.DISCONNECTED
        return connections[kind]?.takeIf { it.first == address }?.second ?: ConnectionState.DISCONNECTED
    }
    fun glassesConnection(): ConnectionState = when {
        glassesDisabled -> ConnectionState.DISCONNECTED
        runCatching { glasses.linkConnected }.getOrDefault(false) -> ConnectionState.CONNECTED
        glasses.attemptingConnection -> ConnectionState.ATTEMPTING
        else -> ConnectionState.DISCONNECTED
    }
    fun sensorStatus(kind: SensorKind, address: String?, status: String) { links[kind] = address to status }
    fun sensor(kind: EquipmentKind) = when (kind) {
        EquipmentKind.HR -> SensorKind.HR
        EquipmentKind.ATLAS -> SensorKind.ATLAS
        EquipmentKind.GLASSES -> null
    }
    fun select(kind: EquipmentKind, address: String?, name: String?) {
        val sensor = sensor(kind) ?: return
        if (address == null) selection.clear(sensor) else selection.select(sensor, address)
        selection.name(sensor, name)
        links.remove(sensor) // Old readiness must never validate a new address.
        monitor(if (address != null) sensor else null)
    }
    fun sources(): List<EquipmentSource> = EquipmentKind.entries.map { kind ->
        val sensor = sensor(kind)
        if (sensor == null) EquipmentSource(kind, if (glassesDisabled) null else glasses.address,
            if (glassesDisabled) null else equipmentName(glasses.name), !glassesDisabled && glasses.ready, false,
            if (glasses.ready && !glassesDisabled) "CONNECTED" else if (glassesStatus.contains("Connecting") || glassesStatus.contains("Authenticating")) "CONNECTING" else "DISCONNECTED")
        else {
            val address = selection.address(sensor)
            val status = links[sensor]?.takeIf { it.first == address }?.second
            val connected = address != null && status in setOf("Live", "Waiting for live data", "Activation sent; waiting for live data")
            val fresh = if (sensor == SensorKind.HR) hub.controller.state.sensors.heartRate else hub.controller.state.sensors.atlas
            EquipmentSource(kind, address, equipmentName(selection.name(sensor)), connected, connected && fresh,
                when { address == null -> "NOT_SELECTED"; connected && fresh -> "LIVE"; connected -> "WAITING_FOR_DATA"
                    status?.contains("retry") == true -> "RETRYING"; else -> "CONNECTING" })
        }
    }
}
