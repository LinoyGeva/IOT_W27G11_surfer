package org.aerovision.hub

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** Button unit tests: synthetic levels/samples, not physical GPIO or cloud evidence. */
class PhysicalControlsTest {
    private val config = PhysicalControlsConfig(debounceMillis = 35)
    private fun SessionButton.arm() { sample(true, 0); assertTrue(sample(true, 40).isEmpty()) }

    @Test fun shortPressWaitsForDebouncedReleaseAndBouncesDoNotRepeat() {
        val button = SessionButton(config); button.arm()
        assertTrue(button.sample(false, 100).isEmpty())
        button.sample(true, 110); button.sample(false, 120)
        assertEquals(listOf(ButtonGesture.DOWN), button.sample(false, 160))
        assertTrue(button.sample(true, 200).isEmpty())
        button.sample(false, 210); button.sample(true, 220)
        assertEquals(listOf(ButtonGesture.SHORT), button.sample(true, 260))
        assertTrue(button.sample(true, 500).isEmpty())
    }
    @Test fun longPressFiresAtThresholdOnceAndConsumesReleaseEvenAfterBounce() {
        val button = SessionButton(config); button.arm()
        button.sample(false, 100); button.sample(false, 140)
        assertTrue(button.sample(false, 1599).isEmpty())
        assertEquals(listOf(ButtonGesture.LONG), button.sample(false, 1600))
        assertTrue(button.sample(false, 8000).isEmpty())
        button.sample(true, 8010); button.sample(false, 8020); button.sample(true, 8030)
        assertTrue(button.sample(true, 8070).isEmpty())
    }
    @Test fun durationUsesReleaseEdgeAndConfigurableThresholdNotDebounceDelay() {
        val button = SessionButton(config.copy(longPressMillis = 1000)); button.arm()
        button.sample(false, 100); button.sample(false, 140)
        button.sample(true, 1099)
        assertEquals(listOf(ButtonGesture.SHORT), button.sample(true, 1140))
        button.sample(false, 1200); button.sample(false, 1240)
        button.sample(true, 2200)
        assertEquals(listOf(ButtonGesture.LONG), button.sample(true, 2240))
    }
    @Test fun bootHeldResetAndBackwardClockRequireStableReleaseBeforeArming() {
        val button = SessionButton(config)
        button.sample(false, 0); assertTrue(button.sample(false, 3000).isEmpty())
        button.sample(true, 3100); assertTrue(button.sample(true, 3140).isEmpty())
        button.sample(false, 3200); button.sample(false, 3240)
        button.reset(); button.sample(true, 3300); assertTrue(button.sample(true, 3340).isEmpty())
        button.sample(false, 3400); button.sample(false, 3440)
        assertTrue(button.sample(false, 1).isEmpty())
        assertTrue(button.sample(false, 4000).isEmpty())
    }

