package org.aerovision.hub

import org.junit.Assert.*
import org.junit.Test

/** Synthetic outputs: proves failure isolation and live-state mapping, not electrical timing. */
class StatusPixelsTest {
    private class Output : StatusPixelOutput {
        val frames = mutableListOf<List<PixelColor>>()
        var closes = 0
        var failOpen = false
        var failWrite = false
        override fun open(config: PhysicalControlsConfig) { check(!failOpen) }
        override fun pixels(colors: List<PixelColor>) {
            check(!failWrite)
            frames += colors
        }
        override fun close() { closes++ }
    }

    @Test fun mappingUsesCurrentStatesAndWritesOnlyChangedFrames() {
        val output = Output()
        val controller = SessionController()
        var links = mapOf(Indicator.ATLAS to ConnectionState.CONNECTED, Indicator.HR to ConnectionState.ATTEMPTING)
        val loop = StatusPixelLoop(output, PhysicalControlsConfig(), { PhysicalStatus.from(controller.state, links) }, { throw it })
        assertTrue(loop.open())
        loop.tick(0)
        assertEquals(listOf(PixelColor.RED, PixelColor.GREEN, PixelColor.GREEN, PixelColor.RED, PixelColor.OFF), output.frames.last())
        loop.tick(50)
        assertEquals(1, output.frames.size)
        loop.tick(500)
        assertEquals(PixelColor.OFF, output.frames.last()[2])
        controller.physicalPress(ButtonGesture.SHORT, 1000)
        loop.tick(1000)
        assertEquals(PixelColor.GREEN, output.frames.last()[4])
        controller.physicalPress(ButtonGesture.SHORT, 2000)
        loop.tick(2000)
        assertEquals(PixelColor.ORANGE, output.frames.last()[4])
        links = mapOf(Indicator.WIFI to ConnectionState.CONNECTED)
        loop.tick(2050)
        assertEquals(PixelColor.GREEN, output.frames.last()[3])
        assertEquals(PixelColor.RED, output.frames.last()[1])
        loop.close()
        assertEquals(List(5) { PixelColor.OFF }, output.frames.last())
        assertEquals(1, output.closes)
    }

    @Test fun pixelFaultNeverClosesButtonOrChangesItsLifecycle() {
        val output = Output()
        var failures = 0
        val pixels = StatusPixelLoop(output, PhysicalControlsConfig(), { PhysicalStatus() }, { failures++ })
        assertTrue(pixels.open())
        var high = true
        var buttonClosed = false
        val controller = SessionController()
        val control = PhysicalSessionControl(controller)
        val input = object : PhysicalIo {
            override fun open(config: PhysicalControlsConfig) = Unit
            override fun buttonHigh() = high
            override fun pixels(colors: List<PixelColor>) = Unit
            override fun close() { buttonClosed = true }
        }
        val button = PhysicalControlLoop(input, PhysicalControlsConfig(), { PhysicalStatus() }, control::input, { throw it })
        assertTrue(button.open())
        button.tick(0); button.tick(50)
        output.failWrite = true
        pixels.tick(100)
        assertEquals(1, failures)
        assertFalse(buttonClosed)
        high = false; button.tick(200); button.tick(250)
        high = true; button.tick(400); button.tick(450)
        assertTrue(controller.state.active)
        pixels.tick(5000)
        assertEquals(1, failures)
        button.close()
    }

    @Test fun failedInitializationClosesOnlyPixelsAndRequiresExplicitReopen() {
        val output = Output().apply { failOpen = true }
        var failures = 0
        val loop = StatusPixelLoop(output, PhysicalControlsConfig(), { PhysicalStatus() }, { failures++ })
        assertFalse(loop.open())
        loop.tick(0); loop.close()
        assertEquals(1, failures)
        assertEquals(1, output.closes)
        assertTrue(output.frames.isEmpty())
    }

    @Test fun blackoutFailureStillClosesOutputAndReportsOnce() {
        val output = Output()
        var failures = 0
        val loop = StatusPixelLoop(output, PhysicalControlsConfig(), { PhysicalStatus() }, { failures++ })
        assertTrue(loop.open())
        output.failWrite = true
        loop.close(); loop.close()
        assertEquals(1, output.closes)
        assertEquals(1, failures)
    }
}
