package org.aerovision.hub

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.aerovision.hub.maverick.*

@RunWith(AndroidJUnit4::class)
class HudAppearanceUiTest {
    @Test fun everyPresetRecolorsPreviewWhileKeepingThePageAndRedDot() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(instrumentation.targetContext, HudAppearanceActivity::class.java)
            .putExtra(HudAppearanceActivity.EXTRA_AUTO_CONNECT_GLASSES, false)
        ActivityScenario.launch<HudAppearanceActivity>(intent).use { scenario ->
            lateinit var initialFrame: org.aerovision.hub.maverick.HudFrame
            scenario.onActivity { initialFrame = it.fixedFrame }
            repeat(8) { index ->
                scenario.onActivity { activity ->
                    val preset = activity.runtime.presets[index]
                    val screen = activity.display!!.screen
                    assertEquals(index, activity.runtime.index)
                    assertEquals(initialFrame, screen.latestFrame)
                    val preview = descendants(activity.window.decorView).filterIsInstance<HudPreviewView>().single()
                    assertEquals(preset.argb, preview.contentColor)
                    assertEquals(initialFrame, preview.frame)
                    assertTrue(initialFrame.marks.filterIsInstance<HudStroke>().any { it.thickness >= 8 })
                    // The SDK creates native widgets only after READY; inspect the offline renderer here.
                    val snapshot = HudPreviewView(activity).apply {
                        contentColor = preview.contentColor
                        frame = preview.frame
                        measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
                        layout(0, 0, 640, 400)
                    }
                    val bitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
                    snapshot.draw(Canvas(bitmap))
                    assertEquals(Color.RED, bitmap.getPixel(600, 24))
                    val pixels = IntArray(640 * 400)
                    bitmap.getPixels(pixels, 0, 640, 0, 0, 640, 400)
                    assertTrue(pixels.count { it == preset.argb } > 1_000)
                    bitmap.recycle()
                }
                if (index == 0 || index == 2 || index == 5) UiEvidence.screenshot("appearance-${index + 1}")
                scenario.onActivity { activity ->
                    descendants(activity.window.decorView).filterIsInstance<Button>()
                        .single { it.text == "Next preset" }.performClick()
                }
            }
            scenario.onActivity { assertEquals(0, it.runtime.index) }
            scenario.recreate()
            scenario.onActivity {
                assertEquals(initialFrame, it.fixedFrame)
                assertEquals(0, it.runtime.index)
            }
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
