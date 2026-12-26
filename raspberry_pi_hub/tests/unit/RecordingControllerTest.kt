package org.aerovision.hub

import org.aerovision.hub.maverick.HudScene
import org.aerovision.hub.maverick.HudSessionDot
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class RecordingControllerTest {
    @Test fun monitoringNeverCapturesBeforeStartDuringPauseOrAfterEnd() {
        val disk = Actions()
        val controller = SessionController(simulatorEnabled = false, recording = disk)
        controller.monitorSensors(true)
        fun receive() {
            val generation = controller.state.inputGeneration
            controller.acceptLive(UiMetrics(heartRateBpm = 72.0), "Live", generation)
            controller.capture("heart_rate", mapOf("bpm" to 72), 1_000, generation)
        }
        receive()
        assertTrue(disk.samples.isEmpty())
        assertTrue(controller.state.sensors.heartRate)
        assertEquals(UiMetrics(), controller.state.metrics)
        controller.start(0)
        receive() // Disk start has not completed.
        assertTrue(disk.samples.isEmpty())
        disk.started(Result.success(LocalRecording("live-session", "surfer", RecordingMode.LIVE, Instant.EPOCH, 0)))
        receive()
        assertEquals(listOf("live-session:heart_rate"), disk.samples)
        val oldGeneration = controller.state.inputGeneration
        controller.pause()
        receive()
        disk.paused(Result.success(Unit))
        receive()
        assertEquals(1, disk.samples.size)
        assertTrue(controller.state.sensors.heartRate)
        assertEquals(UiMetrics(), controller.state.metrics)
        controller.start(2)
        disk.resumed(Result.success(Unit))
        controller.capture("heart_rate", mapOf("bpm" to 90), 2_000, oldGeneration)
        assertEquals(1, disk.samples.size)
        receive()
        assertEquals(2, disk.samples.size)
        controller.stop()
        receive()
        disk.stopped(Result.success(Unit))
        receive()
        assertEquals(2, disk.samples.size)
        assertFalse(controller.state.hasSession)
        assertTrue(controller.state.liveSensorsWanted)
        assertTrue(controller.state.sensors.heartRate)
    }

    @Test fun accountChangesBlockStartAndCannotBeginWhileRecording() {
        val controller = SessionController()
        controller.setAccountBusy(true)
        controller.start(0)
        controller.sideInput(SideInput.TAP, 1000)
        assertFalse(controller.state.active)
        controller.setAccountBusy(false)
        controller.start(2000)
        assertTrue(controller.state.active)
        assertThrows(IllegalStateException::class.java) { controller.setAccountBusy(true) }
    }
    private class Actions : RecordingActions {
        lateinit var started: (Result<LocalRecording>) -> Unit
        lateinit var stopped: (Result<Unit>) -> Unit
        lateinit var paused: (Result<Unit>) -> Unit
        lateinit var resumed: (Result<Unit>) -> Unit
        val samples = mutableListOf<String>()
        var stopCalls = 0
        override fun start(mode: RecordingMode, done: (Result<LocalRecording>) -> Unit) { started = done }
        override fun stop(sessionId: String, done: (Result<Unit>) -> Unit) { stopCalls++; stopped = done }
        override fun pause(sessionId: String, done: (Result<Unit>) -> Unit) { paused = done }
        override fun resume(sessionId: String, done: (Result<Unit>) -> Unit) { resumed = done }
        override fun capture(sessionId: String, stream: String, fields: Map<String, Any?>, monotonicNanos: Long) {
            samples += "$sessionId:$stream"
        }
        fun commit(id: String = "session-1") = started(Result.success(LocalRecording(id,
            RecordingWorker.SYNTHETIC_OWNER, RecordingMode.SYNTHETIC, Instant.EPOCH, 0)))
    }
    @Test fun unverifiedTimeDoesNotPreventRecordingOrPauseResumeAndClearsOnlyOnFinalEnd() {
        val disk = Actions()
        val controller = SessionController(simulatorEnabled = false, recording = disk)
        controller.start(0)
        disk.started(Result.success(LocalRecording("offline-session", "offline-owner", RecordingMode.LIVE,
            Instant.EPOCH, 0, RecordingTimeQuality.DEVICE_UNVERIFIED)))
        assertTrue(controller.state.active)
        assertTrue(controller.state.timeUnverified)
        assertTrue(HudScene.frame(controller.state).marks.any { it is HudSessionDot })
        controller.pause(); disk.paused(Result.success(Unit))
        assertTrue(controller.state.timeUnverified)
        controller.start(1000); disk.resumed(Result.success(Unit))
        assertTrue(controller.state.timeUnverified)
        assertEquals("offline-session", controller.state.recordingId)
        controller.stop(); disk.stopped(Result.success(Unit))
        assertFalse(controller.state.timeUnverified)
    }
    @Test fun tapPausesAndResumesSameSessionUntilExplicitEndAndIndicatorsFollowCompletion() {
        val disk = Actions()
        val controller = SessionController(recording = disk)
        controller.sideInput(SideInput.TAP, 0)
        assertTrue(controller.state.recordingBusy)
        assertFalse(controller.state.active)
        assertTrue(HudScene.frame(controller.state).marks.none { it is HudSessionDot })
        disk.commit()
        assertTrue(controller.state.active)
        assertTrue(HudScene.frame(controller.state).marks.any { it is HudSessionDot })
        controller.sideInput(SideInput.TAP, 100) // Duplicate callback.
        assertFalse(controller.state.recordingBusy)
        controller.requestEnd(500)
        controller.sideInput(SideInput.TAP, 1_000)
        assertTrue(controller.state.recordingBusy)
        assertTrue(HudScene.frame(controller.state).marks.any { it is HudSessionDot })
        disk.paused(Result.success(Unit))
        assertFalse(controller.state.active)
        assertEquals("session-1", controller.state.recordingId)
        assertEquals(0L, controller.state.startedAtMillis)
        assertTrue(HudScene.frame(controller.state).marks.none { it is HudSessionDot })
        controller.sideInput(SideInput.TAP, 2_000)
        assertFalse(controller.state.active)
        disk.resumed(Result.success(Unit))
        assertEquals("session-1", controller.state.recordingId)
        assertEquals(1, controller.state.sessionNumber)
        assertEquals(0L, controller.state.startedAtMillis)
        controller.stop()
        disk.stopped(Result.success(Unit))
        assertFalse(controller.state.hasSession)
        controller.sideInput(SideInput.TAP, 3_000)
        disk.commit("session-2")
        assertEquals("session-2", controller.state.recordingId)
    }

    @Test fun accountDialogBlocksCaptureAndSuccessfulLoginFinalizesPausedSessionBeforeFreshStart() {
        val disk = Actions()
        val controller = SessionController(recording = disk)
        controller.start(0); disk.commit()
        controller.pause(); disk.paused(Result.success(Unit))
        val oldGeneration = controller.state.inputGeneration
        controller.setAccountBusy(true)
        controller.sideInput(SideInput.TAP, 1000)
        assertFalse(controller.state.active)
        // Failed/canceled sign-in preserves the paused session.
        controller.setAccountBusy(false)
        assertEquals("session-1", controller.state.recordingId)
        controller.setSimulatorEnabled(false)
        assertTrue(controller.state.simulatorEnabled)
        controller.setAccountBusy(true)
        var finished = false
        controller.stop { finished = it }
        assertFalse(finished)
        disk.stopped(Result.success(Unit))
        assertTrue(finished)
        controller.setAccountBusy(false)
        controller.start(2000); disk.commit("session-2")
        assertEquals("session-2", controller.state.recordingId)
        assertTrue(controller.state.inputGeneration > oldGeneration)
    }

    @Test fun pausedSessionCanBeEndedWithConfirmationAndOldGenerationCannotResumeCapture() {
        val disk = Actions()
        val controller = SessionController(simulatorEnabled = false, recording = disk)
        controller.start(0); disk.commit()
        val oldGeneration = controller.state.inputGeneration
        controller.pause(); disk.paused(Result.success(Unit))
        controller.capture("atlas", emptyMap(), 1, oldGeneration)
        controller.start(1000); disk.resumed(Result.success(Unit))
        controller.capture("atlas", emptyMap(), 2, oldGeneration)
        controller.capture("atlas", emptyMap(), 3, controller.state.inputGeneration)
        assertEquals(listOf("session-1:atlas"), disk.samples)
        controller.pause(); disk.paused(Result.success(Unit))
        controller.requestEnd(2000)
        controller.confirmEnd(2001)
        assertTrue(controller.state.recordingBusy)
        disk.stopped(Result.success(Unit))
        assertFalse(controller.state.hasSession)
    }

    @Test fun swipeAndLongTapDoNotEndAnActiveRecordingAndSwipeTailTapIsDebounced() {
        val disk = Actions()
        val controller = SessionController(recording = disk)
        controller.start(0)
        disk.commit()
        val before = controller.state.recordingId
        controller.sideInput(SideInput.LONG_TAP, 1_000)
        assertNull(controller.state.endRequestedAtMillis)
        controller.sideInput(SideInput.FORWARD, 2_000)
        assertEquals(MetricsPage.COURSE_SPEED, controller.state.page)
        controller.sideInput(SideInput.TAP, 2_010)
        assertEquals(before, controller.state.recordingId)
        assertFalse(controller.state.recordingBusy)
    }

    @Test fun eitherPausedSwipeEndsOnceAndTheNextDeliberateTapStartsANewSession() {
        listOf(SideInput.FORWARD, SideInput.BACKWARD).forEach { swipe ->
            val disk = Actions()
            val controller = SessionController(recording = disk)
            controller.sideInput(swipe, 0) // No session to end.
            assertEquals(0, disk.stopCalls)
            controller.sideInput(SideInput.TAP, 1_000)
            disk.commit("first")
            controller.sideInput(SideInput.TAP, 2_000)
            disk.paused(Result.success(Unit))
            assertFalse(controller.state.active)
            assertEquals("first", controller.state.recordingId)
            controller.sideInput(swipe, 3_000)
            assertTrue(controller.state.recordingBusy)
            assertNull(controller.state.endRequestedAtMillis) // Paused swipe needs no extra confirmation.
            controller.sideInput(swipe, 3_010)
            controller.sideInput(SideInput.TAP, 3_020)
            assertEquals(1, disk.stopCalls)
            disk.stopped(Result.success(Unit))
            assertFalse(controller.state.hasSession)
            controller.sideInput(SideInput.TAP, 3_030) // Ignore the swipe's trailing tap.
            assertFalse(controller.state.hasSession)
            assertFalse(controller.state.recordingBusy)
            controller.sideInput(SideInput.TAP, 4_000)
            disk.commit("second")
            assertTrue(controller.state.active)
            assertEquals("second", controller.state.recordingId)
            assertEquals(2, controller.state.sessionNumber)
        }
    }

    @Test fun pausedSwipeWaitsForAccountWorkAndSurfacesDiskFailureWithoutStartingAnotherSession() {
        val disk = Actions()
        val controller = SessionController(recording = disk)
        controller.start(0); disk.commit()
        controller.pause(); disk.paused(Result.success(Unit))
        controller.setAccountBusy(true)
        controller.sideInput(SideInput.FORWARD, 1_000)
        assertEquals(0, disk.stopCalls)
        assertEquals("session-1", controller.state.recordingId)
        controller.setAccountBusy(false)
        controller.sideInput(SideInput.BACKWARD, 2_000)
        disk.stopped(Result.failure(IllegalStateException("Synthetic write failure")))
        assertFalse(controller.state.active)
        assertNotNull(controller.state.recordingError)
        assertTrue(HudScene.frame(controller.state).marks.any { it is org.aerovision.hub.maverick.HudCaption && it.value == "CHECK PI" })
    }

    @Test fun noSampleCanCrossOffStopOrARecordingGenerationAndModesCannotMix() {
        val disk = Actions()
        val controller = SessionController(simulatorEnabled = false, recording = disk)
        controller.capture("atlas", emptyMap(), 1, 0)
        controller.start(0)
        disk.commit()
        val generation = controller.state.inputGeneration
        controller.capture("atlas", emptyMap(), 1, generation - 1)
        controller.capture("atlas", emptyMap(), 1, generation)
        assertEquals(listOf("session-1:atlas"), disk.samples)
        controller.setSimulatorEnabled(true)
        assertFalse(controller.state.simulatorEnabled)
        controller.acceptMock(UiMetrics(heartRateBpm = 200.0), 1)
        assertEquals(1, disk.samples.size)
        controller.stop()
        controller.capture("atlas", emptyMap(), 2, generation)
        disk.stopped(Result.success(Unit))
        controller.capture("atlas", emptyMap(), 3, generation)
        assertEquals(1, disk.samples.size)
    }

    @Test fun failedStartAppendOrStopNeverLeavesRecordingIndicatedAsSuccessful() {
        val disk = Actions()
        val controller = SessionController(recording = disk)
        controller.start(0)
        disk.started(Result.failure(IllegalStateException("Disk unavailable")))
        assertFalse(controller.state.active)
        assertEquals("Disk unavailable", controller.state.recordingError)
        controller.start(1)
        disk.commit()
        controller.stop()
        disk.stopped(Result.failure(IllegalStateException("Disk unavailable")))
        assertFalse(controller.state.active)
        assertNull(controller.state.recordingId)
        controller.start(2)
        disk.commit()
        controller.recordingFailed("Sample write failed")
        assertFalse(controller.state.active)
        assertTrue(HudScene.frame(controller.state).marks.none { it is HudSessionDot })
    }
}
