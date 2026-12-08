package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateProtocol
import org.aerovision.hub.vakaros_atlas.AtlasProtocol
import org.junit.Assert.*
import org.junit.Test

class BleSetupTest {
    private val atlasProfile = BleProfile(AtlasProtocol.SERVICE, listOf(AtlasProtocol.MAIN, AtlasProtocol.AUX),
        AtlasProtocol.COMMAND, AtlasProtocol.activation())

    @Test fun atlasRequiresBothAcknowledgementsBeforeOneActivationOnEveryConnection() {
        repeat(2) {
            val setup = BleSetup(atlasProfile)
            assertEquals(AtlasProtocol.MAIN, setup.nextSubscription)
            assertThrows(IllegalStateException::class.java) { setup.beginStreaming() }
            assertThrows(IllegalStateException::class.java) { setup.subscribed(AtlasProtocol.AUX) }
            setup.subscribed(AtlasProtocol.MAIN)
            assertThrows(IllegalStateException::class.java) { setup.beginStreaming() }
            setup.subscribed(AtlasProtocol.AUX)
            setup.beginStreaming()
            assertTrue(setup.streaming)
            assertThrows(IllegalStateException::class.java) { setup.beginStreaming() }
            assertThrows(IllegalStateException::class.java) { setup.subscribed(AtlasProtocol.MAIN) }
            assertArrayEquals(byteArrayOf(2, 9, 1), atlasProfile.activation)
        }
    }

    @Test fun heartRateHasOneSubscriptionAndNoActivationCommand() {
        val profile = BleProfile(HeartRateProtocol.SERVICE, listOf(HeartRateProtocol.MEASUREMENT))
        val setup = BleSetup(profile)
        assertFalse(setup.streaming)
        setup.subscribed(HeartRateProtocol.MEASUREMENT)
        setup.beginStreaming()
        assertTrue(setup.streaming)
        assertNull(profile.command)
    }
}
