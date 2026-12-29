package org.aerovision.hub

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.util.UUID

/** Protected BLE account handover. UTC is not trusted for nonce freshness. */
class AndroidPhoneAccount(private val hub: HubApplication) : ProvisioningAccount {
    private val main = Handler(Looper.getMainLooper())
    private var challenge: JSONObject? = null
    private var target: String? = null
    private var nonce: String? = null
    private var previous: String? = null
    private var sequence = 0L
    private var retained = emptySet<String>()
    private var deadline = 0L
    private var generation = 0L
    private var applying = false
    private var ownsLock = false
    private val expire = Runnable { cancel() }
    override fun snapshot(): JSONObject {
        val state = hub.controller.state
        val anchor = hub.deviceAccounts.anchorId()?.let(hub.deviceAccounts::grant)
        return JSONObject().put("version", 1).put("device_id", hub.deviceKeys.deviceId)
            .put("current_user_id", hub.controllerAuth?.current?.ownerId ?: JSONObject.NULL)
            .put("device_authorized", hub.deviceAccounts.active() != null)
            .put("session_state", if (state.active) "RECORDING" else if (state.hasSession) "PAUSED" else "IDLE")
            .put("challenge", challenge ?: JSONObject.NULL).put("activation", anchor?.proof ?: JSONObject.NULL)
    }
    override fun prepare(target: String, done: (Result<Unit>) -> Unit) {
        if (BuildConfig.HUB_SIGNING_PUBLIC_KEY.isEmpty() || hub.deviceAccounts.unavailable) throw WifiSetupException(WifiSetupError.DEVICE_SETUP_UNAVAILABLE)
        val state = hub.controller.state
        if (applying || state.accountBusy || state.recordingBusy) throw WifiSetupException(WifiSetupError.BUSY)
        if (state.configurationBusy && hub.controllerAuth?.current?.ownerId != target) throw WifiSetupException(WifiSetupError.CONFIGURATION_PENDING)
        cancel()
        hub.controller.setAccountBusy(true)
        ownsLock = true
        this.target = target; nonce = UUID.randomUUID().toString()
        previous = hub.deviceAccounts.anchorId()
        val epoch = ++generation
        hub.inspectGrant(previous) { result ->
            if (epoch != generation) return@inspectGrant
            result.fold(onSuccess = { (last, ids) ->
                try {
                    sequence = last; retained = ids
                    val anchor = previous?.let(hub.deviceAccounts::grant)
                    challenge = hub.deviceKeys.challenge(JSONObject().put("version", 1).put("project_id", BuildConfig.CONTROLLER_PROJECT_ID)
                        .put("setup_sequence", hub.deviceKeys.nextSetupSequence())
                        .put("device_id", hub.deviceKeys.deviceId).put("nonce", nonce).put("target_user_id", target)
                        .put("current_user_id", anchor?.ownerId ?: hub.controllerAuth?.current?.ownerId ?: JSONObject.NULL)
                        .put("active_grant_id", previous ?: JSONObject.NULL).put("last_sequence", last)
                        .put("session_state", if (state.active) "RECORDING" else if (state.hasSession) "PAUSED" else "IDLE"))
                    deadline = SystemClock.elapsedRealtime() + 120_000
                    main.postDelayed(expire, 120_000); done(Result.success(Unit))
                } catch (failure: Exception) { cancel(); done(Result.failure(failure)) }
            }, onFailure = { cancel(); done(Result.failure(it)) })
        }
    }
    override fun connect(grant: JSONObject, confirmEnd: Boolean, done: (Result<Unit>) -> Unit) {
        val claims = try { DeviceGrantVerification.verify(grant, BuildConfig.HUB_SIGNING_PUBLIC_KEY,
            BuildConfig.CONTROLLER_PROJECT_ID, hub.deviceKeys.deviceId) }
            catch (_: Exception) { throw WifiSetupException(WifiSetupError.INVALID_GRANT) }
        if (hub.deviceAccounts.accepted(claims.getString("nonce"), claims.getString("grant_id"))) { done(Result.success(Unit)); return }
        if (applying) throw WifiSetupException(WifiSetupError.BUSY)
        if (SystemClock.elapsedRealtime() >= deadline) throw WifiSetupException(WifiSetupError.LOGIN_EXPIRED)
        if (!DeviceGrantVerification.matchesChallenge(claims, nonce, target, previous, sequence)) throw WifiSetupException(WifiSetupError.INVALID_GRANT)
        val different = hub.controllerAuth?.current?.ownerId != target
        if (different && hub.controller.state.hasSession && !confirmEnd) throw WifiSetupException(WifiSetupError.SESSION_CONFIRMATION_REQUIRED)
        applying = true; main.removeCallbacks(expire)
        fun accept() {
          try {
            val proof = if (claims.getBoolean("reuse")) checkNotNull(hub.deviceAccounts.grant(claims.getString("grant_id"))).proof
                else hub.deviceKeys.sign(JSONObject().put("version", 1).put("project_id", BuildConfig.CONTROLLER_PROJECT_ID)
                    .put("device_id", hub.deviceKeys.deviceId).put("grant_id", claims.getString("grant_id")).put("nonce", claims.getString("nonce")))
            val sync = hub.synchronization ?: run {
                applying = false; cancel(); done(Result.failure(WifiSetupException(WifiSetupError.DEVICE_SETUP_UNAVAILABLE))); return
            }
            sync.connectDevice(action = {
                hub.deviceAccounts.accept(claims, proof, retained)
                hub.controllerAuth?.deviceConnected(claims.getString("user_id"))
            }) { result -> applying = false; cancel(); done(result) }
          } catch (failure: Exception) { applying = false; cancel(); done(Result.failure(failure)) }
        }
        if (different && hub.controller.state.hasSession) hub.controller.stop { saved ->
            if (saved) accept() else { applying = false; cancel(); done(Result.failure(WifiSetupException(WifiSetupError.CONNECT_FAILED))) }
        } else accept()
    }
    override fun cancel() {
        if (applying) return // An already confirmed handover completes even if the phone disconnects.
        generation++; main.removeCallbacks(expire)
        challenge = null; target = null; nonce = null; previous = null
        retained = emptySet(); deadline = 0
        if (ownsLock) { ownsLock = false; hub.controller.setAccountBusy(false) }
    }
}
