package org.aerovision.maverick

import UIKit.app.Screen
import UIKit.app.data.Align
import UIKit.app.data.EvsColor
import UIKit.app.resources.Font
import UIKit.widgets.Text
import android.app.Activity
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HudTest {
    @Test
    fun blinkMessage() {
        MaverickSession("hud").use { glasses ->
            glasses.connect()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            var preview: Activity? = null
            val text = Text()
            val screen = object : Screen() {
                override fun onCreate() {
                    text.setText("MAVERICK OK")
                        .setResource(Font.StockFont.Large)
                        .setTextAlign(Align.center)
                    text.setXY(getWidth() / 2, getHeight() / 2)
                    text.setForegroundColor(EvsColor.Green.rgba)
                    add(text)
                }
            }
            try {
                preview = instrumentation.startActivitySync(
                    Intent(instrumentation.targetContext, HudPreviewActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                instrumentation.waitForIdleSync()
                glasses.log("PREVIEW_START source=sdk_commands target=pi")
                glasses.onMain {
                    glasses.app.screens().addScreen(screen)
                    glasses.app.display().turnDisplayOn()
                    glasses.log("HUD_START message=MAVERICK_OK duration_s=16")
                }
                repeat(16) { second ->
                    val visible = second % 2 == 0
                    glasses.onMain { text.setVisibility(visible) }
                    glasses.log("HUD second=$second visible=$visible")
                    Thread.sleep(1000)
                    glasses.checkReady()
                }
            } catch (error: Throwable) {
                glasses.log("FAIL test=hud reason=${error.message}")
                throw error
            } finally {
                glasses.onMain {
                    text.setVisibility(false)
                    glasses.app.screens().removeScreen(screen)
                    glasses.app.display().turnDisplayOff()
                    preview?.finish()
                    glasses.log("HUD_STOP")
                }
                instrumentation.waitForIdleSync()
            }
            glasses.log("PASS test=hud writes_completed=true manual_validation=pending")
        }
    }
}
