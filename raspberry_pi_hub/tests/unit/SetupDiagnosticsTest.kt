package org.aerovision.hub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SetupDiagnosticsTest {
    private fun body(bytes: ByteArray) = JSONObject(String(bytes)).getJSONObject("diagnostics")
    private fun command(op: String, vararg fields: Pair<String, Any>) = JSONObject().put("version", 1)
        .put("request_id", UUID.randomUUID().toString()).put("op", op).also { x -> fields.forEach { x.put(it.first, it.second) } }
        .toString().toByteArray()
    private class Wifi : ProvisioningWifi {
        var calls=0
        override fun capabilities() = WifiSetupCapabilities(true,true,null)
        override fun scan(done:(Result<List<SetupNetwork>>)->Unit) { calls++; done(Result.failure(IllegalStateException("password secret-token SSID"))) }
        override fun connect(credentials:WifiSetupCredentials,done:(Result<SetupConnection>)->Unit) { calls++; done(Result.failure(IllegalStateException("private-password"))) }
        override fun cancel() {}
    }
    private class Gear : ProvisioningEquipment {
        override fun sources() = emptyList<EquipmentSource>()
        override fun sessionOpen() = false
        override fun scan(kind:EquipmentKind,done:(Result<List<EquipmentCandidate>>)->Unit) = done(Result.success(emptyList()))
        override fun connect(candidate:EquipmentCandidate,done:(Result<Unit>)->Unit) = done(Result.success(Unit))
        override fun remove(kind:EquipmentKind) = Result.success(Unit)
        override fun finish() = Result.success(Unit)
        override fun cancel() {}
    }
    @Test fun errorsAreRetainedDeduplicatedAndDoNotContainRawProducerData() {
        val wifi=Wifi(); val phone=PhoneProvisioning(wifi,Gear(),now={100L})
        val request=command("scan_wifi")
        phone.submit(request,false)
        assertEquals(0,body(phone.diagnosticPage(0)).getJSONArray("items").length())
        phone.submit(request,true)
        val first=body(phone.diagnosticPage(0))
        assertTrue(first.getJSONArray("items").length()>0)
        assertTrue(first.getJSONArray("items").toString().contains("SCAN_FAILED"))
        assertFalse(first.toString().contains("secret-token"));assertFalse(first.toString().contains("SSID"))
        val count=first.getJSONArray("items").length()
        repeat(30){phone.diagnosticPage(0)}
        phone.submit(request,true)
        assertEquals(count,body(phone.diagnosticPage(0)).getJSONArray("items").length())
        assertEquals(1,wifi.calls)
    }
    @Test fun paginationIsBoundedAndMonotonicAndHealthDoesNotDuplicateOnPoll() {
        val journal=SetupDiagnostics({100L})
        repeat(100){journal.rejected("setup",WifiSetupError.CONNECT_FAILED,UUID.randomUUID().toString())}
        val conditions=listOf(SetupHealth("WIFI_OFF"),SetupHealth("secret raw code"))
        var after=0L;val sequences=mutableListOf<Long>();var pages=0
        do {
            val bytes=journal.page(after,conditions);assertTrue(bytes.size<=4096)
            val page=body(bytes);val rows=page.getJSONArray("items")
            repeat(rows.length()){sequences+=rows.getJSONObject(it).getLong("sequence")}
            assertEquals(1,page.getJSONArray("health").length())
            pages++
            if(page.isNull("next_after"))break
            val next=page.getLong("next_after");assertTrue(next>after);after=next
        }while(pages<20)
        assertTrue(pages>1);assertTrue(sequences.size<=50);assertEquals(sequences.distinct(),sequences)
        val last=body(journal.page(0,conditions)).getLong("latest_sequence")
        assertEquals(last,body(journal.page(last,conditions)).getLong("latest_sequence"))
        val restored=body(journal.page(last,emptyList()))
        assertTrue(restored.getJSONArray("items").toString().contains("CONDITION_CLEARED"))
    }
    @Test fun diagnosticReadsDoNotConsumeTheSetupMutationLedger() {
        val phone=PhoneProvisioning(Wifi(),Gear(),now={100L})
        repeat(29){phone.submit(command("scan_wifi"),true);repeat(5){phone.diagnosticPage(0)}}
        phone.submit(command("scan_wifi"),true)
        assertEquals("REQUEST_LIMIT",JSONObject(String(phone.snapshot())).getString("error"))
        assertTrue(body(phone.diagnosticPage(0)).getJSONArray("items").length()<=50)
    }
    @Test fun targetChangeCreatesNewPrivateScopeAndDoesNotReplayOldFailures() {
        val old=UUID.randomUUID().toString();val target=UUID.randomUUID().toString()
        val account=object:ProvisioningAccount {
            override fun snapshot()=JSONObject().put("current_user_id",old).put("challenge","raw-secret-grant")
            override fun prepare(target:String,done:(Result<Unit>)->Unit)=done(Result.success(Unit))
            override fun connect(grant:JSONObject,confirmEnd:Boolean,done:(Result<Unit>)->Unit)=done(Result.success(Unit))
            override fun cancel() {}
        }
        val phone=PhoneProvisioning(Wifi(),Gear(),account,now={100L})
        phone.submit(command("scan_wifi"),true)
        val before=body(phone.diagnosticPage(0))
        phone.submit(command("prepare_surfer_login","user_id" to target),true)
        val after=body(phone.diagnosticPage(0))
        assertNotEquals(before.getString("scope_id"),after.getString("scope_id"))
        assertFalse(after.toString().contains("SCAN_FAILED"));assertFalse(after.toString().contains(old))
        assertFalse(after.toString().contains(target));assertFalse(after.toString().contains("raw-secret-grant"))
    }
    @Test fun healthFailureReturnsSafeConditionRatherThanLosingHistory() {
        val phone=PhoneProvisioning(Wifi(),Gear(),health={error("private-token")},now={100L})
        phone.submit(command("scan_wifi"),true)
        val result=body(phone.diagnosticPage(0))
        assertEquals("HEALTH_UNAVAILABLE",result.getJSONArray("health").getJSONObject(0).getString("code"))
        assertFalse(result.toString().contains("private-token"))
    }
    @Test fun diagnosticFrameUsesExistingFrozenPagesAndRejectsMalformedCursors() {
        val frames=ProvisioningFrames()
        assertEquals(256L,(frames.accept(byteArrayOf(4,0,1,0,0),0) as ProvisioningAction.Diagnostics).after)
        assertThrows(IllegalArgumentException::class.java){frames.accept(byteArrayOf(4,1),0)}
        assertThrows(IllegalArgumentException::class.java){frames.accept(byteArrayOf(4,-1,-1,-1,-1),0)}
        assertEquals(ProvisioningAction.Snapshot,frames.accept(byteArrayOf(2),0))
    }
}
