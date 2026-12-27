package org.aerovision.hub

import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID

interface DeviceAccountStorage {
    fun load(): String?
    fun save(value: String)
}
data class RecordingBinding(val grantId: String, val sequence: Long)
data class DeviceGrant(val id: String, val ownerId: String, val uid: String, val email: String,
                       val token: String, val nonce: String, val proof: JSONObject, val committed: Boolean) {
    override fun toString() = "DeviceGrant([redacted])"
}

/** Device-scoped upload capabilities, never the phone's Firebase credentials. */
class DeviceAccounts(private val storage: DeviceAccountStorage, private val signUpload: ((ByteArray) -> String)? = null) {
    private val loaded = runCatching { storage.load()?.let(::JSONObject)?.also { it.getJSONObject("grants") } }
    val unavailable = loaded.isFailure
    private var saved = loaded.getOrNull() ?: JSONObject().put("grants", JSONObject())
    @Synchronized fun activeId(): String? = saved.optString("active").takeIf { it.isNotEmpty() }
    @Synchronized fun anchorId(): String? = saved.optString("anchor").takeIf { it.isNotEmpty() }
    @Synchronized fun active(): DeviceGrant? = activeId()?.let(::grant)
    @Synchronized fun owners(): List<String> = saved.getJSONObject("grants").keys().asSequence()
        .mapNotNull(::grant).map { it.ownerId }.distinct().toList()
    @Synchronized fun grant(id: String): DeviceGrant? {
        val value = saved.getJSONObject("grants").optJSONObject(id) ?: return null
        return DeviceGrant(id, value.getString("user_id"), value.getString("uid"), value.getString("email"),
            value.getString("upload_token"), value.getString("nonce"), value.getJSONObject("proof"), value.optBoolean("committed"))
    }
    @Synchronized fun accept(claims: JSONObject, proof: JSONObject, retained: Set<String>) {
        check(!unavailable) { "Saved device authorization is unreadable; existing data is retained" }
        val next = JSONObject(saved.toString())
        val grants = next.getJSONObject("grants")
        val id = claims.getString("grant_id")
        if (!claims.getBoolean("reuse")) {
            grants.put(id, JSONObject().put("user_id", claims.getString("user_id")).put("uid", claims.getString("uid"))
                .put("email", claims.getString("email")).put("upload_token", claims.getString("upload_token"))
                .put("nonce", claims.getString("nonce")).put("proof", proof).put("committed", false))
        } else check(grant(id)?.ownerId == claims.getString("user_id")) { "Previous device authorization is unavailable" }
        grants.keys().asSequence().toList().filter { it != id && it !in retained }.forEach(grants::remove)
        check(grants.length() <= 1_001) { "Local device authorization capacity reached; upload pending data first" }
        next.put("active", id).put("anchor", id).put("accepted_nonce", claims.getString("nonce"))
        storage.save(next.toString()); saved = next
    }
    @Synchronized fun accepted(nonce: String, grantId: String) = saved.optString("accepted_nonce") == nonce && activeId() == grantId
    @Synchronized fun clearActive() {
        check(!unavailable) { "Saved device authorization is unreadable; existing data is retained" }
        val next = JSONObject(saved.toString()).apply { remove("active"); remove("accepted_nonce") }
        storage.save(next.toString()); saved = next
    }
    @Synchronized fun committed(id: String) {
        val next = JSONObject(saved.toString())
        next.getJSONObject("grants").getJSONObject(id).put("committed", true)
        storage.save(next.toString()); saved = next
    }
    fun token(binding: RecordingBinding, request: UploadRequest, ownerId: String, endpoints: ControllerEndpoints,
              http: ControllerTransport): String {
        val grant = grant(binding.grantId) ?: throw ControllerAuthError("Device authorization is missing; pending data is retained.")
        if (grant.ownerId != ownerId) throw ControllerAuthError()
        if (!grant.committed) {
            val reply = http.send("POST", endpoints.api + "/controller/handoffs/commit", grant.proof.toString(), null, false)
            if (reply.status == 429 || reply.status >= 500) throw ControllerUnavailable(reply.retryAfterMillis)
            if (reply.status != 200 || JSONObject(reply.body).optString("grant_id") != grant.id || !JSONObject(reply.body).optBoolean("accepted"))
                throw ControllerAuthError("Device authorization was revoked or superseded; pending data is retained.")
            committed(grant.id)
        }
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(request.payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val message = listOf("aerovision-upload-v1", grant.id, binding.sequence.toString(), request.sessionId,
            request.method, request.path, hash).joinToString("\n").toByteArray(Charsets.UTF_8)
        val signature = signUpload?.invoke(message) ?: throw ControllerAuthError("Device signing key is unavailable; data retained.")
        return "avhub.${grant.id}.${binding.sequence}.${request.sessionId}.${grant.token}.$signature"
    }
}

/** Standard ECDSA/SHA-256 verification against this project's provisioned public key. */
object DeviceGrantVerification {
    private val fields = setOf("version", "project_id", "device_id", "nonce", "grant_id", "user_id", "uid", "email",
        "issued_at", "reuse", "previous_grant_id", "previous_sequence", "upload_token")
    fun verify(envelope: JSONObject, publicKey: String, project: String, deviceId: String): JSONObject {
        require(envelope.keys().asSequence().toSet() == setOf("payload", "signature"))
        val bytes = decode(envelope.getString("payload"), 4096)
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
        val verifier = Signature.getInstance("SHA256withECDSA").apply { initVerify(key); update(bytes) }
        require(verifier.verify(decode(envelope.getString("signature"), 256)))
        val claims = JSONObject(String(bytes, Charsets.UTF_8))
        require(claims.keys().asSequence().toSet() == fields && claims.get("version") == 1 &&
            claims.get("project_id") == project && claims.get("device_id") == deviceId)
        listOf("device_id", "nonce", "grant_id", "user_id").forEach { require(UUID.fromString(claims.getString(it)).toString() == claims.getString(it)) }
        require(claims.get("reuse") is Boolean && claims.get("previous_sequence") is Number &&
            claims.getLong("previous_sequence") in 0..1_000_000_000 && claims.get("uid") is String &&
            claims.getString("uid").length in 1..128 && claims.get("email") is String && claims.getString("email").length <= 254 &&
            claims.getString("upload_token").matches(Regex("[A-Za-z0-9_-]{43}")))
        if (!claims.isNull("previous_grant_id")) require(UUID.fromString(claims.getString("previous_grant_id")).toString() == claims.getString("previous_grant_id"))
        java.time.Instant.parse(claims.getString("issued_at"))
        return claims
    }
    fun matchesChallenge(claims: JSONObject, nonce: String?, target: String?, previous: String?, sequence: Long): Boolean =
        nonce != null && claims.getString("nonce") == nonce && claims.getString("user_id") == target &&
        (if (claims.isNull("previous_grant_id")) null else claims.getString("previous_grant_id")) == previous &&
        claims.getLong("previous_sequence") == sequence
    private fun decode(text: String, max: Int): ByteArray {
        require(text.length in 1..max && text.matches(Regex("[A-Za-z0-9_-]+")))
        return Base64.getUrlDecoder().decode(text).also { require(Base64.getUrlEncoder().withoutPadding().encodeToString(it) == text) }
    }
}
