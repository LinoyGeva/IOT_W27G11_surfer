package org.aerovision.hub

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.*
import android.util.Log
import org.aerovision.hub.garmin_hrm.GarminHrm
import org.aerovision.hub.vakaros_atlas.VakarosAtlas
import java.time.Instant

/** Acquires original sensor events; local recording is owned by the application worker. */
class LiveSensorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val controller get() = (application as HubApplication).controller
    private val telemetry = LiveTelemetry()
    private lateinit var selection: SensorSelection
    private lateinit var hr: GarminHrm
    private lateinit var atlas: VakarosAtlas
    private var wakeLock: PowerManager.WakeLock? = null
    private var renewWakeAt = 0L
    private var hrAddress: String? = null
    private var atlasAddress: String? = null
    private var hrStatus = "Select HR band"
    private var atlasStatus = "Select Atlas"
    private var started = false

    override fun onCreate() {
        super.onCreate()
        // Meet Android's foreground deadline before constructing Bluetooth adapters.
        startReceiverForeground()
        selection = SensorSelection(this)
        hr = GarminHrm(this, {
            if (hrStatus != it) log("source=hr address=$hrAddress status=$it")
            hrStatus = it
            (application as HubApplication).equipment.sensorStatus(SensorKind.HR, hrAddress, it)
        }, telemetry::clearHeartRate) { sample, received ->
            if (controller.state.liveSensorsWanted) telemetry.heartRate(sample, received)
            if (accepting()) {
                controller.capture("heart_rate", RecordedSamples.heartRate(sample), received * 1_000_000, controller.state.inputGeneration)
                log("source=hr address=$hrAddress mono_ms=$received bpm=${sample.bpm} contact=${sample.contactDetected}")
            }
        }
        atlas = VakarosAtlas(this, {
            if (atlasStatus != it) log("source=atlas address=$atlasAddress status=$it")
            atlasStatus = it
            (application as HubApplication).equipment.sensorStatus(SensorKind.ATLAS, atlasAddress, it)
        }, telemetry::clearAtlas) { sample, received ->
            if (controller.state.liveSensorsWanted) telemetry.atlas(sample, received)
            if (accepting()) {
                controller.capture("atlas", RecordedSamples.atlas(sample), received * 1_000_000, controller.state.inputGeneration)
                log("source=atlas address=$atlasAddress mono_ms=$received sog_mps=${sample.sogMetersPerSecond} cog_deg=${sample.cogDegrees} hdg_deg=${sample.headingCandidateDegrees} heading_reference=unverified heel_raw=${sample.heelRaw} trim_raw=${sample.trimRaw}")
            }
        }
    }

    private fun accepting(): Boolean = controller.state.let {
        it.active && !it.recordingBusy && !it.simulatorEnabled
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            check(requiredBluetoothPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
                "Bluetooth permission required"
            }
            // An explicit phone selection retries now instead of waiting for an old
            // exponential backoff. Ongoing sessions never accept this reconfiguration.
            if (intent?.action == RECONNECT_SOURCE && !controller.state.hasSession) {
                when (intent.getStringExtra(EXTRA_SOURCE)) {
                    SensorKind.HR.name -> { hr.stop(); hrAddress = null; hrStatus = "Finding selected device" }
                    SensorKind.ATLAS.name -> { atlas.stop(); atlasAddress = null; atlasStatus = "Finding selected device" }
                }
            }
            if (!started) {
                started = true
                wakeLock = getSystemService(PowerManager::class.java).newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "AeroVision:LiveSensors").apply {
                        setReferenceCounted(false)
                        acquire(WAKE_LEASE_MS)
                    }
                renewWakeAt = SystemClock.elapsedRealtime() + WAKE_RENEW_MS
                handler.post(tick)
            }
        } catch (error: Exception) {
            controller.sensorsStopped("Sensors unavailable: ${error.message}")
            stopSelf()
        }
        return START_NOT_STICKY // Process death/reboot never silently resumes a session.
    }

    private val tick = object : Runnable {
        override fun run() {
            val state = controller.state
            if (!state.liveSensorsWanted) {
                stopSelf()
                return
            }
            // Keep links through Start/Pause/Resume. RecordingWorker rejects samples received
            // before its monotonic start/resume boundary, including queued BLE callbacks.
            val selectedHr = selection.address(SensorKind.HR)
            val selectedAtlas = selection.address(SensorKind.ATLAS)
            if (selectedHr != hrAddress) {
                hr.stop()
                hrAddress = selectedHr
                selectedHr?.let(hr::start)
            }
            if (selectedAtlas != atlasAddress) {
                atlas.stop()
                atlasAddress = selectedAtlas
                selectedAtlas?.let(atlas::start)
            }
            (application as HubApplication).equipment.sensorConnection(SensorKind.HR, hrAddress, hr.connectionState)
            (application as HubApplication).equipment.sensorConnection(SensorKind.ATLAS, atlasAddress, atlas.connectionState)
            val now = SystemClock.elapsedRealtime()
            if (now >= renewWakeAt) {
                wakeLock?.acquire(WAKE_LEASE_MS)
                renewWakeAt = now + WAKE_RENEW_MS
            }
            val heart = if (hrAddress == null) "Select HR band" else
                if (hrStatus == "Live") telemetry.heartRateQuality(now) else hrStatus
            val board = if (atlasAddress == null) "Select Atlas" else
                if (atlasStatus == "Live" && !telemetry.atlasFresh(now)) "Waiting / stale" else atlasStatus
            controller.acceptLive(telemetry.metrics(now), "HR: $heart\nAtlas: $board", state.inputGeneration,
                telemetry.availability(now))
            handler.postDelayed(this, PUBLISH_INTERVAL_MS)
        }
    }

    private fun startReceiverForeground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("live-sensors", "Live sailing sensors", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, SessionActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "live-sensors")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("AeroVision · sensor connections")
            .setContentText("Checking HR band and Atlas. Samples are saved only while recording.")
            .setContentIntent(open).setOngoing(true).build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
    }

    private fun log(message: String) {
        Log.i("AeroVisionLive", "utc=${Instant.now()} input_mode=live session=${controller.state.sessionNumber} generation=${controller.state.inputGeneration} $message")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        hr.stop()
        atlas.stop()
        (application as HubApplication).equipment.sensorStatus(SensorKind.HR, hrAddress, "Disconnected")
        (application as HubApplication).equipment.sensorStatus(SensorKind.ATLAS, atlasAddress, "Disconnected")
        (application as HubApplication).equipment.sensorConnection(SensorKind.HR, hrAddress, ConnectionState.DISCONNECTED)
        (application as HubApplication).equipment.sensorConnection(SensorKind.ATLAS, atlasAddress, ConnectionState.DISCONNECTED)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        controller.sensorsStopped("Sensors stopped; reopen AeroVision to reconnect")
        stopForeground(STOP_FOREGROUND_REMOVE)
        log("SERVICE stopped")
        super.onDestroy()
    }

    companion object {
        const val RECONNECT_SOURCE = "org.aerovision.hub.RECONNECT_SOURCE"
        const val EXTRA_SOURCE = "source"
        const val PUBLISH_INTERVAL_MS = 250L
        private const val WAKE_LEASE_MS = 600_000L
        private const val WAKE_RENEW_MS = 540_000L
        fun requiredBluetoothPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}
