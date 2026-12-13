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
    private var generation = -1L
    private var hrAddress: String? = null
    private var atlasAddress: String? = null
    private var hrStatus = "Select HR band"
    private var atlasStatus = "Select Atlas"
    private var started = false

    override fun onCreate() {
        super.onCreate()
        selection = SensorSelection(this)
        hr = GarminHrm(this, {
            if (hrStatus != it) log("source=hr address=$hrAddress status=$it")
            hrStatus = it
        }, telemetry::clearHeartRate) { sample, received ->
            if (accepting()) {
                telemetry.heartRate(sample, received)
                controller.capture("heart_rate", RecordedSamples.heartRate(sample), received * 1_000_000, generation)
                log("source=hr address=$hrAddress mono_ms=$received bpm=${sample.bpm} contact=${sample.contactDetected}")
            }
        }
        atlas = VakarosAtlas(this, {
            if (atlasStatus != it) log("source=atlas address=$atlasAddress status=$it")
            atlasStatus = it
        }, telemetry::clearAtlas) { sample, received ->
            if (accepting()) {
                telemetry.atlas(sample, received)
                controller.capture("atlas", RecordedSamples.atlas(sample), received * 1_000_000, generation)
                log("source=atlas address=$atlasAddress mono_ms=$received sog_mps=${sample.sogMetersPerSecond} cog_deg=${sample.cogDegrees} hdg_deg=${sample.headingCandidateDegrees} heading_reference=unverified heel_raw=${sample.heelRaw} trim_raw=${sample.trimRaw}")
            }
        }
    }

    private fun accepting(): Boolean = controller.state.let {
        it.active && !it.recordingBusy && !it.simulatorEnabled && generation == it.inputGeneration
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            check(requiredBluetoothPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
                "Bluetooth permission required"
            }
            startReceiverForeground()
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
            controller.acceptLive(UiMetrics(), "Sensors unavailable: ${error.message}", controller.state.inputGeneration)
            stopSelf()
        }
        return START_NOT_STICKY // Process death/reboot never silently resumes a session.
    }

    private val tick = object : Runnable {
        override fun run() {
            val state = controller.state
            if (!state.active || state.recordingBusy || state.simulatorEnabled) {
                stopSelf()
                return
            }
            if (generation != state.inputGeneration) {
                hr.stop()
                atlas.stop()
                hrAddress = null
                atlasAddress = null
                generation = state.inputGeneration
                log("SESSION started")
            }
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
            val now = SystemClock.elapsedRealtime()
            if (now >= renewWakeAt) {
                wakeLock?.acquire(WAKE_LEASE_MS)
                renewWakeAt = now + WAKE_RENEW_MS
            }
            val heart = if (hrAddress == null) "Select HR band" else
                if (hrStatus == "Live") telemetry.heartRateQuality(now) else hrStatus
            val board = if (atlasAddress == null) "Select Atlas" else
                if (atlasStatus == "Live" && !telemetry.atlasFresh(now)) "Waiting / stale" else atlasStatus
            controller.acceptLive(telemetry.metrics(now), "HR: $heart\nAtlas: $board", generation,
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
            .setContentTitle("AeroVision · live session")
            .setContentText("Receiving HR band and Atlas. Open AeroVision to end the session.")
            .setContentIntent(open).setOngoing(true).build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
    }

    private fun log(message: String) {
        Log.i("AeroVisionLive", "utc=${Instant.now()} input_mode=live session=${controller.state.sessionNumber} generation=$generation $message")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        hr.stop()
        atlas.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        controller.acceptLive(UiMetrics(), "Sensors stopped; reopen AeroVision to reconnect", generation)
        stopForeground(STOP_FOREGROUND_REMOVE)
        log("SERVICE stopped")
        super.onDestroy()
    }

    companion object {
        const val PUBLISH_INTERVAL_MS = 250L
        private const val WAKE_LEASE_MS = 600_000L
        private const val WAKE_RENEW_MS = 540_000L
        fun requiredBluetoothPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}
