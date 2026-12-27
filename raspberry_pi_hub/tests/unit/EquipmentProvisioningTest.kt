package org.aerovision.hub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Synthetic protocol/adapter fixtures. No Bluetooth, account changes or real session writes. */
class EquipmentProvisioningTest {
    private class Port : ProvisioningEquipment {
        var open = false
        var pending = false
        var signedIn = false
        var scans = 0; var connects = 0; var saves = 0; var cancels = 0
        var scanDone: ((Result<List<EquipmentCandidate>>) -> Unit)? = null
        var connectDone: ((Result<Unit>) -> Unit)? = null
        var rows = EquipmentKind.entries.map { EquipmentSource(it, null, null, false, false, "NOT_SELECTED") }
        override fun sources() = rows
        override fun sessionOpen() = open
        override fun configurationPending() = pending
        override fun surferSignedIn() = signedIn
        override fun scan(kind: EquipmentKind, done: (Result<List<EquipmentCandidate>>) -> Unit) { scans++; scanDone = done }
        override fun connect(candidate: EquipmentCandidate, done: (Result<Unit>) -> Unit) { connects++; connectDone = done }
        override fun remove(kind: EquipmentKind) = Result.success(Unit)
        override fun finish(): Result<Unit> { saves++; pending = false; return Result.success(Unit) }
        override fun cancel() { cancels++ }
    }
    private fun command(op: String, id: String = UUID.randomUUID().toString(), vararg fields: Pair<String, Any>): ByteArray =
        JSONObject().put("version", 1).put("request_id", id).put("op", op).also { json -> fields.forEach { json.put(it.first, it.second) } }
            .toString().toByteArray()
    private val hr = EquipmentCandidate(EquipmentKind.HR, "AA:BB:CC:DD:EE:01", "Synthetic HR", -45)

    @Test fun liveWifiAndRecordingReadinessAreIndependentOfOldSetupCommands() {
        var link = SetupWifiLink(WifiLinkState.CONNECTED, "Synthetic current", true)
        val wifi = object : ProvisioningWifi {
            override fun capabilities() = WifiSetupCapabilities(true, true, null)
            override fun link() = link
            override fun scan(done: (Result<List<SetupNetwork>>) -> Unit) = done(Result.success(emptyList()))
            override fun connect(credentials: WifiSetupCredentials, done: (Result<SetupConnection>) -> Unit) { fail("Unexpected radio operation") }
            override fun cancel() { }
        }
        val gear = Port().apply { pending = true; rows = rows.map { it.copy(connected = it.kind == EquipmentKind.HR) } }
        val phone = PhoneProvisioning(wifi, gear)
        fun snapshot() = JSONObject(String(phone.snapshot()))
        assertEquals("UNCONFIGURED", snapshot().getJSONObject("status").getString("state"))
        assertEquals("Synthetic current", snapshot().getJSONObject("wifi_link").getString("ssid"))
        assertTrue(snapshot().getJSONObject("equipment").getBoolean("configuration_pending"))
        assertFalse(snapshot().getJSONObject("equipment").getBoolean("surfer_signed_in"))
        phone.submit(command("scan_wifi"), true)
        link = SetupWifiLink(WifiLinkState.OFF)
        gear.signedIn = true
        val current = snapshot()
        assertEquals("OFF", current.getJSONObject("wifi_link").getString("state"))
        assertTrue(current.getJSONObject("wifi_link").isNull("ssid"))
        assertTrue(current.getJSONObject("equipment").getBoolean("surfer_signed_in"))
        phone.submit(command("finish_equipment", fields = arrayOf("review_token" to current.getJSONObject("equipment").getString("review_token"))), true)
        assertFalse(snapshot().getJSONObject("equipment").getBoolean("configuration_pending"))
    }

