package org.aerovision.hub

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.everysight.evskit.android.Evs
import org.aerovision.hub.maverick.HudScene
import org.aerovision.hub.maverick.SessionHudScreen
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in real HR + Atlas + Maverick check; addresses are operator-supplied, never guessed. */
@RunWith(AndroidJUnit4::class)
class LiveIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 90_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            main { done = condition() }
            if (done) return
            Thread.sleep(100)
        }
        fail(message)
    }

    @Test fun bothLiveSensorsReachEveryGlassesPageAndSurviveRecreationAndModeChanges() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Use live=true with explicit hrAddress and atlasAddress", args.getString("live") == "true")
        require(BuildConfig.RECORDING_OWNER_ID.isNotEmpty()) { "Rebuild with -PrecordingOwnerId=SURFER_UUID before the live recording test" }
        val hr = args.getString("hrAddress") ?: error("hrAddress required")
        val atlas = args.getString("atlasAddress") ?: error("atlasAddress required")
        require(BluetoothAdapter.checkBluetoothAddress(hr) && BluetoothAdapter.checkBluetoothAddress(atlas) && hr != atlas)
        val requireGlasses = args.getString("glasses") != "false"
        val isolationOnly = args.getString("sourceIsolation") == "only"
        val context = instrumentation.targetContext
        LiveSensorService.requiredBluetoothPermissions().forEach {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it)
        }
        val selection = SensorSelection(context)
        selection.select(SensorKind.HR, hr)
        selection.select(SensorKind.ATLAS, atlas)
        var activity: SessionActivity? = null
        val intent = Intent(context, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_GLASSES, requireGlasses)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<SessionActivity>(intent).use { scenario ->
            scenario.onActivity {
                activity = it
                it.controller.setSimulatorEnabled(false)
                it.controller.start(SystemClock.elapsedRealtime())
            }
            fun fullyLive(): Boolean {
                val state = activity!!.controller.state
                val metrics = state.metrics
                return !state.simulatorEnabled && metrics.heartRateBpm != null && metrics.courseDegrees != null &&
                    metrics.speedMetresPerSecond != null && metrics.heelDegrees != null && metrics.trimDegrees != null && metrics.headingDegrees != null &&
                    (!requireGlasses || Evs.instance().isReady())
            }
            await("Both sensors/glasses did not become live; inspect AeroVisionLive log", ::fullyLive)
            var session = 0
            main {
                while (activity!!.controller.state.page != MetricsPage.HEART_RATE) activity!!.controller.nextPage()
                session = activity!!.controller.state.sessionNumber
                if (requireGlasses) Evs.instance().sensors().enableTouch(false)
                Log.i("AeroVisionIntegration", "LIVE baseline glasses_required=$requireGlasses ${activity!!.controller.state}")
            }
            repeat(MetricsPage.entries.size) { index ->
                if (requireGlasses) await("Native widgets did not receive the live page") {
                    val screen = Evs.instance().screens().getTopmostScreen() as SessionHudScreen
                    val applied = screen.appliedFrame
                    applied != null && applied.marks.isNotEmpty() &&
                        applied.description.substringBefore("Glasses battery") == HudScene.frame(activity!!.controller.state).description.substringBefore("Glasses battery")
                }
                main {
                    assertTrue(fullyLive())
                    val screen = Evs.instance().screens().getTopmostScreen() as SessionHudScreen
                    if (requireGlasses) assertTrue(screen.wasCreated())
                    assertEquals(HudScene.frame(activity!!.controller.state), screen.latestFrame)
                    assertEquals(MetricsPage.entries[index], activity!!.controller.state.page)
                    Log.i("AeroVisionIntegration", "PAGE ${screen.latestFrame!!.description}")
                }
                Thread.sleep(500)
                UiEvidence.screenshot("integration-live-page-$index")
                main { activity!!.controller.nextPage() }
            }
            if (!isolationOnly) {
                scenario.recreate()
                scenario.onActivity { activity = it; assertEquals(session, it.controller.state.sessionNumber) }
                await("Live inputs/glasses did not recover after recreation", ::fullyLive)

                // Pause the Activity while leaving the foreground receiver and HUD running.
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                Thread.sleep(6_000)
                main {
                    assertTrue(fullyLive())
                    assertEquals(session, activity!!.controller.state.sessionNumber)
                    Log.i("AeroVisionIntegration", "BACKGROUND still live ${activity!!.controller.state.metrics}")
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            }

            if (args.getString("sourceIsolation") in listOf("true", "only")) {
                main { selection.clear(SensorKind.HR) }
                await("Atlas stopped when HR was deselected") {
                    val state = activity!!.controller.state
                    !state.sensors.heartRate && state.sensors.atlas && state.metrics.courseHeadingOffset() != null
                }
                Thread.sleep(6_000)
                main {
                    val state = activity!!.controller.state
                    assertEquals(SensorAvailability(false, true), state.sensors)
                    assertNotNull(state.metrics.courseHeadingOffset())
                    Log.i("AeroVisionIntegration", "ATLAS_ONLY ${state.metrics}")
                    selection.select(SensorKind.HR, hr)
                }
                await("HR did not return after selection", ::fullyLive)
                main { selection.clear(SensorKind.ATLAS) }
                await("HR stopped when Atlas was deselected") {
                    val state = activity!!.controller.state
                    state.sensors.heartRate && !state.sensors.atlas && state.metrics.headingDegrees == null
                }
                Thread.sleep(6_000)
                main {
                    val state = activity!!.controller.state
                    assertEquals(SensorAvailability(true, false), state.sensors)
                    assertNotNull(state.metrics.heartRateBpm)
                    assertNull(state.metrics.courseHeadingOffset())
                    Log.i("AeroVisionIntegration", "HR_ONLY ${state.metrics}")
                    selection.select(SensorKind.ATLAS, atlas)
                }
                await("Atlas did not return after selection", ::fullyLive)
            }

            if (!isolationOnly) {
                main {
                    val before = activity!!.controller.state
                    activity!!.controller.setSimulatorEnabled(true)
                    assertFalse(activity!!.controller.state.simulatorEnabled)
                    assertEquals(before.recordingId, activity!!.controller.state.recordingId)
                    activity!!.controller.acceptMock(UiMetrics())
                }
                Thread.sleep(1_000)
                main {
                    assertFalse(activity!!.controller.state.simulatorEnabled)
                    activity!!.controller.setSimulatorEnabled(false)
                }
                await("Live sources did not reconnect after leaving mock mode", ::fullyLive)
                if (args.getString("bluetoothRecovery") == "true") {
                    try {
                        instrumentation.uiAutomation.executeShellCommand("svc bluetooth disable").close()
                        await("Lost sources left live values visible") { activity!!.controller.state.metrics == UiMetrics() }
                        main { Log.i("AeroVisionIntegration", "BLUETOOTH_OFF all values unavailable") }
                    } finally {
                        instrumentation.uiAutomation.executeShellCommand("svc bluetooth enable").close()
                    }
                    await("Sensors/glasses did not recover after Bluetooth restoration", ::fullyLive)
                    main { Log.i("AeroVisionIntegration", "BLUETOOTH_RESTORED ${activity!!.controller.state.metrics}") }
                }
            }
            main {
                val controller = activity!!.controller
                Log.i("AeroVisionIntegration", "RECOVERED ${controller.state.metrics}")
                controller.requestEnd(SystemClock.elapsedRealtime())
                controller.confirmEnd(SystemClock.elapsedRealtime())
            }
            await("Recording stop did not commit") { !activity!!.controller.state.active && !activity!!.controller.state.recordingBusy }
            Thread.sleep(1_000)
            main { assertEquals(UiMetrics(), activity!!.controller.state.metrics) }
        }
    }
}
