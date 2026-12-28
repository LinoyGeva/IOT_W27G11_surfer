package org.aerovision.hub

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in read-only real Android health projection. No radio or recording changes. */
@RunWith(AndroidJUnit4::class)
class SetupDiagnosticsAndroidTest {
    @Test fun currentHealthAndDiagnosticPagesCanBeReadWithoutAccountOrNetworkMutation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("setupDiagnosticCheck") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val hub = instrumentation.targetContext.applicationContext as HubApplication
        instrumentation.runOnMainSync {
            val journal = SetupDiagnostics(SystemClock::elapsedRealtime,
                utc = { hub.clock.takeIf { it.ready }?.now() })
            run {
                val bytes = journal.page(0, setupHealth(hub))
                assertTrue(bytes.size <= 4096)
                val first = JSONObject(String(bytes)).getJSONObject("diagnostics")
                val last = first.getLong("latest_sequence")
                val second = JSONObject(String(journal.page(last, setupHealth(hub)))).getJSONObject("diagnostics")
                assertEquals(first.getString("scope_id"), second.getString("scope_id"))
                assertEquals(last, second.getLong("latest_sequence"))
                assertFalse(first.has("account")); assertFalse(first.has("session_id"))
                assertFalse(first.has("ssid")); assertFalse(first.has("password"))
                File(hub.filesDir, "setup-diagnostics-check.json").writeText(JSONObject()
                    .put("input_mode", "real Android health; no operation injected")
                    .put("page_bytes", bytes.size).put("health", first.getJSONArray("health"))
                    .put("history_count", first.getJSONArray("items").length())
                    .put("repeat_poll_did_not_duplicate", true).toString(2))
            }
        }
    }
}
