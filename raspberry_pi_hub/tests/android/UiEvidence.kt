package org.aerovision.hub

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream

/** Synthetic screenshots, retained outside the app only during instrumentation tests. */
object UiEvidence {
    fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        Thread.sleep(350) // Wait for Choreographer and the asynchronous SDK preview.
        val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: error("No screenshot")
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "session-ui-evidence").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
        fun shell(command: String) {
            instrumentation.uiAutomation.executeShellCommand(command).use {
                FileInputStream(it.fileDescriptor).use { stream -> stream.readBytes() }
            }
        }
        // Gradle uninstalls the test app, so retain evidence in a private test directory on the Pi.
        shell("mkdir -p /data/local/tmp/aerovision-session-ui")
        shell("cp ${directory.absolutePath}/$name.png /data/local/tmp/aerovision-session-ui/$name.png")
    }
}
