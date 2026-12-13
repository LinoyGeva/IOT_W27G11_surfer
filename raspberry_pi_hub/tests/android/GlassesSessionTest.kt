package org.aerovision.hub

import UIKit.app.data.TouchDirection
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.everysight.evskit.android.Evs
import org.aerovision.hub.maverick.SessionHudScreen
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in BLE/display check. Metrics remain synthetic; no sensor acquisition or optical claims. */
@RunWith(AndroidJUnit4::class)
class GlassesSessionTest {
    @Test fun configuredAppearanceAndLiveBatteryReachNativeDisplay() {
        assumeTrue("Requires powered glasses nearby",
            InstrumentationRegistry.getArguments().getString("glasses") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 31) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT).forEach {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it)
            }
        }
        val activity = instrumentation.startActivitySync(Intent(context, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SessionActivity
        try {
            val deadline = SystemClock.elapsedRealtime() + 45_000
            var ready = false
            while (!ready && SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync { ready = Evs.instance().isReady() }
                if (!ready) Thread.sleep(100)
            }
            assertTrue("Authentication timed out", ready)
            Thread.sleep(1_000)
            instrumentation.runOnMainSync {
                val sdk = Evs.instance()
                assertEquals(BuildConfig.HUD_BRIGHTNESS, sdk.display().getBrightness().toInt())
                assertEquals(sdk.glasses().batteryPercentage(), activity.controller.state.glassesBattery.percentage)
                assertEquals(sdk.glasses().isChargerConnected(), activity.controller.state.glassesBattery.charging)
                activity.controller.setSimulatorEnabled(true)
                activity.controller.start(SystemClock.elapsedRealtime())
                val screen = sdk.screens().getTopmostScreen() as SessionHudScreen
                assertEquals(org.aerovision.hub.maverick.HudScene.frame(activity.controller.state), screen.latestFrame)
                assertTrue(screen.wasCreated())
                assertEquals(640f, screen.getWidth())
                assertEquals(400f, screen.getHeight())
                android.util.Log.i("AeroVisionStatusTest", "color=${BuildConfig.HUD_COLOR}; brightness=${sdk.display().getBrightness()}; battery=${activity.controller.state.glassesBattery}")
            }
            awaitRecording(activity, true)
            UiEvidence.screenshot("glasses-configured-appearance-live-battery")
        } finally {
            instrumentation.runOnMainSync { activity.controller.stop() }
            awaitRecording(activity, false)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun connectedGlassesRenderAllPagesAndRemainReady() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Use -Pandroid.testInstrumentationRunnerArguments.glasses=true with powered glasses nearby",
            InstrumentationRegistry.getArguments().getString("glasses") == "true")
        val context = instrumentation.targetContext
        val permissions = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
        val activity = instrumentation.startActivitySync(Intent(context, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SessionActivity
        try {
            val deadline = SystemClock.elapsedRealtime() + 60_000
            var ready = false
            while (!ready && SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync { ready = Evs.instance().isReady() }
                if (!ready) Thread.sleep(100)
            }
            assertTrue("Authentication timed out", ready)
            instrumentation.runOnMainSync {
                // This test injects SDK callbacks; wearer gestures must not alter its timed fixtures.
                Evs.instance().sensors().enableTouch(false)
                activity.controller.setSimulatorEnabled(true)
                activity.runtime.scenario = SimulationScenario.WIDE
                activity.controller.start(SystemClock.elapsedRealtime())
                activity.controller.acceptMock(activity.runtime.simulator.sample(0, SimulationScenario.WIDE))
            }
            awaitRecording(activity, true)
            val session = activity.controller.state
            repeat(MetricsPage.entries.size) {
                Thread.sleep(1_500)
                UiEvidence.screenshot("glasses-wide-${it + 1}")
                instrumentation.runOnMainSync {
                    assertTrue(Evs.instance().isReady())
                    assertEquals(session.sessionNumber, activity.controller.state.sessionNumber)
                    val screen = Evs.instance().screens().getTopmostScreen() as SessionHudScreen
                    assertEquals(640f, screen.getWidth())
                    assertEquals(400f, screen.getHeight())
                    screen.onTouch(TouchDirection.forward)
                }
            }
            val heelDirections = mutableSetOf<AttitudeDirection>()
            val trimDirections = mutableSetOf<AttitudeDirection>()
            instrumentation.runOnMainSync {
                activity.runtime.scenario = SimulationScenario.SAILING
                repeat(2) { activity.controller.nextPage() }
                assertEquals(MetricsPage.SPEED_HEEL_TRIM, activity.controller.state.page)
            }
            repeat(5) { index ->
                Thread.sleep(3_000)
                instrumentation.runOnMainSync {
                    val metrics = activity.controller.state.metrics
                    metrics.heelDisplay().direction?.let { heelDirections += it }
                    metrics.trimDisplay().direction?.let { trimDirections += it }
                    assertTrue(Evs.instance().isReady())
                }
                UiEvidence.screenshot("glasses-arrow-change-${index + 1}")
            }
            assertEquals(setOf(AttitudeDirection.LEFT, AttitudeDirection.RIGHT), heelDirections)
            assertEquals(setOf(AttitudeDirection.DOWN, AttitudeDirection.UP), trimDirections)
            instrumentation.runOnMainSync { repeat(MetricsPage.entries.size - 2) { activity.controller.nextPage() } }
            instrumentation.runOnMainSync {
                activity.runtime.scenario = SimulationScenario.MISSING
                activity.controller.acceptMock(UiMetrics())
            }
            repeat(MetricsPage.entries.size) {
                UiEvidence.screenshot("glasses-missing-${it + 1}")
                instrumentation.runOnMainSync {
                    assertEquals(UiMetrics(), activity.controller.state.metrics)
                    (Evs.instance().screens().getTopmostScreen() as SessionHudScreen).onTouch(TouchDirection.forward)
                }
            }
            instrumentation.runOnMainSync {
                assertEquals(session.recordingId, activity.controller.state.recordingId)
                val screen = Evs.instance().screens().getTopmostScreen() as SessionHudScreen
                screen.onTouch(TouchDirection.tap)
                assertTrue(Evs.instance().isReady())
            }
        } finally {
            instrumentation.runOnMainSync { activity.controller.stop() }
            awaitRecording(activity, false)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
    private fun awaitRecording(activity: SessionActivity, active: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val deadline = SystemClock.elapsedRealtime() + 5_000
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync { ready = !activity.controller.state.recordingBusy && activity.controller.state.active == active }
            if (!ready) Thread.sleep(20)
        }
        assertTrue("Recording did not settle: ${activity.controller.state}", ready)
    }
}
