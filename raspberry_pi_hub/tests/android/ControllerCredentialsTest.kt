package org.aerovision.hub

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Synthetic tokens only. Native Keystore verification remains pending an Android runtime. */
@RunWith(AndroidJUnit4::class)
class ControllerCredentialsTest {
    @Test fun tokensRoundTripThroughPrivateEncryptedStorageAndSignOutClearsThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val namespace = "synthetic-${UUID.randomUUID()}"
        val credentials = AndroidControllerCredentials(context, namespace)
        try {
            val account = ControllerAccount("synthetic-uid", "00000000-0000-4000-8000-000000000901",
                "synthetic@example.test", "synthetic-private-id", "synthetic-private-refresh", Long.MAX_VALUE)
            credentials.save(account)
            assertEquals(account, AndroidControllerCredentials(context, namespace).load())
            assertNull(AndroidControllerCredentials(context, "$namespace-other-environment").load())
            val suffix = java.security.MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            val saved = context.getSharedPreferences("controller-account-$suffix", android.content.Context.MODE_PRIVATE).all.toString()
            assertFalse(saved.contains(account.idToken)); assertFalse(saved.contains(account.refreshToken))
            credentials.clear(); assertNull(credentials.load())
        } finally { credentials.clear() }
    }
}
