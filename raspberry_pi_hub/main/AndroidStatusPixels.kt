package org.aerovision.hub

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Main-thread state snapshots, independent hardware worker; never performs session actions. */
class AndroidStatusPixels(private val hub: HubApplication) {
    private val main = Handler(Looper.getMainLooper())
    private var worker: ScheduledExecutorService? = null
    private var loop: StatusPixelLoop? = null
    private var generation = 0
    private var pendingUploads: Long? = null
    private var checkingUploads = false
    private var nextUploadCheck = 0L
    private var uploadReadFailed = false
    @Volatile private var snapshot = PhysicalStatus()
    var onAvailability: ((String) -> Unit)? = null
    var availability = "Status LEDs disabled"
        private set(value) { field = value; onAvailability?.invoke(value) }
    val attached get() = worker != null

    private val refresh = object : Runnable {
        override fun run() {
            if (!attached) return
            snapshot = hub.physicalControls.readStatus(pendingUploads)
            if (!checkingUploads && SystemClock.elapsedRealtime() >= nextUploadCheck) {
                checkingUploads = true
                val epoch = generation
                hub.inspectPendingUploads { result ->
                    if (generation == epoch && attached) {
                        checkingUploads = false
                        nextUploadCheck = SystemClock.elapsedRealtime() + 1_000
                        pendingUploads = result.getOrNull()
                        if (result.isFailure && !uploadReadFailed)
                            Log.w("AeroVisionPixels", "Cannot read upload queue; connected Wi-Fi stays orange", result.exceptionOrNull())
                        uploadReadFailed = result.isFailure
                        snapshot = hub.physicalControls.readStatus(pendingUploads)
                    }
                }
            }
            main.postDelayed(this, 250)
        }
    }

    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (attached) return
        val config = PhysicalControlsConfig(
            buttonBcm = BuildConfig.PHYSICAL_BUTTON_BCM,
            pixelsBcm = BuildConfig.PHYSICAL_PIXELS_BCM,
            order = BuildConfig.PHYSICAL_PIXEL_ORDER.split(',').map(Indicator::valueOf),
            blinkHalfPeriodMillis = BuildConfig.PHYSICAL_BLINK_MILLIS,
            pixelBrightness = BuildConfig.PHYSICAL_PIXEL_BRIGHTNESS,
            pixelCycles = BuildConfig.PHYSICAL_PIXEL_CYCLES,
            pixelColorOrder = BuildConfig.PHYSICAL_PIXEL_COLOR_ORDER,
        )
        val epoch = ++generation
        pendingUploads = null
        checkingUploads = false
        nextUploadCheck = 0L
        uploadReadFailed = false
        val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "AeroVisionStatusPixels") }
        val owner = StatusPixelLoop(SmiStatusPixels(), config, { snapshot }) { error ->
            Log.e("AeroVisionPixels", "Status LEDs unavailable; check SMI provisioning, clock and app UID. Recording/button remain independent.", error)
            main.post {
                if (generation == epoch) {
                    stop()
                    availability = "Status LEDs unavailable; check GPIO${config.pixelsBcm}/SMI setup"
                }
            }
        }
        worker = executor
        loop = owner
        availability = "Opening status LEDs"
        refresh.run()
        executor.execute {
            if (owner.open()) main.post {
                if (generation == epoch && attached) availability = "Status LEDs ready"
            }
        }
        executor.scheduleWithFixedDelay({ owner.tick(SystemClock.elapsedRealtime()) }, 0, 50, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        check(Looper.myLooper() == Looper.getMainLooper())
        generation++
        main.removeCallbacks(refresh)
        val executor = worker
        val owner = loop
        worker = null
        loop = null
        if (executor != null) {
            executor.execute { owner?.close() }
            executor.shutdown()
        }
        availability = "Status LEDs stopped"
    }
}
