package org.aerovision.hub.maverick

import UIKit.services.AppErrorCode
import UIKit.services.IEvsAppEvents
import UIKit.services.IEvsCommunicationEvents
import UIKit.services.IEvsGlassesEvents
import UIKit.app.data.BatteryLevel
import UIKit.app.data.BTConstants
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import com.everysight.evskit.android.Evs
import org.aerovision.hub.SideInput
import org.aerovision.hub.GlassesBattery
import java.util.UUID

// SessionActivity grants Bluetooth/location permission before connect(). No metric sources here.
@SuppressLint("MissingPermission")
class MaverickDisplay(
    private val activity: Activity,
    onSideInput: (SideInput) -> Unit,
    private val appearance: HudAppearanceConfig? = configuredHudAppearance(),
    private val onBatteryChanged: (GlassesBattery) -> Unit = {},
    private val onStatus: (String) -> Unit,
) : IEvsAppEvents, IEvsCommunicationEvents, IEvsGlassesEvents {
    val screen = SessionHudScreen(onSideInput, appearance?.colorArgb ?: configuredHudAppearance().colorArgb)
    private var battery = GlassesBattery()
    private var attached = false
    private var initialized = false
    private var started = false
    private var closed = false
    private var connecting = false
    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var selection: AlertDialog? = null
    var ready = false
        private set

    fun start() {
        try {
            val app = Evs.init(activity.applicationContext)
            initialized = true
            app.registerAppEvents(this)
            app.comm().registerCommunicationEvents(this)
            app.glasses().registerGlassesEvents(this)
            check(app.start()) { "SDK did not start" }
            started = true
            app.screens().addScreen(screen)
            attached = true
            if (app.isReady()) onReady() else onStatus("Disconnected")
        } catch (error: Exception) {
            onStatus("SDK unavailable (${error.javaClass.simpleName})")
        }
    }

    /** Connection is independent of simulatorEnabled: synthetic metrics go to real glasses too. */
    fun connect() {
        if (!started || closed || connecting || scanCallback != null || selection != null) return
        val app = Evs.instance()
        if (app.isReady()) {
            onReady()
        } else if (app.comm().hasConfiguredDevice()) {
            connecting = true
            if (!app.comm().connect()) { connecting = false; discover() }
        } else discover()
    }

    private fun discover() {
        try {
            val adapter = activity.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) { onStatus("Bluetooth off"); return }
            if (adapter.isDiscovering) adapter.cancelDiscovery()
            scanner = adapter.bluetoothLeScanner
            val activeScanner = scanner ?: run { onStatus("Bluetooth unavailable"); return }
            val devices = linkedMapOf<String, BluetoothDevice>()
            val service = ParcelUuid(UUID.fromString(BTConstants.serviceUUID))
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    handler.post {
                        if (scanCallback !== this || closed) return@post
                        val name = result.scanRecord?.deviceName ?: result.device.name
                        if (result.scanRecord?.serviceUuids?.contains(service) == true || name?.matches(Regex("EV\\d+")) == true)
                            devices[result.device.address] = result.device
                    }
                }
                override fun onScanFailed(errorCode: Int) {
                    handler.post { if (!closed && scanCallback === this) { stopScan(); onStatus("Scan failed ($errorCode)") } }
                }
            }
            scanCallback = callback
            onStatus("Finding glasses…")
            activeScanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            handler.postDelayed({
                if (closed || scanCallback !== callback) return@postDelayed
                stopScan()
                val found = devices.values.toList()
                when (found.size) {
                    0 -> onStatus("Glasses not found")
                    1 -> connectDevice(found.single())
                    else -> {
                        selection = AlertDialog.Builder(activity).setTitle("Glasses")
                            .setItems(found.map { it.name ?: "Maverick" }.toTypedArray()) { _, index -> connectDevice(found[index]) }
                            .setOnDismissListener { selection = null }
                            .show()
                    }
                }
            }, 6_000)
        } catch (error: SecurityException) {
            stopScan()
            onStatus("Bluetooth permission required")
        }
    }

    private fun connectDevice(device: BluetoothDevice) {
        if (closed) return
        val app = Evs.instance()
        app.comm().setDeviceInfo(device.address, device.name ?: "Maverick")
        connecting = true
        if (!app.comm().connect()) { connecting = false; onStatus("Connection failed") }
    }

    private fun stopScan() {
        scanCallback?.let { callback ->
            try { scanner?.stopScan(callback) } catch (_: SecurityException) { /* Permission was revoked. */ }
        }
        scanCallback = null
        scanner = null
    }

    fun submit(frame: HudFrame) {
        screen.submit(frame)
    }

    override fun onReady() = activity.runOnUiThread {
        if (closed) return@runOnUiThread
        stopScan()
        connecting = false
        ready = true
        val app = Evs.instance()
        // Touch only: no IMU, Garmin or Atlas acquisition is enabled.
        app.sensors().enableTouch(true)
        appearance?.let { app.display().setBrightness(it.brightness.toShort()) }
        val level = app.glasses().batteryPercentage()
        publishBattery(GlassesBattery(
            percentage = level.takeIf { it in 0..100 && app.glasses().batteryLevel() != BatteryLevel.Unknown },
            charging = app.glasses().isChargerConnected(),
        ))
        screen.latestFrame?.let(screen::submit)
        app.display().turnDisplayOn()
        onStatus("Connected")
    }
    override fun onUnReady() = status("Disconnected")
    override fun onDisconnected() = status("Disconnected")
    override fun onConnecting() = status("Connecting glasses…")
    override fun onConnected() = status("Authenticating glasses…")
    override fun onBeginAuth(serial: String, fwVersion: Int) = Unit
    override fun onFailedToConnect() = status("Connection failed")
    override fun onError(errCode: AppErrorCode, description: String) = status("SDK error: $errCode")
    override fun onBatteryChanged(percentage: Int) = activity.runOnUiThread {
        if (!closed && ready) publishBattery(battery.copy(percentage = percentage.takeIf { it in 0..100 }))
    }
    override fun onChargerStateChanged(isChargerConnected: Boolean) = activity.runOnUiThread {
        if (!closed && ready) publishBattery(battery.copy(charging = isChargerConnected))
    }
    private fun publishBattery(next: GlassesBattery) {
        if (next != battery) {
            battery = next
            onBatteryChanged(next)
        }
    }
    private fun status(message: String) = activity.runOnUiThread {
        if (!closed) {
            ready = false
            publishBattery(GlassesBattery())
            connecting = message == "Connecting glasses…" || message == "Authenticating glasses…"
            onStatus(message)
        }
    }

    fun close() {
        publishBattery(GlassesBattery())
        closed = true
        stopScan()
        handler.removeCallbacksAndMessages(null)
        selection?.dismiss()
        selection = null
        if (!initialized) return
        val app = Evs.instance()
        app.unregisterAppEvents(this)
        app.comm().unregisterCommunicationEvents(this)
        app.glasses().unregisterGlassesEvents(this)
        if (ready) {
            app.sensors().enableTouch(false)
            app.display().turnDisplayOff()
        }
        if (attached) app.screens().removeScreen(screen)
        app.comm().disconnect()
        app.stop()
        ready = false
        attached = false
        initialized = false
        started = false
    }
}
