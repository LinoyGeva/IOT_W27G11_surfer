package org.aerovision.hub

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Read-only GPIO metadata in the actual application UID/SELinux domain; no root request. */
@RunWith(AndroidJUnit4::class)
class PhysicalHardwareProbeTest {
    @Test fun recordNativeAppPermissionsAndGpioLineMetadataWithoutChangingPins() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("physicalProbe") == "true")
        val report = NativePhysicalProbe.inspect()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "physical-hardware-probe.txt").writeText(report)
        Log.i("AeroVisionPhysicalProbe", report)
        assertTrue(report, report.contains("RESULT=READ_ONLY"))
        assertTrue(report, report.contains("uid="))
    }
}
