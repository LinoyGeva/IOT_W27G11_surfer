package org.aerovision.hub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** Synthetic identities/keys and real local SQLite. No real account, radio or cloud access. */
class DeviceAccountsTest {
    @get:Rule val folder = TemporaryFolder()
    private class Storage(var value: String? = null) : DeviceAccountStorage {
        var writes = 0
        override fun load() = value
        override fun save(value: String) { writes++; this.value = value }
    }
    private val ownerA = "00000000-0000-4000-8000-000000000901"
    private val ownerB = "00000000-0000-4000-8000-000000000902"
    private val device = UUID.randomUUID().toString()
    private fun claims(owner: String = ownerA) = JSONObject().put("version", 1).put("project_id", "demo-aerovision-test")
        .put("device_id", device).put("nonce", UUID.randomUUID().toString()).put("grant_id", UUID.randomUUID().toString())
        .put("user_id", owner).put("uid", "synthetic-$owner").put("email", "synthetic@example.test")
        .put("issued_at", "2026-12-27T08:00:00Z").put("reuse", false).put("previous_grant_id", JSONObject.NULL)
        .put("previous_sequence", 0).put("upload_token", "s".repeat(43))
    private fun proof(value: JSONObject) = JSONObject().put("payload", value.getString("grant_id")).put("signature", "synthetic-signature")

    @Test fun signedGrantsVerifyOfflineAndRejectAnotherDeviceProjectKeyOrModifiedOwner() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val value = claims(); val bytes = value.toString().toByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(bytes) }.sign()
        val envelope = JSONObject().put("payload", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
            .put("signature", Base64.getUrlEncoder().withoutPadding().encodeToString(signature))
        val publicKey = Base64.getEncoder().encodeToString(keys.public.encoded)
        assertEquals(ownerA, DeviceGrantVerification.verify(envelope, publicKey, "demo-aerovision-test", device).getString("user_id"))
        assertTrue(DeviceGrantVerification.matchesChallenge(value, value.getString("nonce"), ownerA, null, 0))
        assertFalse(DeviceGrantVerification.matchesChallenge(value, UUID.randomUUID().toString(), ownerA, null, 0))
        assertFalse(DeviceGrantVerification.matchesChallenge(value, value.getString("nonce"), ownerB, null, 0))
        assertFalse(DeviceGrantVerification.matchesChallenge(value, value.getString("nonce"), ownerA, UUID.randomUUID().toString(), 0))
        assertFalse(DeviceGrantVerification.matchesChallenge(value, value.getString("nonce"), ownerA, null, 1))
        assertThrows(IllegalArgumentException::class.java) { DeviceGrantVerification.verify(envelope, publicKey, "another-project", device) }
        assertThrows(IllegalArgumentException::class.java) { DeviceGrantVerification.verify(envelope, publicKey, "demo-aerovision-test", UUID.randomUUID().toString()) }
        val changed = JSONObject(envelope.toString()).put("payload", Base64.getUrlEncoder().withoutPadding().encodeToString(value.put("user_id", ownerB).toString().toByteArray()))
        assertThrows(IllegalArgumentException::class.java) { DeviceGrantVerification.verify(changed, publicKey, "demo-aerovision-test", device) }
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        assertThrows(IllegalArgumentException::class.java) { DeviceGrantVerification.verify(envelope,
            Base64.getEncoder().encodeToString(other.public.encoded), "demo-aerovision-test", device) }
    }

    @Test fun sessionBindingsAndCountersSurviveRestartAndDoNotChangeIdsOrOldOwners() {
        val file = folder.newFile(); val id = UUID.randomUUID().toString(); val at = Instant.parse("2026-12-27T08:00:00Z")
        val session = RecordingStore(JdbcRecordingDatabase(file)).use { store ->
            store.start(ownerA, RecordingMode.LIVE, at, 1, grantId = id).also {
                store.stop(it.sessionId, at.plusSeconds(2)); assertEquals(RecordingBinding(id, 1), store.binding(it.sessionId))
            }
        }
        RecordingStore(JdbcRecordingDatabase(file)).use { store ->
            assertEquals(1, store.grantSequence(id)); assertEquals(RecordingBinding(id, 1), store.binding(session.sessionId))
            val second = store.start(ownerA, RecordingMode.LIVE, at.plusSeconds(3), 3, grantId = id)
            assertEquals(RecordingBinding(id, 2), store.binding(second.sessionId))
            assertEquals(ownerA, store.pending().first().ownerId)
            assertEquals(session.sessionId, store.pending().first().sessionId)
        }
    }

    @Test fun bufferedDataForBothSurfersUploadsAfterHandoverAndEvenWithoutAnActiveLogin() {
        val storage = Storage(); val devices = DeviceAccounts(storage)
        val a = claims(ownerA); devices.accept(a, proof(a), emptySet())
        val at = Instant.parse("2026-12-27T08:00:00Z")
        RecordingStore(JdbcRecordingDatabase(folder.newFile())).use { store ->
            val sessionA = store.start(ownerA, RecordingMode.LIVE, at, 1, grantId = a.getString("grant_id"))
            store.stop(sessionA.sessionId, at.plusSeconds(1))
            val b = claims(ownerB); devices.accept(b, proof(b), store.grantIds())
            val sessionB = store.start(ownerB, RecordingMode.LIVE, at.plusSeconds(2), 2, grantId = b.getString("grant_id"))
            store.stop(sessionB.sessionId, at.plusSeconds(3))
            devices.clearActive()
            val restored = DeviceAccounts(storage) { "synthetic-signature" }
            assertNull(restored.active()); assertEquals(setOf(ownerA, ownerB), restored.owners().toSet())
            val requests = mutableListOf<Pair<String, String>>()
            val http = ControllerTransport { method, url, body, token, _ ->
                if (url.endsWith("/handoffs/commit")) ControllerResponse(200, JSONObject().put("grant_id", JSONObject(body!!).getString("payload")).put("accepted", true).toString())
                else {
                    val value = JSONObject(body!!); val sid = value.getString("session_id")
                    requests += sid to token!!
                    val request = UploadRequest("unused", sid, if (sid == sessionA.sessionId) ownerA else ownerB,
                        if (url.endsWith("/end")) "end" else "start", body)
                    ControllerResponse(200, receipt(request))
                }
            }
            val endpoints = ControllerEndpoints.local("localhost")
            val auth = ControllerAuth(endpoints, http, MemoryControllerCredentials(), devices = restored)
            val sync = ControllerSync(store, auth, endpoints, http)
            repeat(3) { sync.pass() }
            assertEquals(0, store.stats().pending); assertEquals(4, requests.size)
            requests.forEach { (sid, token) ->
                assertTrue(token.startsWith("avhub.${if (sid == sessionA.sessionId) a.getString("grant_id") else b.getString("grant_id")}.1.$sid."))
            }
            assertEquals(1, store.grantSequence(a.getString("grant_id")))
            assertNull(store.binding(sessionA.sessionId)) // Fully acknowledged local rows reclaimed.
            assertFalse(restored.grant(a.getString("grant_id"))!!.toString().contains("ssss"))
        }
    }

    @Test fun unreadableCredentialStorageIsNotSilentlyOverwritten() {
        val storage = Storage("invalid encrypted-record representation")
        val devices = DeviceAccounts(storage)
        assertTrue(devices.unavailable); assertNull(devices.active())
        assertThrows(IllegalStateException::class.java) { devices.accept(claims(), JSONObject(), emptySet()) }
        assertEquals(0, storage.writes)
    }
}
