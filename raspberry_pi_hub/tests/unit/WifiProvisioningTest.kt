package org.aerovision.hub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Synthetic Wi-Fi/credentials only; no Android radio, real network or recording store. */
class WifiProvisioningTest {
    private class Wifi : ProvisioningWifi {
        var scans = 0
        var connects = 0
        var savedConnects = 0
        var cancels = 0
        var available = false
        lateinit var scanned: (Result<List<SetupNetwork>>) -> Unit
        lateinit var connected: (Result<SetupConnection>) -> Unit
        override fun capabilities() = WifiSetupCapabilities(available, available, if (available) null else WifiSetupError.WIFI_OFF)
        override fun scan(done: (Result<List<SetupNetwork>>) -> Unit) { scans++; scanned = done }
        override fun connect(credentials: WifiSetupCredentials, done: (Result<SetupConnection>) -> Unit) { connects++; connected = done }
        override fun connectSaved(ssid: String, done: (Result<SetupConnection>) -> Unit) { savedConnects++; connected = done }
        override fun cancel() { cancels++ }
    }
    private fun command(op: String, id: String = UUID.randomUUID().toString()): JSONObject =
        JSONObject().put("version", 1).put("request_id", id).put("op", op)
    private fun connection(id: String = UUID.randomUUID().toString()) = command("connect_wifi", id)
        .put("ssid", "Synthetic network").put("security", "wpa2").put("password", "fixture-password")
    private fun WifiProvisioning.send(json: JSONObject, authorized: Boolean = true) = submit(json.toString().toByteArray(), authorized)

