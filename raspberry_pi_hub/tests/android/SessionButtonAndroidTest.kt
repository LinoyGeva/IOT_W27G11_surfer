package org.aerovision.hub

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in actual app-domain GPIO read. No injected button/session/telemetry event. */
@RunWith(AndroidJUnit4::class)
class SessionButtonAndroidTest {
    @Test fun readsProvisionedPullUpInputInActualAndroidAppDomain() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("gpioButtonCheck") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = SysfsSessionButton()
        try {
            input.open(PhysicalControlsConfig(buttonBcm = BuildConfig.PHYSICAL_BUTTON_BCM))
            val high = input.buttonHigh()
            assertTrue("Leave button released for this check", high)
            File(context.filesDir, "session-button-check.json").writeText(JSONObject()
                .put("input_mode", "real GPIO; released physical button")
                .put("bcm", BuildConfig.PHYSICAL_BUTTON_BCM).put("released_high", high)
                .put("uid", android.os.Process.myUid()).toString(2))
        } finally { input.close() }
    }
}
