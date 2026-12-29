package org.aerovision.hub

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.provider.Settings

/** Application-owned recording, equipment links and cloud synchronization. */
class HubApplication : Application() {
    val deviceKeys by lazy { AndroidDeviceAccounts(this) }
    val deviceAccounts by lazy { DeviceAccounts(deviceKeys, deviceKeys::signUpload) }
    val physicalControls by lazy { AndroidPhysicalControls(this) }
    val statusPixels by lazy { AndroidStatusPixels(this) }
    val equipment: HubEquipment by lazy { HubEquipment(this) }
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
                apiKey = if (endpoint.projectId == null) "demo-key" else BuildConfig.CONTROLLER_API_KEY,
                devices = if (BuildConfig.HUB_SIGNING_PUBLIC_KEY.isNotEmpty()) deviceAccounts else null)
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
        val main = Handler(Looper.getMainLooper())
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            override fun onAvailable(network: Network) {
                current = network
                controller.updateWifi(WifiStatus.DISCONNECTED) // Wait for this network's capabilities.
                synchronization?.wake()
            }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (network != current) return
                controller.updateWifi(WifiStatus.fromNetwork(
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)))
            }
            override fun onLost(network: Network) {
                if (network != current) return
                current = null
                controller.updateWifi(WifiStatus.DISCONNECTED)
            }
        }, main)
        if (synchronization != null) {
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
            liveTime = clock::recordingTime,
            grant = { if (BuildConfig.HUB_SIGNING_PUBLIC_KEY.isNotEmpty()) deviceAccounts.active()?.takeIf {
                it.ownerId == controllerAuth?.current?.ownerId }?.id else null })
    }
    fun inspectGrant(id: String?, done: (Result<Pair<Long, Set<String>>>) -> Unit) = recording.inspectGrant(id, done)
    fun inspectPendingUploads(done: (Result<Long>) -> Unit) = recording.inspectPendingUploads(done)
    val controller: SessionController by lazy {
        SessionController(BuildConfig.SIMULATOR_ENABLED, SpeedUnit.fromConfiguration(BuildConfig.SPEED_UNIT), recording)
            .also { it.onDisplayChange = { state -> equipment.frame(state) } }
    }
}