    @Test fun savedConnectionRequiresOnlyAnSsidAndRetriesNeverRepeatRadioWork() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        val request = command("connect_saved_wifi").put("ssid", "Synthetic saved")
        assertEquals(WifiSetupError.UNAUTHORIZED, engine.send(request, false).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(JSONObject(request.toString()).put("password", "fixture-password")).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(JSONObject(request.toString()).put("ssid", "")).error)
        assertEquals(0, wifi.savedConnects)
        assertEquals("CONNECTING", engine.send(request).state!!.state)
        engine.send(JSONObject(request.toString()))
        assertEquals(1, wifi.savedConnects)
        assertEquals(0, wifi.connects)
        assertEquals(WifiSetupError.ID_CONFLICT, engine.send(JSONObject(request.toString()).put("ssid", "Another")).error)
        wifi.connected(Result.success(SetupConnection("Synthetic saved", true)))
        assertEquals("CONNECTED", engine.send(request).state!!.state)
        assertEquals(1, wifi.savedConnects)
    }

    @Test fun savedConnectionDoesNotAcceptWrongNetworkAndPreservesSafeProfileErrors() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        fun request() = command("connect_saved_wifi").put("ssid", "Synthetic saved")
        engine.send(request())
        wifi.connected(Result.success(SetupConnection("Wrong network", true)))
        assertEquals(WifiSetupError.CONNECT_FAILED, engine.state.error)
        assertNull(engine.state.connection)
        engine.send(request())
        wifi.connected(Result.failure(WifiSetupException(WifiSetupError.AMBIGUOUS_NETWORK)))
        assertEquals(WifiSetupError.AMBIGUOUS_NETWORK, engine.state.error)
        engine.send(request())
        wifi.connected(Result.failure(WifiSetupException(WifiSetupError.SAVED_NETWORK_NOT_FOUND)))
        assertEquals(WifiSetupError.SAVED_NETWORK_NOT_FOUND, engine.state.error)
        engine.send(command("scan_wifi"))
        wifi.scanned(Result.success(listOf(SetupNetwork("Synthetic saved", "wpa2", -40, true))))
        assertTrue(JSONObject(engine.state.json()).getJSONArray("networks").getJSONObject(0).getBoolean("saved"))
    }

    @Test fun statusDoesNotNeedWifiButUnauthorizedCommandsNeverReachTheRadio() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        assertFalse(wifi.capabilities().scan)
        assertEquals("UNCONFIGURED", engine.send(command("get_status")).state!!.state)
        assertEquals(WifiSetupError.UNAUTHORIZED, engine.send(connection(), false).error)
        assertEquals(WifiSetupError.UNAUTHORIZED, engine.send(command("scan_wifi"), false).error)
        assertEquals(0, wifi.scans + wifi.connects)
        assertEquals(WifiSetupState(), engine.state)
    }

    @Test fun malformedVersionFieldsUtf8AndOversizedInputHaveNoSideEffects() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        assertEquals(WifiSetupError.UNSUPPORTED_VERSION, engine.send(command("scan_wifi").put("version", 2)).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(command("scan_wifi").put("extra", "unexpected")).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(command("scan_wifi", "not-an-id")).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.submit(byteArrayOf(0xc3.toByte(), 0x28), true).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.submit(ByteArray(WifiProvisioning.MAX_COMMAND_BYTES + 1), true).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(command("unknown")).error)
        assertEquals(0, wifi.scans + wifi.connects)
    }

    @Test fun credentialsUseUtf8SsidLimitsAndDoNotTrimOrExposeSecrets() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(connection().put("ssid", "é".repeat(17))).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(connection().put("password", "short")).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(connection().put("ssid", "bad\nname")).error)
        assertEquals(WifiSetupError.INVALID_REQUEST, engine.send(connection().put("security", "open")).error)
        assertNull(engine.send(connection().put("ssid", "é".repeat(16))).error)
        assertEquals(1, wifi.connects)
        assertFalse(WifiSetupCredentials("private name", "wpa2", "fixture-password").toString().contains("fixture"))
        assertFalse(WifiSetupCredentials("private name", "wpa2", "fixture-password").toString().contains("private name"))
    }

    @Test fun scanBoundsDeduplicatesAndOrdersResultsThenIdenticalRetryUsesCachedResult() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        val request = command("scan_wifi")
        assertEquals("SCANNING", engine.send(request).state!!.state)
        val rows = (0..80).map { SetupNetwork("fixture-$it", "wpa2", -it) } +
            listOf(SetupNetwork("fixture-0", "wpa2", -99), SetupNetwork("", "unsupported", 0))
        wifi.scanned(Result.success(rows))
        val completed = engine.state
        assertEquals("SCAN_COMPLETE", completed.state)
        assertEquals(WifiProvisioning.MAX_NETWORKS, completed.networks.size)
        assertEquals(SetupNetwork("fixture-0", "wpa2", 0), completed.networks.first())
        assertEquals(completed, engine.send(request).state)
        assertEquals(1, wifi.scans)
        assertTrue(completed.sequence > 1)
    }

    @Test fun connectRetryDoesNotReconnectAndConflictingContentUnderOneIdIsRejected() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        val request = connection()
        assertEquals("CONNECTING", engine.send(request).state!!.state)
        assertEquals("CONNECTING", engine.send(JSONObject(request.toString())).state!!.state)
        assertEquals(WifiSetupError.ID_CONFLICT, engine.send(JSONObject(request.toString()).put("password", "different-fixture")).error)
        assertEquals(WifiSetupError.BUSY, engine.send(command("scan_wifi")).error)
        assertEquals(1, wifi.connects)
        wifi.connected(Result.success(SetupConnection("Synthetic network", false)))
        assertEquals("CONNECTED", engine.state.state)
        assertFalse(engine.state.connection!!.internetAvailable)
        assertEquals("NOT_CHECKED", JSONObject(engine.state.json()).getString("backend_status"))
        assertFalse(engine.state.json().contains("fixture-password"))
        assertEquals(engine.state, engine.send(request).state)
        assertEquals(1, wifi.connects)
    }

    @Test fun anotherNetworkOrAnExceptionWithAPasswordCannotBecomeSuccessOrLeak() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        engine.send(connection())
        wifi.connected(Result.success(SetupConnection("Unrelated network", true)))
        assertEquals(WifiSetupError.CONNECT_FAILED, engine.state.error)
        assertNull(engine.state.connection)
        engine.send(connection())
        wifi.connected(Result.failure(IllegalStateException("fixture-password")))
        assertEquals(WifiSetupError.CONNECT_FAILED, engine.state.error)
        assertFalse(engine.state.toString().contains("fixture-password"))
        assertFalse(engine.state.json().contains("fixture-password"))
    }

    @Test fun cancelAndCloseInvalidateLateCallbacksAndClearSensitiveStatus() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        val request = command("scan_wifi")
        engine.send(request)
        val late = wifi.scanned
        val cancel = command("cancel")
        engine.send(cancel)
        assertEquals(WifiSetupError.CANCELLED, engine.state.error)
        late(Result.success(listOf(SetupNetwork("late", "wpa2", -10))))
        assertTrue(engine.state.networks.isEmpty())
        assertEquals(WifiSetupError.CANCELLED, engine.send(request).state!!.error)
        engine.send(cancel)
        assertEquals(1, wifi.cancels)
        engine.send(connection())
        val connection = wifi.connected
        engine.close()
        connection(Result.success(SetupConnection("Synthetic network", true)))
        assertEquals("CLOSED", engine.state.state)
        assertNull(engine.state.connection)
        assertEquals(WifiSetupError.CLOSED, engine.send(command("get_status")).error)
    }

    @Test fun boundedLedgerReservesCancellationAndDoesNotEvictOldIds() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        val first = command("scan_wifi")
        repeat(WifiProvisioning.MAX_REQUESTS - 1) { index ->
            engine.send(if (index == 0) first else command("scan_wifi"))
            if (index < WifiProvisioning.MAX_REQUESTS - 2) wifi.scanned(Result.success(emptyList()))
        }
        assertEquals(WifiSetupError.BUSY, engine.send(command("scan_wifi")).error)
        assertNull(engine.send(command("cancel")).error)
        assertEquals(WifiSetupError.REQUEST_LIMIT, engine.send(command("scan_wifi")).error)
        assertEquals("SCAN_COMPLETE", engine.send(first).state!!.state)
    }

    @Test fun closingFromAnObserverCannotStartANewRadioOperation() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        engine.onChange = { if (it.state == "SCANNING") engine.close() }
        engine.send(command("scan_wifi"))
        assertEquals("CLOSED", engine.state.state)
        assertEquals(0, wifi.scans)
    }

    @Test fun cancelAfterSuccessPreservesConnectionAndCloseFromCancelObserverStaysClosed() {
        val wifi = Wifi(); val engine = WifiProvisioning(wifi)
        engine.send(connection())
        wifi.connected(Result.success(SetupConnection("Synthetic network", true)))
        val connected = engine.state
        assertEquals(connected, engine.send(command("cancel")).state)
        assertEquals(0, wifi.cancels)
        engine.send(command("scan_wifi"))
        engine.onChange = { if (it.error == WifiSetupError.CANCELLED) engine.close() }
        assertEquals("CLOSED", engine.send(command("cancel")).state!!.state)
        assertEquals(WifiSetupError.CLOSED, engine.send(command("scan_wifi")).error)
    }

    @Test fun androidResultHelpersDoNotMisclassifyEnterpriseAndHandleQuotedSsids() {
        assertEquals("unsupported", AndroidProvisioningWifi.security("[WPA2-EAP-CCMP][ESS]"))
        assertEquals("wpa2", AndroidProvisioningWifi.security("[WPA2-PSK-CCMP][SAE][ESS]"))
        assertEquals("wpa3", AndroidProvisioningWifi.security("[SAE][ESS]"))
        assertEquals("unsupported", AndroidProvisioningWifi.security("[ESS]"))
        assertTrue(AndroidProvisioningWifi.matchesSsid("\"some\\name\"", "some\\name"))
        assertTrue(AndroidProvisioningWifi.matchesSsid(JSONObject.quote("a\"b"), "a\"b"))
        assertFalse(AndroidProvisioningWifi.matchesSsid("<unknown ssid>", "somewhere"))
    }
}
