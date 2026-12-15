package org.aerovision.hub

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Tokens stay in private, Keystore-encrypted app storage. Passwords are never persisted. */
class AndroidControllerCredentials(context: Context, namespace: String = "local") : ControllerCredentials {
    private val suffix = java.security.MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    private val preferences = context.getSharedPreferences("controller-account-$suffix", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    override fun load(): ControllerAccount? {
        val encoded = preferences.getString("account", null) ?: return null
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(suffix.toByteArray(Charsets.UTF_8))
        val value = JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
        return ControllerAccount(value.getString("uid"), value.getString("owner_id"), value.getString("email"),
            value.getString("id_token"), value.getString("refresh_token"), value.getLong("expires_at"))
    }
    override fun save(account: ControllerAccount) {
        val value = JSONObject().put("uid", account.uid).put("owner_id", account.ownerId).put("email", account.email)
            .put("id_token", account.idToken).put("refresh_token", account.refreshToken).put("expires_at", account.expiresAt)
        fun encrypt(): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(suffix.toByteArray(Charsets.UTF_8))
            return cipher.iv + cipher.doFinal(value.toString().toByteArray(Charsets.UTF_8))
        }
        fun resetInvalidKey(): ByteArray {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(ALIAS) }
            return encrypt()
        }
        val bytes = try { encrypt() }
        catch (_: android.security.keystore.KeyPermanentlyInvalidatedException) { resetInvalidKey() }
        catch (_: java.security.UnrecoverableKeyException) { resetInvalidKey() }
        check(preferences.edit().putString("account", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }
    override fun clear() { check(preferences.edit().clear().commit()) }
    companion object { private const val ALIAS = "aerovision-controller-account-v1" }
}