    @Test fun unauthorizedMalformedAndOpenSessionRequestsNeverReachTheRadio() {
        val port = Port(); val setup = EquipmentProvisioning(port)
        val bytes = command("scan_equipment", fields = arrayOf("kind" to "HR"))
        assertEquals(WifiSetupError.UNAUTHORIZED, setup.submit(bytes, false))
        assertEquals(WifiSetupError.INVALID_REQUEST, setup.submit(command("scan_equipment", "not-uuid", "kind" to "HR"), true))
        assertEquals(WifiSetupError.INVALID_REQUEST, setup.submit(command("scan_equipment", fields = arrayOf("kind" to "HR", "extra" to true)), true))
        port.open = true
        assertEquals(WifiSetupError.SESSION_OPEN, setup.submit(bytes, true))
        assertEquals(0, port.scans)
    }
    @Test fun explicitCandidatesRetriesConflictsAndLateCallbacksAreBounded() {
        val port = Port(); val setup = EquipmentProvisioning(port); val id = UUID.randomUUID().toString()
        val bytes = command("scan_equipment", id, "kind" to "HR")
        assertNull(setup.submit(bytes, true)); assertNull(setup.submit(bytes, true)); assertEquals(1, port.scans)
        assertEquals(WifiSetupError.ID_CONFLICT, setup.submit(command("scan_equipment", id, "kind" to "ATLAS"), true))
        val late = port.scanDone!!
        assertNull(setup.submit(command("cancel_equipment"), true))
        late(Result.success(listOf(hr)))
        assertTrue(setup.state.candidates.isEmpty()); assertEquals("IDLE", setup.state.state)
        assertEquals(WifiSetupError.CANCELLED, setup.submit(bytes, true))
        setup.submit(command("scan_equipment", fields = arrayOf("kind" to "HR")), true)
        port.scanDone!!(Result.success(listOf(hr, hr, hr.copy(kind = EquipmentKind.ATLAS))))
        assertEquals(listOf(hr), setup.state.candidates)
        assertEquals(WifiSetupError.DEVICE_NOT_FOUND, setup.submit(command("connect_equipment", fields = arrayOf("kind" to "HR", "address" to "AA:BB:CC:DD:EE:02")), true))
        assertNull(setup.submit(command("connect_equipment", fields = arrayOf("kind" to "HR", "address" to hr.address)), true))
        assertEquals(1, port.connects)
    }
    @Test fun finishNeedsARealConnectionAndMatchingReviewAndDoesNotRepeatTheSave() {
        val port = Port(); val setup = EquipmentProvisioning(port)
        fun finish(id: String = UUID.randomUUID().toString(), token: String = setup.snapshot().getString("review_token")) =
            command("finish_equipment", id, "review_token" to token)
        assertEquals(WifiSetupError.NO_CONNECTED_DEVICE, setup.submit(finish(), true))
        port.rows = port.rows.map { if (it.kind == EquipmentKind.HR) it.copy(address = hr.address, connected = true) else it }
        assertTrue(setup.snapshot().getBoolean("can_continue"))
        val oldToken = setup.snapshot().getString("review_token")
        port.rows = port.rows.map { if (it.kind == EquipmentKind.HR) it.copy(dataAvailable = true) else it }
        assertEquals(WifiSetupError.CONFIGURATION_CHANGED, setup.submit(finish(token = oldToken), true))
        val bytes = finish(); assertNull(setup.submit(bytes, true)); assertNull(setup.submit(bytes, true))
        assertEquals(1, port.saves); assertEquals("SAVED", setup.state.state)
    }
    @Test fun closeRejectsLateConnectAndDoesNotClaimSuccess() {
        val port = Port(); val setup = EquipmentProvisioning(port)
        setup.submit(command("scan_equipment", fields = arrayOf("kind" to "HR")), true)
        port.scanDone!!(Result.success(listOf(hr)))
        setup.submit(command("connect_equipment", fields = arrayOf("kind" to "HR", "address" to hr.address)), true)
        setup.close(); port.connectDone!!(Result.success(Unit))
        assertEquals(1, port.cancels)
        assertEquals(WifiSetupError.CLOSED, setup.submit(command("cancel_equipment"), true))
    }
    @Test fun thePhoneCannotReuseAWifiRequestIdForEquipmentOrRunBothScans() {
        val gear = Port()
        val wifi = object : ProvisioningWifi {
            override fun capabilities() = WifiSetupCapabilities(true, false, WifiSetupError.MANAGED_DEVICE_REQUIRED)
            override fun scan(done: (Result<List<SetupNetwork>>) -> Unit) { }
            override fun connect(credentials: WifiSetupCredentials, done: (Result<SetupConnection>) -> Unit) { }
            override fun cancel() { }
        }
        val phone = PhoneProvisioning(wifi, gear); val id = UUID.randomUUID().toString()
        phone.submit(command("scan_wifi", id), true)
        phone.submit(command("scan_equipment", id, "kind" to "HR"), true)
        assertEquals("ID_CONFLICT", JSONObject(String(phone.snapshot())).getString("error"))
        phone.submit(command("scan_equipment", fields = arrayOf("kind" to "HR")), true)
        assertEquals("BUSY", JSONObject(String(phone.snapshot())).getString("error")); assertEquals(0, gear.scans)
    }
    @Test fun configurationBlocksTapAndStartWithoutChangingAnOpenSession() {
        val controller = SessionController(false)
        controller.configureEquipment(true); controller.sideInput(SideInput.TAP, 1_000); controller.start(2_000)
        assertFalse(controller.state.hasSession)
        controller.configureEquipment(false); controller.sideInput(SideInput.TAP, 3_000)
        assertTrue(controller.state.active)
        controller.monitorEquipment(true); controller.monitorSensors(false)
        controller.pause(); assertTrue(controller.state.liveSensorsWanted)
    }
    @Test fun failedEquipmentRequestsStillReserveTheirIdsAcrossOperationFamilies() {
        val gear = Port()
        val wifi = object : ProvisioningWifi {
            override fun capabilities() = WifiSetupCapabilities(false, false, WifiSetupError.WIFI_OFF)
            override fun scan(done: (Result<List<SetupNetwork>>) -> Unit) { fail("Unexpected Wi-Fi scan") }
            override fun connect(credentials: WifiSetupCredentials, done: (Result<SetupConnection>) -> Unit) { fail("Unexpected network change") }
            override fun cancel() { }
        }
        val phone = PhoneProvisioning(wifi, gear); val id = UUID.randomUUID().toString()
        phone.submit(command("finish_equipment", id, "review_token" to EquipmentSetupState.reviewToken(gear.rows, false)), true)
        assertEquals("NO_CONNECTED_DEVICE", JSONObject(String(phone.snapshot())).getString("error"))
        phone.submit(command("scan_wifi", id), true)
        assertEquals("ID_CONFLICT", JSONObject(String(phone.snapshot())).getString("error"))
    }
    @Test fun fullUnicodeWifiAndEquipmentResultsStayInsideTheBleReplyLimit() {
        val gear = Port().apply { rows = rows.map { it.copy(name = "😀".repeat(12)) } }
        val wifi = object : ProvisioningWifi {
            override fun capabilities() = WifiSetupCapabilities(true, false, null)
            override fun scan(done: (Result<List<SetupNetwork>>) -> Unit) = done(Result.success((1..32).map {
                SetupNetwork("😀".repeat(7) + it, "unsupported", -100)
            }))
            override fun connect(credentials: WifiSetupCredentials, done: (Result<SetupConnection>) -> Unit) { fail("Unexpected network change") }
            override fun cancel() { }
        }
        var challenge: JSONObject? = null
        val deviceId = UUID.randomUUID().toString()
        val proof = JSONObject().put("payload", "c".repeat(360)).put("signature", "s".repeat(96))
        val account = object : ProvisioningAccount {
            override fun snapshot() = JSONObject().put("version", 1).put("device_id", deviceId)
                .put("current_user_id", UUID.randomUUID().toString()).put("device_authorized", true)
                .put("session_state", "RECORDING").put("challenge", challenge ?: JSONObject.NULL).put("activation", proof)
            override fun prepare(target: String, done: (Result<Unit>) -> Unit) { fail("Unexpected account operation") }
            override fun connect(grant: JSONObject, confirmEnd: Boolean, done: (Result<Unit>) -> Unit) { fail("Unexpected handover") }
            override fun cancel() { }
        }
        val phone = PhoneProvisioning(wifi, gear, account)
        phone.submit(command("scan_wifi"), true)
        phone.submit(command("scan_equipment", fields = arrayOf("kind" to "HR")), true)
        gear.scanDone!!(Result.success((0..15).map { hr.copy(address = "AA:BB:CC:DD:EE:" + "%02X".format(it), name = "😀".repeat(12)) }))
        val bytes = phone.snapshot()
        assertTrue(bytes.size <= ProvisioningWire.MAX_REPLY_BYTES)
        assertEquals(16, JSONObject(String(bytes)).getJSONObject("equipment").getJSONArray("candidates").length())
        challenge = JSONObject().put("payload", "c".repeat(1800)).put("signature", "s".repeat(96)).put("public_key", "p".repeat(122))
        val signing = phone.snapshot()
        assertTrue(signing.size <= ProvisioningWire.MAX_REPLY_BYTES)
        assertEquals(0, JSONObject(String(signing)).getJSONObject("status").getJSONArray("networks").length())
        assertEquals(0, JSONObject(String(signing)).getJSONObject("equipment").getJSONArray("candidates").length())
        challenge = null
        assertEquals(16, JSONObject(String(phone.snapshot())).getJSONObject("equipment").getJSONArray("candidates").length())
    }
}
