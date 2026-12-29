package org.aerovision.hub

import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ControllerClockAndroidTest {
    @Test fun privateCacheRestoresOnlyForTheSameBootAndEndpoint() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "synthetic-clock-test-${UUID.randomUUID()}"
        val endpoint = ControllerEndpoints.cloud("clock-tests")
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
        val original = ClockAnchor(endpoint.api, boot, Instant.parse("2026-01-01T00:00:00Z"),
            SystemClock.elapsedRealtimeNanos(), 1)
        try {
            AndroidClockStorage(context, name).save(original)
            val restored = ControllerClock(endpoint, boot, AndroidClockStorage(context, name), SystemClock::elapsedRealtimeNanos)
            assertTrue(restored.ready)
            assertTrue(restored.now() >= original.utc)
            assertFalse(ControllerClock(endpoint, boot + 1, AndroidClockStorage(context, name), SystemClock::elapsedRealtimeNanos).ready)
            assertFalse(ControllerClock(ControllerEndpoints.cloud("other-tests"), boot,
                AndroidClockStorage(context, name), SystemClock::elapsedRealtimeNanos).ready)
        } finally { context.deleteSharedPreferences(name) }
    }

    /** Opt-in operational check. No session creation, sensor input or account mutation. */
    @Test fun applicationCalibratesOverHttpsWithoutSettingAndroidTime() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Requires online clockReview=true", args.getString("clockReview") == "true" && BuildConfig.CONTROLLER_PROJECT_ID.isNotEmpty())
        val app = instrumentation.targetContext.applicationContext as HubApplication
        val deadline = SystemClock.elapsedRealtime() + 60_000
        while (!app.clock.ready && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        assertTrue(app.clock.status, app.clock.ready)
        val endpoint = ControllerEndpoints.cloud(BuildConfig.CONTROLLER_PROJECT_ID)
        val nonce = UUID.randomUUID().toString()
        val response = UrlControllerTransport().send("GET", endpoint.api + "/controller/time?nonce=$nonce", null, null, false)
        assertEquals(200, response.status)
        val reply = JSONObject(response.body)
        assertEquals(nonce, reply.getString("nonce"))
        val server = Instant.parse(reply.getString("server_time")).toEpochMilli()
        val appDifference = app.clock.now().toEpochMilli() - server
        val systemDifference = System.currentTimeMillis() - server
        assertTrue("App clock differs from server by $appDifference ms", abs(appDifference) < 5_000)
        if (args.getString("wrongSystemClock") == "true")
            assertTrue("Review requires Android clock at least a minute wrong", abs(systemDifference) > 60_000)
        instrumentation.sendStatus(1, Bundle().apply {
            putString("stream", "\nCLOCK_REVIEW: app_minus_server_ms=$appDifference system_minus_server_ms=$systemDifference\n")
        })
    }
}
