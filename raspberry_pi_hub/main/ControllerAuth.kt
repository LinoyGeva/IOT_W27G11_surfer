package org.aerovision.hub

import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

data class ControllerAccount(val uid: String, val ownerId: String, val email: String,
                             val idToken: String, val refreshToken: String, val expiresAt: Long) {
    override fun toString() = "ControllerAccount(ownerId=$ownerId)"
}
interface ControllerCredentials {
    fun load(): ControllerAccount?
    fun save(account: ControllerAccount)
    fun clear()
}
class ControllerAuthError(message: String = "Sign in again with the original verified surfer account.") : Exception(message)
class ControllerUnavailable(val retryAfterMillis: Long) : java.io.IOException("Authentication temporarily unavailable")

/** Firebase REST sign-in for the selected endpoint. Network calls run on the sync worker. */
class ControllerAuth(private val endpoints: ControllerEndpoints, private val http: ControllerTransport,
                     private val credentials: ControllerCredentials,
                     private val clock: () -> Long = System::currentTimeMillis,
                     apiKey: String = "demo-key", private val devices: DeviceAccounts? = null) {
    private val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
    init { require(apiKey.isNotBlank() && (endpoints.projectId == null || apiKey != "demo-key")) }
    @Volatile private var manual: ControllerAccount? = runCatching { credentials.load() }.getOrNull()
    val current: ControllerAccount? get() = devices?.active()?.let {
        ControllerAccount(it.uid, it.ownerId, it.email, "", "", Long.MAX_VALUE)
    } ?: manual
    fun uploadOwners(): List<String> = (listOfNotNull(current?.ownerId) + devices?.owners().orEmpty()).distinct()
    fun canUploadLegacy(ownerId: String) = manual?.ownerId == ownerId
    fun signIn(email: String, password: String): ControllerAccount {
        val result = http.send("POST", endpoints.signInUrl(encodedKey),
            JSONObject().put("email", email).put("password", password).put("returnSecureToken", true).toString(), null, false)
        if (result.status != 200) {
            if (result.status == 429 || result.status >= 500) throw ControllerUnavailable(result.retryAfterMillis)
            throw ControllerAuthError("Email or password does not match, or the account is unavailable.")
        }
        val data = JSONObject(result.body)
        val verified = verify(data.getString("idToken"))
        val account = ControllerAccount(data.getString("localId"), verified.first, verified.second,
            data.getString("idToken"), data.getString("refreshToken"), expiry(data.getString("expiresIn")))
        devices?.clearActive(); credentials.save(account); manual = account
        return account
    }
    fun token(ownerId: String, force: Boolean = false, request: UploadRequest? = null, binding: RecordingBinding? = null): String {
        if (binding != null) return checkNotNull(devices) { "Device authorization unavailable" }.token(binding,
            checkNotNull(request), ownerId, endpoints, http)
        val saved = manual ?: throw ControllerAuthError()
        if (saved.ownerId != ownerId) throw ControllerAuthError()
        if (!force && saved.expiresAt - clock() > 60_000) return saved.idToken
        val result = http.send("POST", endpoints.refreshUrl(encodedKey),
            "grant_type=refresh_token&refresh_token=${URLEncoder.encode(saved.refreshToken, "UTF-8")}", null, true)
        if (result.status != 200) {
            if (result.status == 429 || result.status >= 500) throw ControllerUnavailable(result.retryAfterMillis)
            throw ControllerAuthError()
        }
        val data = JSONObject(result.body)
        if (data.getString("user_id") != saved.uid) throw ControllerAuthError()
        val verified = verify(data.getString("id_token"))
        if (verified.first != ownerId) throw ControllerAuthError()
        val refreshed = saved.copy(idToken = data.getString("id_token"), refreshToken = data.getString("refresh_token"),
            expiresAt = expiry(data.getString("expires_in")))
        credentials.save(refreshed); manual = refreshed
        return refreshed.idToken
    }
    fun signOut() { credentials.clear(); manual = null; devices?.clearActive() }
    fun deviceConnected(ownerId: String) {
        if (manual?.ownerId != ownerId) { credentials.clear(); manual = null }
    }
    private fun verify(token: String): Pair<String, String> {
        val result = http.send("GET", endpoints.api + "/me", null, token, false)
        if (result.status != 200) {
            if (result.status == 429 || result.status >= 500) throw ControllerUnavailable(result.retryAfterMillis)
            throw ControllerAuthError("Use a verified surfer account registered in this project.")
        }
        val data = JSONObject(result.body)
        if (data.get("email_verified") != true)
            throw ControllerAuthError("Verify your email in the dashboard before connecting.")
        if (data.getJSONObject("user").getString("user_type") != "surfer")
            throw ControllerAuthError("This account is not a surfer. Sign in with a surfer account.")
        val id = data.getJSONObject("user").getString("user_id")
        require(UUID.fromString(id).toString() == id)
        return id to data.getString("email")
    }
    private fun expiry(seconds: String): Long = clock() + seconds.toLong().coerceIn(1, 86400) * 1000
}
