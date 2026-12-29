package org.aerovision.buttontest

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ButtonLogicTest {
    private fun ButtonLogic.arm() { sample(true, 0); sample(true, 50) }
    @Test fun bounceDoesNotActAndShortWaitsForRelease() {
        val b = ButtonLogic(); b.arm()
        assertNull(b.sample(false, 100)); b.sample(true, 110); b.sample(false, 120)
        assertNull(b.sample(false, 170)); assertNull(b.sample(true, 300))
        b.sample(false, 310); b.sample(true, 320)
        assertNull(b.sample(true, 369)); assertEquals(Press.SHORT, b.sample(true, 370))
        assertNull(b.sample(true, 1000))
    }
    @Test fun heldLongActsAtThresholdOnceAndConsumesRelease() {
        val b = ButtonLogic(); b.arm(); b.sample(false, 100); b.sample(false, 150)
        assertNull(b.sample(false, 1599)); assertEquals(Press.LONG, b.sample(false, 1600))
        assertNull(b.sample(false, 9000)); b.sample(true, 9010); assertNull(b.sample(true, 9060))
    }
    @Test fun heldStartupResetAndBackwardTimeNeverManufacturePress() {
        val b = ButtonLogic(); b.sample(false, 0); assertNull(b.sample(false, 5000))
        b.sample(true, 5100); b.sample(true, 5150); b.sample(false, 5200); b.sample(false, 5250)
        b.reset(); b.sample(true, 5300); assertNull(b.sample(true, 5350))
        b.sample(false, 5400); b.sample(false, 5450); assertNull(b.sample(false, 1)); assertNull(b.sample(false, 6000))
    }
    @Test fun durationUsesFirstStableReleaseEdgeAndConfigurableThreshold() {
        val b = ButtonLogic(longMs = 1000); b.arm(); b.sample(false, 100); b.sample(false, 150)
        b.sample(true, 1099); assertEquals(Press.SHORT, b.sample(true, 1149))
        b.sample(false, 1200); b.sample(false, 1250); b.sample(true, 2200)
        assertEquals(Press.LONG, b.sample(true, 2250))
        assertThrows(IllegalArgumentException::class.java) { ButtonLogic(500, 100) }
    }
    @Test fun fixtureSessionFlowRetainsIdCounterAndOnlySavesOnSuccess() {
        var serial = 0; val s = DemoSession { "synthetic-${++serial}" }
        assertFalse(s.input(Press.LONG)); assertEquals(DemoState.IDLE, s.state)
        s.input(Press.SHORT); val id = s.sessionId; s.syntheticSample()
        s.input(Press.SHORT); s.syntheticSample(); assertEquals(1, s.samples)
        s.input(Press.SHORT); assertEquals(id, s.sessionId); s.syntheticSample(); assertEquals(2, s.samples)
        assertTrue(s.input(Press.LONG)); assertEquals(DemoState.SAVING, s.state)
        s.input(Press.SHORT); assertEquals(id, s.sessionId)
        s.saved(false); assertEquals(DemoState.PAUSED, s.state); assertEquals(2, s.samples)
        assertTrue(s.input(Press.LONG)); s.saved(true); assertEquals(DemoState.SAVED, s.state)
        assertFalse(s.input(Press.LONG)); assertEquals(DemoState.SAVED, s.state)
        s.input(Press.SHORT); assertNotEquals(id, s.sessionId); assertEquals(0, s.samples)
    }
    @Test fun perPinReaderUsesKernelBaseAndRefusesUnpreparedOrOutputPin() {
        val root = Files.createTempDirectory("synthetic-button").toFile()
        try {
            val chip = File(root,"gpiochip512").apply { mkdir() }
            File(chip,"label").writeText("pinctrl-bcm2711"); File(chip,"base").writeText("512")
            val pin = File(root,"gpio535").apply { mkdir() }; File(pin,"direction").writeText("in")
            val value = File(pin,"value").apply { writeText("1\n") }
            val markers = File(root,"markers").apply { mkdir() }
            File(markers,"23.ready").writeText("pinctrl-bcm2711:23:535:pull-up")
            val io = GpioInput(root,markers); io.open(23); assertTrue(io.high())
            value.writeText("0\n"); assertFalse(io.high()); value.writeText("x\n")
            assertThrows(IllegalStateException::class.java) { io.high() }; io.close()
            File(pin,"direction").writeText("out")
            assertThrows(IllegalStateException::class.java) { io.open(23) }
            assertFalse(File(root,"gpio529").exists()); assertFalse(File(root,"gpio530").exists())
        } finally { root.deleteRecursively() }
    }
}
