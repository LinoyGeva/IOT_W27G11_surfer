package org.aerovision.hub

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.UUID
import org.json.JSONObject

/** App-private Keystore encryption; the signing private key is never exported. */
class AndroidDeviceAccounts(context: Context, private val namespace: String = BuildConfig.CONTROLLER_PROJECT_ID) : DeviceAccountStorage {
    private val preferences = context.getSharedPreferences("controller-device-$namespace", Context.MODE_PRIVATE)
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val aad get() = namespace.toByteArray(Charsets.UTF_8)
    private fun encryptionKey(): SecretKey = (store.getKey(ENCRYPTION, null) as? SecretKey) ?: KeyGenerator
        .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ENCRYPTION, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    override fun load(): String? = preferences.getString("accounts", null)?.let { encoded ->
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            updateAAD(aad); String(doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        }
    }
    override fun save(value: String) {
        val bytes = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, encryptionKey()); updateAAD(aad); iv + doFinal(value.toByteArray(Charsets.UTF_8))
        }
        check(preferences.edit().putString("accounts", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }
    val deviceId: String by lazy {
        preferences.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            check(preferences.edit().putString("device_id", it).commit())
        }
    }
    fun nextSetupSequence(): Long {
        val next = preferences.getLong("setup_sequence", 0) + 1
        check(next in 1..1_000_000_000 && preferences.edit().putLong("setup_sequence", next).commit()) { "Device setup sequence is unavailable" }
        return next
    }
    private fun signingKey(): PrivateKey {
        (store.getKey(SIGNING, null) as? PrivateKey)?.let { return it }
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(SIGNING, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKeyPair().private
        }
    }
    fun sign(value: JSONObject): JSONObject {
        val payload = value.toString().toByteArray(Charsets.UTF_8)
        fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return JSONObject().put("payload", encode(payload)).put("signature", signUpload(payload))
    }
    fun signUpload(payload: ByteArray): String = Base64.encodeToString(
        Signature.getInstance("SHA256withECDSA").run { initSign(signingKey()); update(payload); sign() },
        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    fun challenge(value: JSONObject): JSONObject = sign(value).put("public_key",
        Base64.encodeToString(store.getCertificate(SIGNING).publicKey.encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
    companion object {
        private const val ENCRYPTION = "aerovision-device-accounts-v1"
        private const val SIGNING = "aerovision-device-signing-v1"
    }
}
