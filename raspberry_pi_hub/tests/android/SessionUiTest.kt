package org.aerovision.hub

import UIKit.app.data.TouchDirection
import UIKit.app.resources.Font
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.SystemClock
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Switch
import android.widget.Spinner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.everysight.evskit.android.Evs
import org.aerovision.hub.maverick.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun softwareUiIntent() = Intent(instrumentation.targetContext, SessionActivity::class.java)
        .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_GLASSES, false)
        .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
        .putExtra(SessionActivity.EXTRA_AUTO_GENERATE_MOCK, false)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @Before fun grantGlassesPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, it) }
    }

    @Test fun sessionControlsSdkTouchMappingAndSimulationStaySynchronized() {
        val activity = instrumentation.startActivitySync(softwareUiIntent()) as SessionActivity
        try {
            main { activity.controller.setSimulatorEnabled(true); click(activity, "Start Session") }
            awaitRecording(activity, true)
            val initial = activity.controller.state
            main {
                val screen = Evs.instance().screens().getTopmostScreen() as SessionHudScreen
                assertNotNull(initial.recordingId)
                assertTrue(screen.latestFrame!!.marks.any { it is HudSessionDot })
                repeat(MetricsPage.entries.size) { index ->
                    screen.onTouch(if (index % 2 == 0) TouchDirection.forward else TouchDirection.backward)
                    assertEquals(initial.recordingId, activity.controller.state.recordingId)
                    assertEquals(initial.startedAtMillis, activity.controller.state.startedAtMillis)
                }
                activity.controller.setSimulatorEnabled(false)
                assertTrue(activity.controller.state.simulatorEnabled)
                assertTrue(activity.controller.state.active)
                activity.runtime.scenario = SimulationScenario.WIDE
                activity.controller.acceptMock(activity.runtime.simulator.sample(0, SimulationScenario.WIDE))
            }
            screenshot("synthetic-recording-wide")
            Thread.sleep(SessionController.TAP_DEBOUNCE_MILLIS + 20)
            main { (Evs.instance().screens().getTopmostScreen() as SessionHudScreen).onTouch(TouchDirection.tap) }
            awaitRecording(activity, false)
            main {
                assertEquals(initial.recordingId, activity.controller.state.recordingId)
                assertTrue(HudScene.frame(activity.controller.state).marks.none { it is HudSessionDot })
            }
            main { activity.controller.start(SystemClock.elapsedRealtime()) }
            awaitRecording(activity, true)
            main {
                assertEquals(initial.recordingId, activity.controller.state.recordingId)
                click(activity, "End session")
                activity.endDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            awaitRecording(activity, false)
            main {
                assertNull(activity.controller.state.recordingId)
                activity.controller.setSimulatorEnabled(false)
                assertFalse(activity.controller.state.simulatorEnabled)
            }
            screenshot("recording-stopped-locally")
        } finally {
            main { activity.controller.stop() }
            awaitRecording(activity, false)
            main { activity.finish() }
        }
    }

    @Test fun stockFontLabelsFitAtNativeResolution() {
        val font = Font(Font.StockFont.Small)
        assertTrue(font.loadResource())
        SpeedUnit.entries.forEach { unit ->
            var state = SessionUiState(speedUnit = unit)
            val states = mutableListOf(state, state.copy(simulatorEnabled = false))
            state = state.copy(active = true)
            MetricsPage.entries.forEach { states += state.copy(page = it) }
            states += state.copy(endRequestedAtMillis = 0)
            states.forEach { ui ->
                HudScene.frame(ui).marks.filterIsInstance<HudCaption>().forEach { caption ->
                    val half = font.getMeasuredContentWidth(caption.value) / 2
                    assertTrue("left edge $caption", caption.centerX - half >= 20)
                    assertTrue("right edge $caption", caption.centerX + half <= 620)
                    assertTrue("bottom edge $caption", caption.top + font.getMeasuredContentHeight(caption.value) <= 396)
                    assertEquals("Unsupported stock glyph: $caption", caption.value, font.trimUncovered(caption.value))
                }
            }
        }
    }

    @Test fun courseHeadingPageAndSourceBadgesShareTheSameScene() {
        // Synthetic adapter snapshots. Both automatic Bluetooth paths are disabled.
        ActivityScenario.launch<SessionActivity>(softwareUiIntent()).use { scenario ->
            fun show(metrics: UiMetrics) = scenario.onActivity { activity ->
                activity.controller.acceptMock(metrics)
                if (activity.controller.state.sensors.atlas) {
                    repeat(MetricsPage.entries.size) {
                        if (activity.controller.state.page != MetricsPage.COURSE_HEADING_OFFSET) activity.controller.nextPage()
                    }
                    assertEquals(activity.controller.state.toString(), MetricsPage.COURSE_HEADING_OFFSET, activity.controller.state.page)
                }
                val frame = HudScene.frame(activity.controller.state)
                val screen = Evs.instance().screens().getTopmostScreen() as SessionHudScreen
                assertEquals(frame, screen.latestFrame)
                assertEquals(frame, descendants(activity.window.decorView).filterIsInstance<HudPreviewView>().single().frame)
            }
            scenario.onActivity { activity ->
                activity.controller.setSimulatorEnabled(true)
                activity.controller.start(SystemClock.elapsedRealtime())
            }
            awaitScenario(scenario, true)
            val metrics = UiMetrics(72.0, 5.0, 10.0, -5.0, 3.0, 355.0)
            show(metrics)
            scenario.onActivity {
                assertTrue(HudScene.frame(it.controller.state).description.contains("Course–Heading Offset 10.0 degrees right"))
                assertEquals(SensorAvailability(true, true), it.controller.state.sensors)
            }
            screenshot("synthetic-course-heading-wrap-right")
            show(metrics.copy(heartRateBpm = null))
            scenario.onActivity { assertEquals(SensorAvailability(false, true), it.controller.state.sensors) }
            screenshot("synthetic-course-heading-atlas-only")
            show(UiMetrics(heartRateBpm = 72.0))
            scenario.onActivity {
                assertEquals(SensorAvailability(true, false), it.controller.state.sensors)
                assertNull(it.controller.state.metrics.courseHeadingOffset())
            }
            screenshot("synthetic-course-heading-hr-only")
            show(metrics.copy(courseDegrees = 355.0, headingDegrees = 5.0))
            screenshot("synthetic-course-heading-wrap-left")
            show(metrics.copy(courseDegrees = 0.0, headingDegrees = 180.0))
            screenshot("synthetic-course-heading-opposite")
            show(metrics.copy(courseDegrees = 5.0, headingDegrees = 5.0))
            screenshot("synthetic-course-heading-zero")
            scenario.onActivity { it.controller.stop() }
            awaitScenario(scenario, false)
        }
    }

    @Test fun activityRecreationPreservesActiveSessionAndPage() {
        ActivityScenario.launch<SessionActivity>(softwareUiIntent()).use { scenario ->
            var before: SessionUiState? = null
            scenario.onActivity { activity ->
                activity.controller.setSimulatorEnabled(true)
                activity.controller.start(SystemClock.elapsedRealtime())
            }
            awaitScenario(scenario, true)
            scenario.onActivity { activity ->
                activity.controller.nextPage()
                before = activity.controller.state
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals(before!!.recordingId, activity.controller.state.recordingId)
                assertEquals(before!!.startedAtMillis, activity.controller.state.startedAtMillis)
                assertEquals(before!!.page, activity.controller.state.page)
                assertEquals(before!!.simulatorEnabled, activity.controller.state.simulatorEnabled)
            }
            scenario.onActivity { it.controller.stop() }
            awaitScenario(scenario, false)
        }
    }

    @Test fun puEndDialogRequiresExplicitConfirmation() {
        ActivityScenario.launch<SessionActivity>(softwareUiIntent()).use { scenario ->
            scenario.onActivity { activity ->
                activity.controller.setSimulatorEnabled(true)
                click(activity, "Start Session")
            }
            awaitScenario(scenario, true)
            scenario.onActivity { activity ->
                activity.onBackPressedDispatcher.onBackPressed()
                assertTrue(activity.controller.state.active)
            }
            scenario.onActivity { it.endDialog!!.getButton(AlertDialog.BUTTON_NEGATIVE).performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertTrue(activity.controller.state.active)
                assertNull(activity.controller.state.endRequestedAtMillis)
                activity.onBackPressedDispatcher.onBackPressed()
            }
            scenario.onActivity { it.endDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            awaitScenario(scenario, false)
            scenario.onActivity { activity ->
                assertFalse(activity.controller.state.active)
                assertEquals(MetricsPage.HEART_RATE, activity.controller.state.page)
            }
        }
    }

    private fun awaitRecording(activity: SessionActivity, active: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < deadline) {
            main { ready = !activity.controller.state.recordingBusy && activity.controller.state.active == active }
            if (!ready) Thread.sleep(20)
        }
        assertTrue("Recording did not settle: ${activity.controller.state}", ready)
    }
    private fun awaitScenario(scenario: ActivityScenario<SessionActivity>, active: Boolean) {
        var activity: SessionActivity? = null
        scenario.onActivity { activity = it }
        awaitRecording(activity!!, active)
    }

    private fun click(activity: Activity, text: String) {
        descendants(activity.window.decorView).filterIsInstance<Button>().single { it.text == text }.performClick()
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun screenshot(name: String) {
        UiEvidence.screenshot(name)
    }
}
