@file:Suppress("DEPRECATION") // Supplicant state remains an association/attempt signal on API 30+.

package org.aerovision.hub

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Application owner, independent of Activity/rendering and sensor/HTTP executors.
 * No driver is attached until the Pi kernel, pin ownership and access have been verified.
 */
class AndroidPhysicalControls(private val hub: HubApplication) {
    private val main = Handler(Looper.getMainLooper())
    private val control = PhysicalSessionControl(hub.controller)
    private var executor: ScheduledExecutorService? = null
    private var loop: PhysicalControlLoop? = null
    private var generation = 0L
    @Volatile private var snapshot = PhysicalStatus()
    var availability = "Physical GPIO driver not configured"; private set
    private val refresh = object : Runnable {
        override fun run() {
            if (executor == null) return
            snapshot = PhysicalStatus.from(hub.controller.state, mapOf(
                Indicator.GLASSES to hub.equipment.glassesConnection(),
                Indicator.HR to hub.equipment.sensorConnection(SensorKind.HR),
                Indicator.ATLAS to hub.equipment.sensorConnection(SensorKind.ATLAS),
                Indicator.WIFI to wifiConnection(),
            ))
            main.postDelayed(this, 250)
        }
    }

    internal fun attach(io: PhysicalIo, config: PhysicalControlsConfig = PhysicalControlsConfig(
        buttonBcm = BuildConfig.PHYSICAL_BUTTON_BCM, pixelsBcm = BuildConfig.PHYSICAL_PIXELS_BCM,
        longPressMillis = BuildConfig.PHYSICAL_LONG_PRESS_MILLIS,
        order = BuildConfig.PHYSICAL_PIXEL_ORDER.split(',').map(Indicator::valueOf),
    )) {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(executor == null) { "Physical controls already attached" }
        val epoch = ++generation
        control.cancel()
        val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "AeroVisionPhysicalIO") }
        executor = worker
        availability = "Opening physical controls"
        val owner = PhysicalControlLoop(io, config, { snapshot }, { gesture, at ->
            main.post { if (generation == epoch) control.input(gesture, at) }
        }, {
            main.post { if (generation == epoch) { detach(); availability = "Physical controls unavailable; check GPIO driver/access" } }
        })
        loop = owner
        worker.execute {
            if (owner.open()) main.post {
                if (generation == epoch && executor != null && !worker.isShutdown) availability = "Physical controls attached"
            }
        }
        worker.scheduleWithFixedDelay({ owner.tick(SystemClock.elapsedRealtime()) }, 10, 10, TimeUnit.MILLISECONDS)
        // Sensors run even with no Pi Activity and no glasses. Monitoring never records before Start.
        hub.equipment.monitor()
        refresh.run()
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
