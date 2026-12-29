package org.aerovision.hub.maverick

import UIKit.services.AppErrorCode
import UIKit.services.IEvsAppEvents
import UIKit.services.IEvsCommunicationEvents
import UIKit.services.IEvsGlassesEvents
import UIKit.app.data.BatteryLevel
import UIKit.app.data.BTConstants
import android.annotation.SuppressLint
import android.content.Context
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

// Hub UI/setup service grants Bluetooth permissions. No metric sources here.
@SuppressLint("MissingPermission")
class MaverickDisplay(
    private val context: Context,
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
    private var connectionWanted = false
    private var retryPending = false
    val attemptingConnection get() = !closed && (connecting || scanCallback != null || retryPending)
    private var retryDelay = 3_000L
    private val handler = Handler(Looper.getMainLooper())
    private val retry: Runnable = Runnable {
        retryPending = false
        if (!closed && connectionWanted && !ready) {
            if (runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled }.getOrDefault(false) != true) status("Bluetooth off or permission required")
            else connect()
        }
    }
    private val connectionTimeout = Runnable {
        if (!closed && connecting) {
            runCatching { Evs.instance().comm().disconnect() }
            status("Glasses connection timed out")
        }
    }
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    var onChoose: ((List<BluetoothDevice>) -> Unit)? = null
    var ready = false
        private set

    fun start() {
        if (started || closed) return
        try {
            val app = Evs.init(context.applicationContext)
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
        connectionWanted = true
        handler.removeCallbacks(retry)
        retryPending = false
        if (!started || closed || connecting || scanCallback != null) return
        try {
            val app = Evs.instance()
            if (app.isReady()) {
                onReady()
            } else if (app.comm().hasConfiguredDevice()) {
                connecting = true
                handler.postDelayed(connectionTimeout, 30_000)
                if (!app.comm().connect()) { connecting = false; handler.removeCallbacks(connectionTimeout); status("Connection failed") }
            } else discover()
        } catch (error: Exception) {
            connecting = false
            status("Glasses connection failed (${error.javaClass.simpleName})")
        }
    }

    private fun discover() {
        try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) { status("Bluetooth off"); return }
            if (adapter.isDiscovering) adapter.cancelDiscovery()
            scanner = adapter.bluetoothLeScanner
            val activeScanner = scanner ?: run { status("Bluetooth unavailable"); return }
            val devices = linkedMapOf<String, BluetoothDevice>()
            val service = ParcelUuid(UUID.fromString(BTConstants.serviceUUID))
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    handler.post {
                        if (scanCallback !== this || closed) return@post
                        val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull()
                        if (result.scanRecord?.serviceUuids?.contains(service) == true || name?.matches(Regex("EV\\d+")) == true)
                            devices[result.device.address] = result.device
                    }
                }
                override fun onScanFailed(errorCode: Int) {
                    handler.post { if (!closed && scanCallback === this) { stopScan(); status("Scan failed ($errorCode)") } }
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
                    0 -> status("Glasses not found")
                    1 -> connectDevice(found.single())
                    else -> {
                        onChoose?.invoke(found) ?: status("Choose glasses from the phone")
                    }
                }
            }, 6_000)
        } catch (error: SecurityException) {
            stopScan()
            status("Bluetooth permission required")
        }
    }

    fun connectDevice(device: BluetoothDevice, name: String? = null) {
        connectionWanted = true
        if (closed) return
        try {
            val app = Evs.instance()
            app.comm().setDeviceInfo(device.address, name ?: device.name ?: "Maverick")
            connecting = true
            handler.removeCallbacks(connectionTimeout)
            handler.postDelayed(connectionTimeout, 30_000)
            if (!app.comm().connect()) { connecting = false; status("Connection failed") }
        } catch (error: Exception) {
            status("Glasses connection failed (${error.javaClass.simpleName})")
        }
    }

    private fun stopScan() {
        scanCallback?.let { callback ->
            try { scanner?.stopScan(callback) } catch (_: SecurityException) { /* Permission was revoked. */ }
        }
        scanCallback = null
        scanner = null
    }
    fun stopDiscovery() = stopScan()

    fun submit(frame: HudFrame) {
        screen.submit(frame)
    }

    override fun onReady() = onMain {
        if (closed) return@onMain
        stopScan()
        connecting = false
        ready = true
        retryDelay = 3_000L
        handler.removeCallbacks(retry)
        retryPending = false
        handler.removeCallbacks(connectionTimeout)
        val app = Evs.instance()
        // Touch only in the glasses SDK; HR/Atlas acquisition belongs to the sensor service.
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
    override fun onBatteryChanged(percentage: Int) = onMain {
        if (!closed && ready) publishBattery(battery.copy(percentage = percentage.takeIf { it in 0..100 }))
    }
    override fun onChargerStateChanged(isChargerConnected: Boolean) = onMain {
        if (!closed && ready) publishBattery(battery.copy(charging = isChargerConnected))
    }
    private fun publishBattery(next: GlassesBattery) {
        if (next != battery) {
            battery = next
            onBatteryChanged(next)
        }
    }
    private fun status(message: String): Unit = onMain {
        if (!closed) {
            ready = false
            publishBattery(GlassesBattery())
            connecting = message == "Connecting glasses…" || message == "Authenticating glasses…"
            if (!connecting) handler.removeCallbacks(connectionTimeout)
            onStatus(message)
            if (!connecting && connectionWanted && started) {
                handler.removeCallbacks(retry)
                retryPending = true
                handler.postDelayed(retry, retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(30_000L)
            }
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post(action)
    }
    val linkConnected: Boolean get() = started && Evs.instance().comm().isConnected()
    val address: String? get() = if (started) Evs.instance().comm().getDeviceId()?.takeIf { it.isNotEmpty() } else null
    val name: String? get() = if (started) Evs.instance().comm().getDeviceName()?.takeIf { it.isNotEmpty() } else null
    fun configureTarget(address: String?, name: String?) {
        if (started) Evs.instance().comm().setDeviceInfo(address, name)
    }

    fun disconnect() {
        connectionWanted = false
        retryPending = false
        connecting = false
        stopScan()
        handler.removeCallbacksAndMessages(null)
        if (started) Evs.instance().comm().disconnect()
        status("Disconnected")
    }

    fun close() {
        publishBattery(GlassesBattery())
        retryPending = false
        closed = true
        connectionWanted = false
        stopScan()
        handler.removeCallbacksAndMessages(null)
        onChoose = null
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
