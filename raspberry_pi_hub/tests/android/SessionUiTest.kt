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
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @Before fun grantGlassesPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, it) }
    }

    @Test fun sessionControlsSdkTouchMappingAndSimulationStaySynchronized() {
        val activity = instrumentation.startActivitySync(softwareUiIntent()) as SessionActivity
        try {
            main {
                assertFalse(activity.controller.state.active)
                activity.controller.setSimulatorEnabled(true)
                click(activity, "Start Session")
                assertTrue(activity.controller.state.active)
                assertEquals(MetricsPage.HEART_RATE, activity.controller.state.page)
            }
            screenshot("heart-rate")
            val initial = activity.controller.state
            // Inject actual SDK enums through the production Screen.onTouch override.
            lateinit var sdkScreen: SessionHudScreen
            main {
                sdkScreen = Evs.instance().screens().getTopmostScreen() as SessionHudScreen
                assertEquals(HudScene.frame(activity.controller.state), sdkScreen.latestFrame)
                click(activity, "Next page")
                assertEquals(MetricsPage.COURSE_SPEED, activity.controller.state.page)
                sdkScreen.onTouch(TouchDirection.tap)
                assertEquals(MetricsPage.COURSE_SPEED, activity.controller.state.page)
                sdkScreen.onTouch(TouchDirection.forward)
                assertEquals(MetricsPage.SPEED_HEEL_TRIM, activity.controller.state.page)
                sdkScreen.onTouch(TouchDirection.backward)
                assertEquals(MetricsPage.COURSE_HEADING_OFFSET, activity.controller.state.page)
                sdkScreen.onTouch(TouchDirection.forward)
                assertEquals(MetricsPage.BLANK, activity.controller.state.page)
                assertEquals(HudScene.statusMarks(activity.controller.state), sdkScreen.latestFrame!!.marks)
                sdkScreen.onTouch(TouchDirection.forward)
                assertEquals(MetricsPage.HEART_RATE, activity.controller.state.page)
                assertEquals(initial.sessionNumber, activity.controller.state.sessionNumber)
                assertEquals(initial.startedAtMillis, activity.controller.state.startedAtMillis)
                activity.onBackPressedDispatcher.onBackPressed()
                assertTrue(activity.controller.state.active)
                assertNotNull(activity.controller.state.endRequestedAtMillis)
                activity.controller.cancelEnd()
                descendants(activity.window.decorView).filterIsInstance<Switch>().single().isChecked = true
                descendants(activity.window.decorView).filterIsInstance<Spinner>().single().setSelection(1)
                activity.runtime.scenario = SimulationScenario.WIDE
                activity.controller.acceptMock(activity.runtime.simulator.sample(0, SimulationScenario.WIDE))
                assertEquals(HudScene.frame(activity.controller.state), sdkScreen.latestFrame)
            }
            screenshot("wide-heart-rate")
            main { click(activity, "Next page") }
            screenshot("wide-course-speed")
            main { click(activity, "Next page") }
            screenshot("wide-speed-heel-trim")
            main { click(activity, "Next page") }
            screenshot("wide-course-heading-offset")
            main { click(activity, "Next page") }
            screenshot("blank-active-session")
            main {
                assertEquals(MetricsPage.BLANK, activity.controller.state.page)
                assertTrue(activity.controller.state.active)
                assertEquals(initial.sessionNumber, activity.controller.state.sessionNumber)
                assertEquals(HudScene.statusMarks(activity.controller.state), sdkScreen.latestFrame!!.marks)
                repeat(3) { activity.controller.nextPage() }
                assertEquals(MetricsPage.SPEED_HEEL_TRIM, activity.controller.state.page)
                descendants(activity.window.decorView).filterIsInstance<Switch>().single().isChecked = false
                assertEquals(UiMetrics(), activity.controller.state.metrics)
                assertFalse(activity.controller.state.simulatorEnabled)
                assertEquals(HudScene.frame(activity.controller.state),
                    descendants(activity.window.decorView).filterIsInstance<HudPreviewView>().single().frame)
                assertEquals(HudScene.frame(activity.controller.state), sdkScreen.latestFrame)
            }
            Thread.sleep(1_200)
            main {
                assertEquals(UiMetrics(), activity.controller.state.metrics)
                val preview = descendants(activity.window.decorView).filterIsInstance<HudPreviewView>().single()
                assertFalse("Preview is stale: ${preview.frame.description}; state=${activity.controller.state}",
                    preview.frame.description.contains("Simulation"))
                assertEquals(MetricsPage.BLANK, activity.controller.state.page)
            }
            screenshot("missing-speed-heel-trim")
            main {
                click(activity, "End Session…")
                assertTrue(activity.controller.state.active)
            }
            screenshot("missing-and-end-confirmation")
            // Cancel and confirm with the same SDK paths used by real side input.
            main {
                sdkScreen.onTouch(TouchDirection.tap)
                assertTrue(activity.controller.state.active)
                assertNull(activity.controller.state.endRequestedAtMillis)
                sdkScreen.onTouch(TouchDirection.longTap)
                assertTrue(activity.controller.state.active)
                sdkScreen.onTouch(TouchDirection.forward)
                assertFalse(activity.controller.state.active)
                assertNull(activity.controller.state.startedAtMillis)
            }
            screenshot("ready-simulator-disabled")
        } finally { main { activity.finish() } }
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
                activity.controller.acceptLive(metrics, "Synthetic source fixture", activity.controller.state.inputGeneration)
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
                activity.controller.setSimulatorEnabled(false)
                activity.controller.start(SystemClock.elapsedRealtime())
                assertEquals(MetricsPage.BLANK, activity.controller.state.page)
            }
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
        }
    }

    @Test fun activityRecreationPreservesActiveSessionAndPage() {
        ActivityScenario.launch<SessionActivity>(softwareUiIntent()).use { scenario ->
            var before: SessionUiState? = null
            scenario.onActivity { activity ->
                activity.controller.start(SystemClock.elapsedRealtime())
                activity.controller.nextPage()
                activity.controller.setSimulatorEnabled(false)
                before = activity.controller.state
            }
            scenario.recreate()
            scenario.onActivity { activity -> assertEquals(before, activity.controller.state) }
        }
    }

    @Test fun puEndDialogRequiresExplicitConfirmation() {
        ActivityScenario.launch<SessionActivity>(softwareUiIntent()).use { scenario ->
            scenario.onActivity { activity ->
                click(activity, "Start Session")
                click(activity, "End Session…")
                assertTrue(activity.controller.state.active)
            }
            scenario.onActivity { it.endDialog!!.getButton(AlertDialog.BUTTON_NEGATIVE).performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertTrue(activity.controller.state.active)
                assertNull(activity.controller.state.endRequestedAtMillis)
                click(activity, "End Session…")
            }
            scenario.onActivity { it.endDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertFalse(activity.controller.state.active)
                assertEquals(MetricsPage.HEART_RATE, activity.controller.state.page)
            }
        }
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
