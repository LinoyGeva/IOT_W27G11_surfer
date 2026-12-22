package org.aerovision.hub

import android.content.Intent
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
                    val snapshot = HudPreviewView(activity).apply {
                        this.frame = frame
                        measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
                        layout(0, 0, 640, 400)
                    }
                    val bitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
                    snapshot.draw(Canvas(bitmap))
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

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
