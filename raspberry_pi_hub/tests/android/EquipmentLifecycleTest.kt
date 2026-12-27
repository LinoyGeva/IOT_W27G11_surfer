package org.aerovision.hub

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.everysight.evskit.android.Evs
import org.aerovision.hub.maverick.HudScene
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Native SDK ownership only. No radio discovery, recording, sensor samples or account mutation. */
@RunWith(AndroidJUnit4::class)
class EquipmentLifecycleTest {
    @Test fun closingOrRecreatingThePiScreenDoesNotReplaceTheSharedHudOwner() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val hub = instrumentation.targetContext.applicationContext as HubApplication
        val intent = Intent(hub, SessionActivity::class.java)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_GLASSES, false)
            .putExtra(SessionActivity.EXTRA_AUTO_CONNECT_SENSORS, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<SessionActivity>(intent).use { scenario ->
            val owner = hub.equipment.glasses
            val screen = owner.screen
            scenario.recreate()
            scenario.onActivity { activity ->
                assertSame(owner, hub.equipment.glasses)
                assertSame(screen, Evs.instance().screens().getTopmostScreen())
                assertFalse(activity.controller.state.hasSession)
            }
        }
        instrumentation.runOnMainSync {
            hub.controller.updateWifi(WifiStatus.CONNECTED)
            assertEquals(HudScene.frame(hub.controller.state), hub.equipment.glasses.screen.latestFrame)
            assertSame(hub.equipment.glasses.screen, Evs.instance().screens().getTopmostScreen())
            assertFalse(hub.controller.state.hasSession)
        }
    }
}
