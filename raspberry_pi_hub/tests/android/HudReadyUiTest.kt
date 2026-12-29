package org.aerovision.hub

import android.content.Intent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.aerovision.hub.maverick.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic readiness fixtures only. Never starts a recording or writes sample/queue records. */
@RunWith(AndroidJUnit4::class)
class HudReadyUiTest {
    @Test fun readyBarMatchesBothFramesAndWifiUsesTheSensorPalette() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_GLASSES, false)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
        ActivityScenario.launch<SessionActivity>(intent).use { scenario ->
            WifiStatus.entries.forEach { wifi ->
                scenario.onActivity { activity ->
                    val controller = activity.controller
                    assertFalse(controller.state.hasSession)
                    controller.updateGlassesBattery(GlassesBattery(10))
                    controller.updateWifi(wifi)
                    val frame = HudScene.frame(controller.state)
                    val preview = descendants(activity.window.decorView).filterIsInstance<HudPreviewView>().single()
                    assertEquals(frame, preview.frame)
                    val screen = com.everysight.evskit.android.Evs.instance().screens().getTopmostScreen() as SessionHudScreen
                    assertEquals(frame, screen.latestFrame)
                    assertTrue(frame.marks.containsAll(HudScene.statusMarks(controller.state)))
                    assertTrue(frame.marks.none { it is HudSessionDot })
                    assertTrue(frame.description.contains(wifi.description))
                    val bitmap = snapshot(activity, frame)
                    val sensorColor = HudScene.sensorMarks(SensorAvailability(heartRate = wifi == WifiStatus.CONNECTED))
                        .filterIsInstance<HudStroke>().first().colorArgb!!
                    val crossColor = HudScene.sensorMarks(SensorAvailability()).filterIsInstance<HudStroke>().last().colorArgb!!
                    assertEquals(sensorColor, bitmap.getPixel(392, 12)) // Wi-Fi band.
                    assertEquals(sensorColor, bitmap.getPixel(392, 35)) // Wi-Fi dot.
                    assertEquals(if (wifi == WifiStatus.DISCONNECTED) crossColor else Color.BLACK,
                        bitmap.getPixel(392, 24)) // Diagonal offline slash.
                    assertEquals(Color.RED, bitmap.getPixel(582, 24)) // Low glasses battery.
                    assertEquals(Color.BLACK, bitmap.getPixel(600, 24)) // Recording stays OFF.
                    bitmap.recycle()
                }
                UiEvidence.screenshot("synthetic-ready-wifi-${wifi.name.lowercase()}")
            }
        }
    }

    @Test fun sessionIconsAreDistinctAndRoutineStateLabelsAreAbsent() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val ready = SessionUiState(simulatorEnabled = false, page = MetricsPage.BLANK)
            val recording = ready.copy(active = true, recordingId = "synthetic-display-only", startedAtMillis = 1)
            val paused = recording.copy(active = false)
            listOf(ready, recording, paused).forEach { state ->
                val frame = HudScene.frame(state)
                assertTrue(frame.marks.none { it is HudCaption })
                val bitmap = snapshot(instrumentation.targetContext, frame)
                try {
                    when (state) {
                        ready -> {
                            assertEquals(Color.BLACK, bitmap.getPixel(600, 24))
                            assertEquals((HudScene.sessionMarks(state).single() as HudRing).colorArgb,
                                bitmap.getPixel(606, 24)) // Inside the stroke, away from its anti-aliased edge.
                        }
                        recording -> assertEquals(Color.RED, bitmap.getPixel(600, 24))
                        paused -> {
                            assertEquals(BatteryTone.ORANGE.argb, bitmap.getPixel(596, 24))
                            assertEquals(BatteryTone.ORANGE.argb, bitmap.getPixel(604, 24))
                            assertEquals(Color.BLACK, bitmap.getPixel(600, 24))
                        }
                        else -> error("Unexpected display fixture")
                    }
                } finally { bitmap.recycle() }
            }
        }
    }

    private fun snapshot(context: Context, frame: HudFrame): Bitmap {
        val preview = HudPreviewView(context).apply {
            this.frame = frame
            measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
            layout(0, 0, 640, 400)
        }
        return Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888).also { preview.draw(Canvas(it)) }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
