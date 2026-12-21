package org.aerovision.hub

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.everysight.evskit.android.Evs
import org.aerovision.hub.maverick.HudSessionDot
import org.aerovision.hub.maverick.SessionHudScreen
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Wearer-delivered gestures only; no injected touch callbacks. Measurements are synthetic. */
@RunWith(AndroidJUnit4::class)
class GlassesGestureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun await(message: String, test: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 120_000
        while (SystemClock.elapsedRealtime() < end) {
            var ready = false
            instrumentation.runOnMainSync { ready = test() }
            if (ready) return
            Thread.sleep(100)
        }
        fail(message)
    }
    private fun prompt(step: String) = instrumentation.sendStatus(1, Bundle().apply { putString("stream", "\nWEARER_STEP: $step\n") })

    @Test fun physicalTapSwipeTapControlsCommittedRecordingAndPreservesItsIdentity() {
        assumeTrue("Requires wearerGestures=true and a wearer following the staged prompts",
            InstrumentationRegistry.getArguments().getString("wearerGestures") == "true")
        val context = instrumentation.targetContext
        LiveSensorService.requiredBluetoothPermissions().forEach {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it)
        }
        val intent = Intent(context, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<SessionActivity>(intent).use { scenario ->
            var controller: SessionController? = null
            scenario.onActivity { controller = it.controller; it.controller.setSimulatorEnabled(true) }
            try {
                await("Physical glasses did not become ready") { Evs.instance().isReady() }
                instrumentation.runOnMainSync { Evs.instance().sensors().enableTouch(true) }
                prompt("TAP_START")
                await("Wearer tap did not start durable recording") {
                    controller!!.state.active && !controller!!.state.recordingBusy && controller!!.state.recordingId != null
                }
                val started = controller!!.state
                await("Recording dot did not reach the native SDK frame") {
                    (Evs.instance().screens().getTopmostScreen() as SessionHudScreen).appliedFrame?.marks?.any { it is HudSessionDot } == true
                }
                prompt("SWIPE_WINDOW")
                await("Wearer swipe did not change the window") { controller!!.state.page != started.page }
                assertEquals(started.recordingId, controller!!.state.recordingId)
                assertEquals(started.startedAtMillis, controller!!.state.startedAtMillis)
                prompt("TAP_STOP")
                await("Wearer tap did not pause capture") { !controller!!.state.active && !controller!!.state.recordingBusy }
                assertEquals(started.recordingId, controller!!.state.recordingId)
                await("Recording dot remained in the native SDK frame after Pause") {
                    (Evs.instance().screens().getTopmostScreen() as SessionHudScreen).appliedFrame?.marks?.none { it is HudSessionDot } == true
                }
            } finally {
                scenario.onActivity { it.controller.stop() }
                await("Recording cleanup did not finish") { !controller!!.state.recordingBusy }
            }
        }
    }
}
