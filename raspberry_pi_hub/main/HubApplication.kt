package org.aerovision.hub

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.Network
import android.provider.Settings

/** One recording worker shared by the sensor service and recreated Activities. */
class HubApplication : Application() {
    private val endpoints: ControllerEndpoints? by lazy {
        when {
            BuildConfig.CONTROLLER_PROJECT_ID.isNotEmpty() -> ControllerEndpoints.cloud(BuildConfig.CONTROLLER_PROJECT_ID)
            BuildConfig.DEBUG && BuildConfig.CONTROLLER_HOST.isNotEmpty() -> ControllerEndpoints.local(BuildConfig.CONTROLLER_HOST)
            else -> null
        }
    }
    val controllerAuth: ControllerAuth? by lazy {
        endpoints?.let { endpoint ->
            ControllerAuth(endpoint, UrlControllerTransport(), AndroidControllerCredentials(this, endpoint.api),
                apiKey = if (endpoint.projectId == null) "demo-key" else BuildConfig.CONTROLLER_API_KEY)
        }
    }
    val synchronization: ControllerSyncRunner? by lazy {
        controllerAuth?.let { auth ->
            val main = Handler(Looper.getMainLooper())
            ControllerSyncRunner(auth, recording::storeForSync, endpoints!!,
                dispatch = { main.post(it) }, clock = clock)
        }
    }
    val clock: ControllerClock by lazy {
        val boot = runCatching { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1)
        ControllerClock(endpoints, boot, AndroidClockStorage(this), SystemClock::elapsedRealtimeNanos)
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
            onPending = { ControllerSyncJob.schedule(this) },
            liveTime = clock::recordingTime)
    }
    val controller: SessionController by lazy {
        SessionController(BuildConfig.SIMULATOR_ENABLED, SpeedUnit.fromConfiguration(BuildConfig.SPEED_UNIT), recording)
    }
}
