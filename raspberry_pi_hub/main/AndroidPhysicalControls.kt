@file:Suppress("DEPRECATION") // Supplicant state remains an association/attempt signal on API 30+.

package org.aerovision.hub

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Application owner, independent of Activity/rendering and sensor/HTTP executors.
 * Button-only attachment requires per-pin emteria input provisioning.
 */
class AndroidPhysicalControls(private val hub: HubApplication) {
    private val main = Handler(Looper.getMainLooper())
    private val control = PhysicalSessionControl(hub.controller)
    private var executor: ScheduledExecutorService? = null
    private var loop: PhysicalControlLoop? = null
    private var generation = 0L
    @Volatile private var snapshot = PhysicalStatus()
    var onAvailability: ((String) -> Unit)? = null
    val attached get() = executor != null
    var availability = "Physical GPIO driver not configured"
        private set(value) { field = value; onAvailability?.invoke(value) }
    private val refresh = object : Runnable {
        override fun run() {
            if (executor == null) return
            snapshot = readStatus()
            main.postDelayed(this, 250)
        }
    }

    internal fun readStatus(pendingUploads: Long? = null): PhysicalStatus = PhysicalStatus.from(hub.controller.state, mapOf(
        Indicator.GLASSES to hub.equipment.glassesConnection(),
        Indicator.HR to hub.equipment.sensorConnection(SensorKind.HR),
        Indicator.ATLAS to hub.equipment.sensorConnection(SensorKind.ATLAS),
        Indicator.WIFI to wifiConnection(),
    ), pendingUploads)

    internal fun attach(io: PhysicalIo, config: PhysicalControlsConfig = PhysicalControlsConfig(
        buttonBcm = BuildConfig.PHYSICAL_BUTTON_BCM, pixelsBcm = BuildConfig.PHYSICAL_PIXELS_BCM,
        longPressMillis = BuildConfig.PHYSICAL_LONG_PRESS_MILLIS,
        debounceMillis = BuildConfig.PHYSICAL_DEBOUNCE_MILLIS,
        order = BuildConfig.PHYSICAL_PIXEL_ORDER.split(',').map(Indicator::valueOf),
    ), indicators: Boolean = true) {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(executor == null) { "Physical controls already attached" }
        val epoch = ++generation
        control.cancel()
        val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "AeroVisionPhysicalIO") }
        executor = worker
        availability = "Opening physical controls"
        val owner = PhysicalControlLoop(io, config, { snapshot }, { gesture, at ->
            main.post { if (generation == epoch) {
                control.input(gesture, at)
                if (gesture != ButtonGesture.DOWN) Log.i("AeroVisionButton",
                    "gesture=$gesture elapsed_ms=$at active=${hub.controller.state.active} saved=${hub.controller.state.sessionSaved}")
            } }
        }, { error ->
            Log.e("AeroVisionButton", "GPIO input failed. Check per-pin provisioning, input/pull-up and app UID permissions.", error)
            main.post { if (generation == epoch) { detach(); availability = "Button unavailable; check GPIO${config.buttonBcm} setup/access and reopen AeroVision" } }
        })
        loop = owner
        worker.execute {
            if (owner.open()) main.post {
                if (generation == epoch && executor != null && !worker.isShutdown)
                    availability = if (indicators) "Physical controls attached" else "Controller button ready"
            }
        }
        worker.scheduleWithFixedDelay({ owner.tick(SystemClock.elapsedRealtime()) }, 10, 10, TimeUnit.MILLISECONDS)
        // Sensors run even with no Pi Activity and no glasses. Monitoring never records before Start.
        runCatching { hub.equipment.monitor() }.onFailure {
            Log.w("AeroVisionButton", "Sensor monitoring could not start. Check Bluetooth permissions; button input remains independent.", it)
        }
        if (indicators) refresh.run()
    }

    internal fun detach() {
        check(Looper.myLooper() == Looper.getMainLooper())
        generation++; control.cancel(); main.removeCallbacks(refresh)
        val worker = executor; val owner = loop
        executor = null; loop = null
        if (worker != null) { worker.execute { owner?.close() }; worker.shutdown() }
        availability = "Physical controls detached"
    }

    private fun wifiConnection(): ConnectionState = runCatching {
        val connectivity = hub.getSystemService(ConnectivityManager::class.java)
        val wifi = hub.getSystemService(WifiManager::class.java)
        val associated = connectivity.allNetworks.any {
            connectivity.getNetworkCapabilities(it)?.let { caps ->
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }
        when {
            associated -> ConnectionState.CONNECTED // No internet validation requirement for the LED.
            wifi.wifiState == WifiManager.WIFI_STATE_ENABLING -> ConnectionState.ATTEMPTING
            !wifi.isWifiEnabled -> ConnectionState.DISCONNECTED
            wifi.connectionInfo.supplicantState in setOf(SupplicantState.SCANNING, SupplicantState.ASSOCIATING,
                SupplicantState.ASSOCIATED, SupplicantState.AUTHENTICATING, SupplicantState.FOUR_WAY_HANDSHAKE,
                SupplicantState.GROUP_HANDSHAKE) -> ConnectionState.ATTEMPTING
            else -> ConnectionState.DISCONNECTED
        }
    }.getOrDefault(ConnectionState.DISCONNECTED)
}
