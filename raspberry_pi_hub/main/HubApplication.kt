package org.aerovision.hub

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.Network

/** One recording worker shared by the sensor service and recreated Activities. */
class HubApplication : Application() {
    val controllerAuth: ControllerAuth? by lazy {
        if (!BuildConfig.DEBUG || BuildConfig.CONTROLLER_HOST.isEmpty()) null
        else ControllerEndpoints.local(BuildConfig.CONTROLLER_HOST).let { endpoints ->
            ControllerAuth(endpoints, UrlControllerTransport(), AndroidControllerCredentials(this, endpoints.api))
        }
    }
    val synchronization: ControllerSyncRunner? by lazy {
        controllerAuth?.let { auth ->
            val main = Handler(Looper.getMainLooper())
            ControllerSyncRunner(auth, recording::storeForSync, ControllerEndpoints.local(BuildConfig.CONTROLLER_HOST)) { main.post(it) }
        }
    }
    override fun onCreate() {
        super.onCreate()
        if (synchronization != null) {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { synchronization?.wake() }
            })
            ControllerSyncJob.schedule(this)
        }
    }
    private val recording: RecordingWorker by lazy {
        val main = Handler(Looper.getMainLooper())
        RecordingWorker({ RecordingStore(AndroidRecordingDatabase(this)) },
            owner = { controllerAuth?.current?.ownerId ?: BuildConfig.RECORDING_OWNER_ID },
            dispatch = { main.post(it) },
            onFailure = { controller.recordingFailed(it) },
            monotonicClock = SystemClock::elapsedRealtimeNanos,
            freeBytes = { filesDir.usableSpace },
            onPending = { ControllerSyncJob.schedule(this) })
    }
    val controller: SessionController by lazy {
        SessionController(BuildConfig.SIMULATOR_ENABLED, SpeedUnit.fromConfiguration(BuildConfig.SPEED_UNIT), recording)
    }
}
