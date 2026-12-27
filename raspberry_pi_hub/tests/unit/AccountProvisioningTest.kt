package org.aerovision.hub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class AccountProvisioningTest {
    private class Port : ProvisioningAccount {
        var prepares = 0; var connects = 0; var cancels = 0
        var confirm: Boolean? = null
        var done: ((Result<Unit>) -> Unit)? = null
        override fun snapshot() = JSONObject().put("version", 1)
        override fun prepare(target: String, done: (Result<Unit>) -> Unit) { prepares++; this.done = done }
        override fun connect(grant: JSONObject, confirmEnd: Boolean, done: (Result<Unit>) -> Unit) { connects++; confirm = confirmEnd; this.done = done }
        override fun cancel() { cancels++ }
    }
    private fun command(op: String, id: String = UUID.randomUUID().toString()) = JSONObject().put("version", 1).put("request_id", id).put("op", op)
    private fun AccountProvisioning.send(body: JSONObject) = submit(body.toString().toByteArray())
    @Test fun malformedCommandsDoNotReachTheAccountPortAndRetriesNeverRepeatHandover() {
        val port = Port(); val protocol = AccountProvisioning(port)
        assertEquals(WifiSetupError.INVALID_REQUEST, protocol.send(command("connect_surfer").put("grant", "raw-token")))
        assertEquals(WifiSetupError.INVALID_REQUEST, protocol.send(command("prepare_surfer_login").put("user_id", "not-a-uuid")))
        assertEquals(0, port.prepares + port.connects)
        val prepare = command("prepare_surfer_login").put("user_id", UUID.randomUUID().toString())
        assertNull(protocol.send(prepare)); assertNull(protocol.send(prepare)); assertEquals(1, port.prepares)
        assertEquals(WifiSetupError.BUSY, protocol.send(command("cancel_surfer_login")))
        port.done!!(Result.success(Unit))
        val connect = command("connect_surfer").put("grant", JSONObject().put("payload", "synthetic").put("signature", "synthetic"))
            .put("confirm_end", false)
        assertNull(protocol.send(connect)); assertEquals(false, port.confirm)
        assertEquals(WifiSetupError.ID_CONFLICT, protocol.send(JSONObject(connect.toString()).put("confirm_end", true)))
        port.done!!(Result.success(Unit)); assertNull(protocol.send(connect)); assertEquals(1, port.connects)
        assertEquals("CONNECTED", protocol.snapshot().getString("state"))
    }
    @Test fun closeInvalidatesLateCallbacksAndObserverCloseDoesNotStartAnAccountOperation() {
        val port = Port(); val protocol = AccountProvisioning(port)
        protocol.onChange = { protocol.close() }
        protocol.send(command("prepare_surfer_login").put("user_id", UUID.randomUUID().toString()))
        assertEquals(0, port.prepares)
        assertEquals(WifiSetupError.CLOSED, protocol.send(command("cancel_surfer_login")))
        val secondPort = Port(); val second = AccountProvisioning(secondPort)
        second.send(command("prepare_surfer_login").put("user_id", UUID.randomUUID().toString()))
        second.close(); secondPort.done!!(Result.success(Unit))
        assertNotEquals("PREPARED", second.snapshot().optString("state"))
    }
}
