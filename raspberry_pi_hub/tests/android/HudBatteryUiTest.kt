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

/** Explicit synthetic battery fixtures; no real glasses connection or battery drain. */
@RunWith(AndroidJUnit4::class)
class HudBatteryUiTest {
    @Test fun batteryColorsFillAndChargeHintMatchTheSharedFrame() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_GLASSES, false)
        .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
        ActivityScenario.launch<SessionActivity>(intent).use { scenario ->
            scenario.onActivity { it.controller.setSimulatorEnabled(true); it.controller.start(1) }
            awaitSettled(scenario)
            listOf(GlassesBattery(100), GlassesBattery(35), GlassesBattery(20),
                GlassesBattery(10), GlassesBattery(10, true), GlassesBattery()).forEach { battery ->
                scenario.onActivity { activity ->
                    activity.controller.updateGlassesBattery(battery)
                    val frame = HudScene.frame(activity.controller.state)
                    val pu = descendants(activity.window.decorView).filterIsInstance<HudPreviewView>().single()
                    assertEquals(frame, pu.frame)
                    val sdkScreen = com.everysight.evskit.android.Evs.instance().screens().getTopmostScreen()
                    // Native widgets are created only at hardware READY; the cached frame is shared now.
                    assertEquals(frame, (sdkScreen as SessionHudScreen).latestFrame)
                    val snapshot = HudPreviewView(activity).apply {
                        this.frame = frame
                        measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
                        layout(0, 0, 640, 400)
                    }
                    val bitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
                    snapshot.draw(Canvas(bitmap))
                    assertEquals(Color.RED, bitmap.getPixel(600, 24))
                    assertEquals(battery.tone.argb, bitmap.getPixel(582, 24))
                    if (battery.percentage != null) {
                        assertEquals(battery.tone.argb, bitmap.getPixel(552, 24))
                        assertEquals(if (battery.percentage == 100) battery.tone.argb else Color.BLACK,
                            bitmap.getPixel(575, 24))
                    } else assertEquals(battery.tone.argb, bitmap.getPixel(563, 24))
                    assertEquals(if (battery.chargeRequired) Color.RED else Color.BLACK, bitmap.getPixel(532, 20))
                    bitmap.recycle()
                }
                UiEvidence.screenshot("synthetic-battery-${battery.percentage ?: "unknown"}-${battery.charging}")
            }
            scenario.onActivity { it.controller.stop() }
            awaitSettled(scenario)
        }
    }

    private fun awaitSettled(scenario: ActivityScenario<SessionActivity>) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
        var busy = true
        while (busy && android.os.SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { busy = it.controller.state.recordingBusy }
            if (busy) Thread.sleep(20)
        }
        assertFalse("Recording did not settle", busy)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
