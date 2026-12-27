package org.aerovision.hub

import UIKit.app.data.BTConstants
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.aerovision.hub.garmin_hrm.HeartRateProtocol
import org.aerovision.hub.vakaros_atlas.AtlasProtocol
import java.util.UUID

/** Phone lease operations. Connections belong to HubEquipment/LiveSensorService, never the browser. */
@SuppressLint("MissingPermission")
class AndroidEquipment(private val hub: HubApplication) : ProvisioningEquipment {
    private val handler = Handler(Looper.getMainLooper())
    private val equipment get() = hub.equipment
    private val bluetooth get() = hub.getSystemService(BluetoothManager::class.java)?.adapter
    private var scanner: BluetoothLeScanner? = null
    private var scan: ScanCallback? = null
    private var editing = false
    private var generation = 0L

    override fun sources() = equipment.sources()
    override fun sessionOpen() = hub.controller.state.let { it.hasSession || it.recordingBusy || it.accountBusy }
    override fun wifiConnected() = hub.controller.state.wifi == WifiStatus.CONNECTED
    override fun recoveryProblem() = equipment.recoveryFailed
    override fun configurationPending() = equipment.hasDraft || hub.controller.state.configurationBusy
    override fun surferSignedIn() = hub.controllerAuth?.current != null
    private fun begin() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (sessionOpen()) throw WifiSetupException(WifiSetupError.SESSION_OPEN)
        if (hub.controller.state.simulatorEnabled) throw WifiSetupException(WifiSetupError.LIVE_MODE_REQUIRED)
        if (LiveSensorService.requiredBluetoothPermissions().any { hub.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED })
            throw WifiSetupException(WifiSetupError.PERMISSION_REQUIRED)
        if (bluetooth?.isEnabled != true) throw WifiSetupException(WifiSetupError.BLUETOOTH_OFF)
        equipment.start()
        if (!editing) {
            equipment.glasses.stopDiscovery()
            equipment.beginDraft()
            editing = true
            hub.controller.configureEquipment(true)
        }
        equipment.monitor()
    }
    override fun scan(kind: EquipmentKind, done: (Result<List<EquipmentCandidate>>) -> Unit) {
        begin(); stopWork()
        val epoch = generation
        val found = linkedMapOf<String, EquipmentCandidate>()
        val active = bluetooth!!.bluetoothLeScanner ?: throw WifiSetupException(WifiSetupError.SCAN_FAILED)
        scanner = active
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post {
                    if (scan !== this || generation != epoch) return@post
                    val name = equipmentName(result.scanRecord?.deviceName).orEmpty()
                    val services = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
                    val matches = when (kind) {
                        EquipmentKind.HR -> HeartRateProtocol.SERVICE in services || name.contains("HRM", true) || name.contains("Garmin", true)
                        EquipmentKind.ATLAS -> AtlasProtocol.atlasHint(name, services)
                        EquipmentKind.GLASSES -> UUID.fromString(BTConstants.serviceUUID) in services || name.matches(Regex("EV\\d+"))
                    }
                    if (matches && (found.size < EquipmentProvisioning.MAX_CANDIDATES || result.device.address in found))
                        found[result.device.address] = EquipmentCandidate(kind, result.device.address,
                            name.ifEmpty { kind.name.lowercase().replaceFirstChar(Char::uppercase) }, result.rssi)
                }
            }
            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    if (scan !== this || generation != epoch) return@post
                    stopWork(); done(Result.failure(WifiSetupException(WifiSetupError.SCAN_FAILED)))
                }
            }
        }
        scan = callback
        active.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        handler.postDelayed({
            if (scan !== callback || generation != epoch) return@postDelayed
            stopWork(); done(Result.success(found.values.sortedByDescending { it.rssi }))
        }, 8_000)
    }
    override fun connect(candidate: EquipmentCandidate, done: (Result<Unit>) -> Unit) {
        begin(); stopWork()
        if (sources().any { it.kind != candidate.kind && it.address == candidate.address })
            throw WifiSetupException(WifiSetupError.SOURCE_IN_USE)
        if (sources().any { it.kind == candidate.kind && it.address == candidate.address && it.connected }) { done(Result.success(Unit)); return }
        val epoch = generation
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var glassesStarted = candidate.kind != EquipmentKind.GLASSES
        if (candidate.kind == EquipmentKind.GLASSES) {
            if (equipment.glasses.ready && equipment.glasses.address == candidate.address) { done(Result.success(Unit)); return }
            equipment.glasses.disconnect(); equipment.disableGlasses(false)
        } else equipment.select(candidate.kind, candidate.address, candidate.name)
        val poll = object : Runnable {
            override fun run() {
                if (generation != epoch) return
                try {
                    if (!glassesStarted && !equipment.glasses.linkConnected) {
                        glassesStarted = true
                        equipment.glasses.connectDevice(bluetooth!!.getRemoteDevice(candidate.address), candidate.name)
                    }
                    val selected = sources().single { it.kind == candidate.kind }
                    if (selected.address == candidate.address && selected.connected) { done(Result.success(Unit)); return }
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        cancel(); done(Result.failure(WifiSetupException(WifiSetupError.CONNECT_TIMEOUT))); return
                    }
                    handler.postDelayed(this, 250)
                } catch (_: Exception) { cancel(); done(Result.failure(WifiSetupException(WifiSetupError.CONNECT_FAILED))) }
            }
        }
        handler.post(poll)
    }
    override fun remove(kind: EquipmentKind): Result<Unit> = runCatching {
        begin(); stopWork()
        if (kind == EquipmentKind.GLASSES) { equipment.disableGlasses(true); equipment.glasses.disconnect() }
        else equipment.select(kind, null, null)
    }
    override fun finish(): Result<Unit> = runCatching {
        if (sessionOpen()) throw WifiSetupException(WifiSetupError.SESSION_OPEN)
        if (sources().none { it.connected }) throw WifiSetupException(WifiSetupError.NO_CONNECTED_DEVICE)
        stopWork(); equipment.finishDraft(); editing = false; hub.controller.configureEquipment(false)
    }
    private fun stopWork() {
        generation++; handler.removeCallbacksAndMessages(null)
        val callback = scan; scan = null
        if (callback != null) runCatching { scanner?.stopScan(callback) }
        scanner = null
    }
    override fun cancel() {
        stopWork()
        if (!editing && !equipment.hasDraft) return
        editing = false
        try {
            equipment.restoreDraft()
            equipment.monitor()
            hub.controller.configureEquipment(false)
        } catch (error: Exception) { equipment.failedRecovery(); throw error }
    }
}