    private class Disk : RecordingActions {
        var serial = 0; var stops = 0
        var finish: ((Result<Unit>) -> Unit)? = null
        val samples = mutableListOf<String>()
        override fun start(mode: RecordingMode, done: (Result<LocalRecording>) -> Unit) {
            done(Result.success(LocalRecording("session-${++serial}", "synthetic-owner", mode, Instant.EPOCH, 0)))
        }
        override fun pause(sessionId: String, done: (Result<Unit>) -> Unit) = done(Result.success(Unit))
        override fun resume(sessionId: String, done: (Result<Unit>) -> Unit) = done(Result.success(Unit))
        override fun stop(sessionId: String, done: (Result<Unit>) -> Unit) { stops++; finish = done }
        override fun capture(sessionId: String, stream: String, fields: Map<String, Any?>, monotonicNanos: Long) {
            samples += "$sessionId:$stream"
        }
    }
    private fun color(controller: SessionController) = PhysicalStatus.from(controller.state, emptyMap()).pixels(0, config).last()
    @Test fun noGlassesStartPauseResumeSaveAndNewSessionUseOneLifecycleAndKeepAvailableSamples() {
        val disk = Disk(); val controller = SessionController(false, recording = disk)
        val controls = PhysicalSessionControl(controller)
        fun press(action: ButtonGesture, at: Long) { controls.input(ButtonGesture.DOWN, at); controls.input(action, at + 100) }
        assertEquals(PixelColor.OFF, color(controller))
        press(ButtonGesture.LONG, 0); assertFalse(controller.state.hasSession)
        press(ButtonGesture.SHORT, 2000)
        assertEquals(PixelColor.GREEN, color(controller))
        val id = controller.state.recordingId; val start = controller.state.startedAtMillis
        controller.capture("heart_rate", mapOf("bpm" to 78), 3000, controller.state.inputGeneration)
        press(ButtonGesture.SHORT, 4000)
        assertEquals(PixelColor.ORANGE, color(controller))
        controller.capture("heart_rate", mapOf("bpm" to 79), 5000, controller.state.inputGeneration)
        assertEquals(1, disk.samples.size)
        press(ButtonGesture.SHORT, 6000)
        assertEquals(id, controller.state.recordingId); assertEquals(start, controller.state.startedAtMillis)
        controller.capture("atlas", mapOf("heading_deg" to 30), 7000, controller.state.inputGeneration)
        assertEquals(listOf("$id:heart_rate", "$id:atlas"), disk.samples)
        press(ButtonGesture.LONG, 8000)
        assertNotEquals(PixelColor.RED, color(controller)) // Save is still pending.
        disk.finish!!(Result.success(Unit))
        assertEquals(PixelColor.RED, color(controller))
        controls.input(ButtonGesture.SHORT, 10000) // No new DOWN: long-release cannot start again.
        assertFalse(controller.state.hasSession); assertEquals(1, disk.stops)
        press(ButtonGesture.SHORT, 11000)
        assertNotEquals(id, controller.state.recordingId); assertEquals(PixelColor.GREEN, color(controller))
    }
    @Test fun longWhilePausedSavesAndFailedSaveNeverTurnsRed() {
        val disk = Disk(); val controller = SessionController(false, recording = disk)
        controller.physicalPress(ButtonGesture.SHORT, 0); controller.physicalPress(ButtonGesture.SHORT, 1000)
        controller.physicalPress(ButtonGesture.LONG, 3000)
        assertEquals(PixelColor.ORANGE, color(controller))
        disk.finish!!(Result.failure(IllegalStateException("Synthetic disk failure")))
        assertNotEquals(PixelColor.RED, color(controller))
        assertNotNull(controller.state.recordingError)
    }
    @Test fun glassesAndButtonShareSessionAndChangesOrBusyStateConsumeHeldPresses() {
        val controller = SessionController(); val physical = PhysicalSessionControl(controller)
        physical.input(ButtonGesture.DOWN, 0)
        controller.sideInput(SideInput.TAP, 100)
        physical.input(ButtonGesture.SHORT, 300) // Does not immediately pause the new session.
        assertTrue(controller.state.active)
        physical.input(ButtonGesture.DOWN, 400)
        controller.sideInput(SideInput.TAP, 1000)
        physical.input(ButtonGesture.LONG, 2000) // Does not end a session changed by the glasses.
        assertTrue(controller.state.hasSession); assertFalse(controller.state.active)
        controller.configureEquipment(true)
        physical.input(ButtonGesture.DOWN, 2100); physical.input(ButtonGesture.LONG, 4000)
        assertTrue(controller.state.hasSession)
    }
    @Test fun accountHandoverWhileButtonHeldDoesNotStartForTheNewSurfer() {
        val controller = SessionController(); val physical = PhysicalSessionControl(controller)
        physical.input(ButtonGesture.DOWN, 0)
        controller.setAccountBusy(true); controller.setAccountBusy(false)
        physical.input(ButtonGesture.SHORT, 500)
        assertFalse(controller.state.hasSession)
    }
    @Test fun defaultFiftyMillisecondDebounceRejectsNoiseAndLongReleaseDoesNotAct() {
        val button = SessionButton()
        button.sample(true, 0); button.sample(true, 50)
        button.sample(false, 100); assertTrue(button.sample(false, 149).isEmpty())
        assertEquals(listOf(ButtonGesture.DOWN), button.sample(false, 150))
        assertEquals(listOf(ButtonGesture.LONG), button.sample(false, 1600))
        assertTrue(button.sample(false, 9000).isEmpty())
        button.sample(true, 9010); assertTrue(button.sample(true, 9060).isEmpty())
    }
    @Test fun adjacentGlassesAndPhysicalCommandsAreOneActionInEitherOrder() {
        val controller = SessionController()
        controller.physicalPress(ButtonGesture.SHORT, 1000)
        controller.sideInput(SideInput.TAP, 1100)
        assertTrue(controller.state.active)
        controller.sideInput(SideInput.TAP, 2000)
        controller.physicalPress(ButtonGesture.SHORT, 2100)
        assertFalse(controller.state.active); assertTrue(controller.state.hasSession)
        controller.physicalPress(ButtonGesture.LONG, 4000)
        controller.sideInput(SideInput.TAP, 4100)
        assertFalse(controller.state.hasSession)
    }
    @Test fun fiveIndependentPixelsBlinkOnlyForAttemptsAndAllowRemapping() {
        val status = PhysicalStatus(mapOf(Indicator.GLASSES to ConnectionState.DISCONNECTED,
            Indicator.ATLAS to ConnectionState.CONNECTED, Indicator.HR to ConnectionState.ATTEMPTING,
            Indicator.WIFI to ConnectionState.CONNECTED), pendingUploads = 0)
        assertEquals(listOf(PixelColor.RED, PixelColor.GREEN, PixelColor.ORANGE, PixelColor.GREEN, PixelColor.OFF), status.pixels(0, config))
        assertEquals(listOf(PixelColor.RED, PixelColor.GREEN, PixelColor.OFF, PixelColor.GREEN, PixelColor.OFF), status.pixels(500, config))
        assertEquals(status.pixels(0, config).reversed(), status.pixels(0, config.copy(order = config.order.reversed())))
        assertEquals(PixelColor.RED, PhysicalStatus().pixels(0, config)[3])
        assertEquals(PixelColor.ORANGE, PhysicalStatus(mapOf(Indicator.WIFI to ConnectionState.ATTEMPTING)).pixels(0, config)[3])
        assertEquals(PixelColor.OFF, PhysicalStatus(mapOf(Indicator.WIFI to ConnectionState.ATTEMPTING)).pixels(500, config)[3])
        assertThrows(IllegalArgumentException::class.java) { config.copy(buttonBcm = 18) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(order = List(5) { Indicator.HR }) }
    }
    @Test fun ioFaultClosesDriverCancelsInputAndNeverGeneratesReleaseAction() {
        val writes = mutableListOf<List<PixelColor>>(); val events = mutableListOf<ButtonGesture>()
        var high = true; var readFailure = false; var closed = 0; var failures = 0
        val io = object : PhysicalIo {
            override fun open(config: PhysicalControlsConfig) { assertEquals(23, config.buttonBcm); assertEquals(18, config.pixelsBcm) }
            override fun buttonHigh(): Boolean { check(!readFailure); return high }
            override fun pixels(colors: List<PixelColor>) { writes += colors }
            override fun close() { closed++ }
        }
        val loop = PhysicalControlLoop(io, config, { PhysicalStatus() }, { event, _ -> events += event }, { failures++ })
        assertTrue(loop.open()); loop.tick(0); loop.tick(40)
        high = false; loop.tick(100); loop.tick(140)
        readFailure = true; loop.tick(150)
        high = true; loop.tick(5000); loop.close()
        assertEquals(listOf(ButtonGesture.DOWN), events)
        assertEquals(List(5) { PixelColor.OFF }, writes.last()); assertEquals(1, closed); assertEquals(1, failures)
    }
}
