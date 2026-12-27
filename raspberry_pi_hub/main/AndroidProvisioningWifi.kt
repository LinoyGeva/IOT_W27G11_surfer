@file:Suppress("DEPRECATION") // Managed-device Wi-Fi configuration; no user-consent popup fallback.

package org.aerovision.hub

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.net.Inet4Address

/** Main-thread adapter used by the authorized provisioning service. */
class AndroidProvisioningWifi(context: Context) : ProvisioningWifi {
    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val wifi = this.context.getSystemService(WifiManager::class.java)
    private val connectivity = this.context.getSystemService(ConnectivityManager::class.java)
    private var receiver: BroadcastReceiver? = null
    private var pending: (() -> Unit)? = null
    private var addedNetwork: Int? = null
    private var previousNetwork: Int? = null

    override fun capabilities(): WifiSetupCapabilities {
        val reason = accessError()
        val canUse = reason == null || reason == WifiSetupError.WIFI_OFF && managed()
        return WifiSetupCapabilities(canUse, canUse && managed(),
            reason ?: if (!managed()) WifiSetupError.MANAGED_DEVICE_REQUIRED else null)
    }

    /** Current Android association, independent of the last setup command or phone lease. */
    override fun link(): SetupWifiLink {
        checkThread()
        return try {
            if (wifi?.isWifiEnabled != true) SetupWifiLink(WifiLinkState.OFF)
            else {
                val active = connectivity.activeNetwork
                val networks = (listOfNotNull(active) + connectivity.allNetworks).distinct().filter { network ->
                    val caps = connectivity.getNetworkCapabilities(network)
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                        !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().any {
                            it.address is Inet4Address && !it.address.isAnyLocalAddress && !it.address.isLoopbackAddress
                        }
                }
                val network = networks.firstOrNull()
                if (network == null) SetupWifiLink(if (accessError() != null) WifiLinkState.UNKNOWN else WifiLinkState.DISCONNECTED)
                else {
                    val caps = connectivity.getNetworkCapabilities(network)!!
                    val info = caps.transportInfo as? WifiInfo
                    // Android may redact SSID/networkId outside a visible Activity. That does not mean disconnected.
                    val name = sequenceOf(info?.ssid, if (networks.size == 1) runCatching { wifi.connectionInfo.ssid }.getOrNull() else null)
                        .mapNotNull { it?.removeSurrounding("\"")?.takeIf { name ->
                            name != "<unknown ssid>" && WifiProvisioning.validSsid(name) } }.firstOrNull()
                    SetupWifiLink(WifiLinkState.CONNECTED, name, network == active &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                }
            }
        } catch (_: Exception) { SetupWifiLink(WifiLinkState.UNKNOWN) }
    }

    private fun internetFor(id: Int): Boolean {
        val caps = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
        val routed = caps?.transportInfo as? WifiInfo
        return caps != null && routed?.networkId == id && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun accessError(): WifiSetupError? = when {
        listOf(Manifest.permission.ACCESS_WIFI_STATE, Manifest.permission.CHANGE_WIFI_STATE,
            Manifest.permission.ACCESS_FINE_LOCATION).any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } ->
            WifiSetupError.PERMISSION_REQUIRED
        Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED ->
            WifiSetupError.PERMISSION_REQUIRED
        context.getSystemService(LocationManager::class.java)?.isLocationEnabled != true -> WifiSetupError.LOCATION_REQUIRED
        wifi?.isWifiEnabled != true -> WifiSetupError.WIFI_OFF
        else -> null
    }

    private fun managed(): Boolean {
        val policy = context.getSystemService(DevicePolicyManager::class.java)
        return policy?.isDeviceOwnerApp(context.packageName) == true || policy?.isProfileOwnerApp(context.packageName) == true ||
            context.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }

    override fun scan(done: (Result<List<SetupNetwork>>) -> Unit) {
        checkThread()
        if (pending != null) { done(failure(WifiSetupError.BUSY)); return }
        if (enableIfNeeded({ scan(done) }, { done(failure(it)) })) return
        accessError()?.let { done(failure(it)); return }
        fun finish(result: Result<List<SetupNetwork>>) { cleanup(restore = false); done(result) }
        val callback = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (receiver !== this || intent.action != WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) return
                if (!intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)) {
                    finish(failure(WifiSetupError.SCAN_FAILED)); return
                }
                try {
                    val saved = if (managed()) wifi!!.configuredNetworks.orEmpty() else emptyList()
                    val rows = wifi!!.scanResults.map { result -> SetupNetwork(result.SSID, security(result.capabilities), result.level,
                        saved.any { matchesSsid(it.SSID, result.SSID) && personal(it) }) }
                    finish(Result.success(rows))
                } catch (_: SecurityException) { finish(failure(WifiSetupError.PERMISSION_REQUIRED)) }
                catch (_: Exception) { finish(failure(WifiSetupError.SCAN_FAILED)) }
            }
        }
        receiver = callback
        pending = { finish(failure(WifiSetupError.SCAN_FAILED)) }
        try {
            val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(callback, filter, null, handler, Context.RECEIVER_EXPORTED)
            else context.registerReceiver(callback, filter, null, handler)
            if (!wifi!!.startScan()) { finish(failure(WifiSetupError.SCAN_THROTTLED)); return }
            handler.postDelayed(pending!!, SCAN_TIMEOUT_MS)
        } catch (_: SecurityException) { finish(failure(WifiSetupError.PERMISSION_REQUIRED)) }
        catch (_: Exception) { finish(failure(WifiSetupError.SCAN_FAILED)) }
    }

    override fun connect(credentials: WifiSetupCredentials, done: (Result<SetupConnection>) -> Unit) {
        checkThread()
        if (pending != null) { done(failure(WifiSetupError.BUSY)); return }
        if (enableIfNeeded({ connect(credentials, done) }, { done(failure(it)) })) return
        accessError()?.let { done(failure(it)); return }
        if (!managed()) { done(failure(WifiSetupError.MANAGED_DEVICE_REQUIRED)); return }
        fun finish(result: Result<SetupConnection>) { cleanup(restore = result.isFailure); done(result) }
        try {
            if (credentials.security == "wpa3" && !wifi!!.isWpa3SaeSupported) {
                done(failure(WifiSetupError.UNSUPPORTED_SECURITY)); return
            }
            val ssid = JSONObject.quote(credentials.ssid)
            // Android may update a matching saved profile in addNetwork. Do not overwrite working credentials.
            if (wifi!!.configuredNetworks.orEmpty().any { matchesSsid(it.SSID, credentials.ssid) }) {
                done(failure(WifiSetupError.SAVED_NETWORK_EXISTS)); return
            }
            previousNetwork = wifi.connectionInfo?.networkId?.takeIf { it >= 0 }
            val configuration = WifiConfiguration().apply {
                SSID = ssid
                setSecurityParams(if (credentials.security == "wpa3") WifiConfiguration.SECURITY_TYPE_SAE else WifiConfiguration.SECURITY_TYPE_PSK)
                preSharedKey = JSONObject.quote(credentials.password())
            }
            val id = wifi.addNetwork(configuration)
            if (id < 0) { finish(failure(WifiSetupError.CONNECT_FAILED)); return }
            addedNetwork = id
            connectNetwork(id, credentials.ssid, done)
        } catch (_: SecurityException) { finish(failure(WifiSetupError.PERMISSION_REQUIRED)) }
        catch (_: Exception) { finish(failure(WifiSetupError.CONNECT_FAILED)) }
    }

    override fun connectSaved(ssid: String, done: (Result<SetupConnection>) -> Unit) {
        checkThread()
        if (pending != null) { done(failure(WifiSetupError.BUSY)); return }
        if (enableIfNeeded({ connectSaved(ssid, done) }, { done(failure(it)) })) return
        accessError()?.let { done(failure(it)); return }
        if (!managed()) { done(failure(WifiSetupError.MANAGED_DEVICE_REQUIRED)); return }
        try {
            val profiles = wifi!!.configuredNetworks.orEmpty().filter { matchesSsid(it.SSID, ssid) && personal(it) }
            if (profiles.size != 1) {
                done(failure(if (profiles.isEmpty()) WifiSetupError.SAVED_NETWORK_NOT_FOUND else WifiSetupError.AMBIGUOUS_NETWORK)); return
            }
            previousNetwork = wifi.connectionInfo?.networkId?.takeIf { it >= 0 }
            connectNetwork(profiles.single().networkId, ssid, done)
        } catch (_: SecurityException) { cleanup(true); done(failure(WifiSetupError.PERMISSION_REQUIRED)) }
        catch (_: Exception) { cleanup(true); done(failure(WifiSetupError.CONNECT_FAILED)) }
    }

    private fun personal(profile: WifiConfiguration) = profile.allowedKeyManagement[WifiConfiguration.KeyMgmt.WPA_PSK] ||
        profile.allowedKeyManagement[WifiConfiguration.KeyMgmt.SAE]

    private fun connectNetwork(id: Int, ssid: String, done: (Result<SetupConnection>) -> Unit) {
        fun finish(result: Result<SetupConnection>) { cleanup(restore = result.isFailure); done(result) }
        try {
            if (!wifi!!.enableNetwork(id, true)) { finish(failure(WifiSetupError.CONNECT_FAILED)); return }
            val deadline = SystemClock.elapsedRealtime() + CONNECT_TIMEOUT_MS
            val poll = object : Runnable {
                override fun run() {
                    if (pending == null) return
                    try {
                        val info = wifi.connectionInfo
                        if (info.networkId == id && matchesSsid(info.ssid, ssid) && info.supplicantState == SupplicantState.COMPLETED &&
                            info.ipAddress != 0) {
                            // Successful OS profile remains saved; cancellation/failure removes only our new profile.
                            addedNetwork = null
                            finish(Result.success(SetupConnection(ssid, internetFor(id))))
                        } else if (SystemClock.elapsedRealtime() >= deadline) finish(failure(WifiSetupError.CONNECT_TIMEOUT))
                        else handler.postDelayed(this, POLL_MS)
                    } catch (_: SecurityException) { finish(failure(WifiSetupError.PERMISSION_REQUIRED)) }
                    catch (_: Exception) { finish(failure(WifiSetupError.CONNECT_FAILED)) }
                }
            }
            pending = { finish(failure(WifiSetupError.CONNECT_TIMEOUT)) }
            handler.post(poll)
        } catch (_: SecurityException) { finish(failure(WifiSetupError.PERMISSION_REQUIRED)) }
        catch (_: Exception) { finish(failure(WifiSetupError.CONNECT_FAILED)) }
    }

    /** Only an explicitly requested scan/connect enables Wi-Fi; BLE discovery never does. */
    private fun enableIfNeeded(next: () -> Unit, failed: (WifiSetupError) -> Unit): Boolean {
        if (accessError() != WifiSetupError.WIFI_OFF || !managed()) return false
        fun fail(code: WifiSetupError) { cleanup(false); failed(code) }
        try {
            if (!wifi!!.setWifiEnabled(true)) { failed(WifiSetupError.CONNECT_FAILED); return true }
            val deadline = SystemClock.elapsedRealtime() + 10_000
            pending = { fail(WifiSetupError.WIFI_OFF) }
            val poll = object : Runnable {
                override fun run() {
                    if (pending == null) return
                    if (wifi.isWifiEnabled) { cleanup(false); next() }
                    else if (SystemClock.elapsedRealtime() >= deadline) fail(WifiSetupError.WIFI_OFF)
                    else handler.postDelayed(this, 250)
                }
            }
            handler.post(poll)
        } catch (_: SecurityException) { fail(WifiSetupError.PERMISSION_REQUIRED) }
        catch (_: Exception) { fail(WifiSetupError.CONNECT_FAILED) }
        return true
    }

    override fun cancel() { checkThread(); cleanup(restore = true) }

    private fun cleanup(restore: Boolean) {
        handler.removeCallbacksAndMessages(null)
        pending = null
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
        addedNetwork?.let { runCatching { wifi?.removeNetwork(it) } }
        addedNetwork = null
        if (restore) previousNetwork?.let { runCatching { wifi?.enableNetwork(it, true) } }
        previousNetwork = null
    }

    private fun checkThread() = check(Looper.myLooper() == Looper.getMainLooper()) { "Provisioning requires main thread" }
    private fun <T> failure(code: WifiSetupError): Result<T> = Result.failure(WifiSetupException(code))

    companion object {
        const val SCAN_TIMEOUT_MS = 15_000L
        const val CONNECT_TIMEOUT_MS = 30_000L
        const val POLL_MS = 500L
        internal fun security(capabilities: String): String = when {
            "EAP" in capabilities || "WEP" in capabilities -> "unsupported"
            "PSK" in capabilities -> "wpa2"
            "SAE" in capabilities -> "wpa3"
            else -> "unsupported"
        }
        internal fun matchesSsid(observed: String?, requested: String) = observed != null &&
            (observed == JSONObject.quote(requested) || observed.removeSurrounding("\"") == requested)
    }
}
