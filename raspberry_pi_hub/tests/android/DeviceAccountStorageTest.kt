package org.aerovision.hub

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID

/** Isolated synthetic preferences; no surfer sign-in, real recording or radio operation. */
@RunWith(AndroidJUnit4::class)
class DeviceAccountStorageTest {
    @Test fun deviceSignatureVerifiesAndCapabilitiesRoundTripOnlyThroughPrivateEncryptedStorage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val namespace = "synthetic-device-${UUID.randomUUID()}"
        val storage = AndroidDeviceAccounts(context, namespace)
        val preferences = context.getSharedPreferences("controller-device-$namespace", Context.MODE_PRIVATE)
        try {
            val challenge = storage.challenge(JSONObject().put("version", 1).put("nonce", UUID.randomUUID().toString()))
            val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getUrlDecoder().decode(challenge.getString("public_key"))))
            val verified = Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey); update(Base64.getUrlDecoder().decode(challenge.getString("payload")))
                verify(Base64.getUrlDecoder().decode(challenge.getString("signature")))
            }
            assertTrue(verified)
            assertEquals(storage.deviceId, AndroidDeviceAccounts(context, namespace).deviceId)
            assertEquals(1L, storage.nextSetupSequence())
            assertEquals(2L, AndroidDeviceAccounts(context, namespace).nextSetupSequence())
            val value = "synthetic-private-device-upload-credential"
            storage.save(value)
            assertEquals(value, AndroidDeviceAccounts(context, namespace).load())
            assertFalse(preferences.all.toString().contains(value))
            assertNull(AndroidDeviceAccounts(context, "$namespace-other").load())
        } finally { preferences.edit().clear().commit() }
    }
}
