package org.aerovision.vakarostest

import org.junit.Assert.*
import org.junit.Test

// Synthetic input; physical reception and value agreement are checked separately.
class ConnectionTest {
    @Test fun connection() {
        val setup = AtlasSetup()
        assertEquals(AtlasProtocol.MAIN, setup.nextSubscription)
        assertThrows(IllegalStateException::class.java) { setup.activate() }
        assertThrows(IllegalStateException::class.java) { setup.subscribed(AtlasProtocol.AUX) }
        setup.subscribed(AtlasProtocol.MAIN)
        assertEquals(AtlasProtocol.AUX, setup.nextSubscription)
        assertThrows(IllegalStateException::class.java) { setup.activate() }
        setup.subscribed(AtlasProtocol.AUX)
        setup.activate()
        assertTrue(setup.activationSent)
        assertArrayEquals(byteArrayOf(0x02, 0x09, 0x01), AtlasProtocol.activation())
        assertThrows(IllegalStateException::class.java) { setup.activate() }
        assertFalse(AtlasSetup().activationSent)
        val retries = AtlasRetries()
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L),
            List(5) { retries.nextDelayMs() })
        repeat(3) { assertNull(retries.nextDelayMs()) }
        assertEquals(5, retries.attempt)
        retries.reset()
        assertEquals(2_000L, retries.nextDelayMs())
    }
}
