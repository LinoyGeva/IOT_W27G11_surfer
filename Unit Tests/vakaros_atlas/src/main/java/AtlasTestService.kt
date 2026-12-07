package org.aerovision.vakarostest

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanResult
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.*
import java.util.Locale

/** One live receiver shared by ADB and the optional Activity. No UI is needed to start it. */
class AtlasTestService : Service() {
    inner class LocalBinder : Binder() { val service get() = this@AtlasTestService }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var ble: AtlasBle
    private var wakeLock: PowerManager.WakeLock? = null
    private var wasFresh = false
    var observer: (() -> Unit)? = null
    var statusText = "Ready. Scan or start the test from ADB."
        private set
    var sample: AtlasSample? = null
        private set
    var receivedMs: Long? = null
        private set
    var selectedAddress: String? = null
        private set
    val devices = linkedMapOf<String, Pair<ScanResult, Boolean>>()
    private val freshnessTick = object : Runnable {
        override fun run() {
            val fresh = AtlasProtocol.fresh(receivedMs, SystemClock.elapsedRealtime())
            if (wasFresh && !fresh) {
                ble.log("STALE age_ms=${SystemClock.elapsedRealtime() - receivedMs!!} values=unavailable")
                observer?.invoke()
            }
            wasFresh = fresh
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ble = AtlasBle(this,
            status = { statusText = it; observer?.invoke() },
            device = { result, hint ->
                devices[result.device.address] = result to hint
                observer?.invoke()
                // Only connect to the address explicitly supplied by the operator.
                if (selectedAddress == result.device.address) ble.connect(result.device)
            },
            reading = { next, time ->
                if (!wasFresh && receivedMs != null) ble.log("STREAM_RESUMED")
                sample = next
                receivedMs = time
                wasFresh = AtlasProtocol.fresh(time, SystemClock.elapsedRealtime())
                observer?.invoke()
            },
            clear = {
                sample = null
                receivedMs = null
                wasFresh = false
                observer?.invoke()
            },
        )
        ble.log("SERVICE created Android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} model=${Build.MODEL}")
        handler.post(freshnessTick)
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.getStringExtra("action") ?: "connect"
        if (action == "stop") {
            ble.disconnect()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            check(requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
                "Bluetooth permissions missing; install with adb install -r -g"
            }
            require(action == "scan" || action == "connect") { "Use action scan, connect or stop" }
            val address = intent?.getStringExtra("device")?.uppercase(Locale.ROOT)
            require(action != "connect" || (address != null && BluetoothAdapter.checkBluetoothAddress(address))) {
                "Provide --es device AA:BB:CC:DD:EE:FF; no automatic name selection"
            }
            startReceiverForeground()
            acquireWakeLock()
            devices.clear()
            selectedAddress = if (action == "connect") address else null
            observer?.invoke()
            ble.scan(selectedAddress)
        } catch (error: Exception) {
            statusText = "FAILED: ${error.message}"
            ble.log(statusText)
            ble.close()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        // A new run always requires an explicit command after process death.
        return START_NOT_STICKY
    }

    private fun startReceiverForeground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("vakaros-test", "Vakaros live test", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, AtlasActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, AtlasTestService::class.java).putExtra("action", "stop"), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "vakaros-test")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Vakaros live test")
            .setContentText("BLE receiver running · tap to view values")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
    }

    @SuppressLint("WakelockTimeout") // Explicit bench run: released on Stop or service destruction.
    private fun acquireWakeLock() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VakarosTest:receiver")
                .apply { acquire() }
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    fun logReference(note: String) {
        val now = SystemClock.elapsedRealtime()
        val current = sample.takeIf { AtlasProtocol.fresh(receivedMs, now) }
        ble.log("REFERENCE note=[$note] values=${current ?: "unavailable"} sog_knots=${current?.sogKnots} trim_signed=${current?.let { AtlasProtocol.signed(it.trimRaw) }} heel_signed=${current?.let { AtlasProtocol.signed(it.heelRaw) }} heading_verified=false cog_mapping=human_screen_confirmed")
    }

    override fun onDestroy() {
        handler.removeCallbacks(freshnessTick)
        ble.close()
        ble.log("SERVICE stopped")
        releaseWakeLock()
        observer = null
        super.onDestroy()
    }

    companion object {
        fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}
