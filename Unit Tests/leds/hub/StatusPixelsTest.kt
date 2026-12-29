package org.aerovision.hub

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** Synthetic outputs: proves failure isolation and live-state mapping, not electrical timing. */
class StatusPixelsTest {
    @get:Rule val folder = TemporaryFolder()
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
        val loop = StatusPixelLoop(output, PhysicalControlsConfig(), { PhysicalStatus.from(controller.state, links, pendingUploads = 0) }, { throw it })
        assertTrue(loop.open())
        loop.tick(0)
        assertEquals(listOf(PixelColor.RED, PixelColor.GREEN, PixelColor.ORANGE, PixelColor.RED, PixelColor.OFF), output.frames.last())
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

    @Test fun allConnectionAttemptsBlinkOrangeAndConnectedWifiRequiresKnownEmptyQueue() {
        val config = PhysicalControlsConfig()
        val roles = Indicator.entries.filter { it != Indicator.SESSION }
        val searching = PhysicalStatus(roles.associateWith { ConnectionState.ATTEMPTING })
        assertEquals(List(4) { PixelColor.ORANGE } + PixelColor.OFF, searching.pixels(0, config))
        assertEquals(List(5) { PixelColor.OFF }, searching.pixels(500, config))

        val output = Output()
        var pending: Long? = null
        var wifi = ConnectionState.CONNECTED
        val loop = StatusPixelLoop(output, config, {
            PhysicalStatus(roles.associateWith { if (it == Indicator.WIFI) wifi else ConnectionState.CONNECTED },
                pendingUploads = pending)
        }, { throw it })
        assertTrue(loop.open())
        loop.tick(0)
        assertEquals(PixelColor.ORANGE, output.frames.last()[3]) // Unknown is not confirmed empty.
        assertEquals(List(3) { PixelColor.GREEN }, output.frames.last().take(3))
        pending = 12; loop.tick(50)
        assertEquals(1, output.frames.size) // Unknown and backlog both show solid orange.
        pending = 0; loop.tick(100)
        assertEquals(PixelColor.GREEN, output.frames.last()[3])
        pending = null; loop.tick(150) // Queue read failed after previously reporting empty.
        assertEquals(PixelColor.ORANGE, output.frames.last()[3])
        pending = 12; wifi = ConnectionState.ATTEMPTING; loop.tick(500)
        assertEquals(PixelColor.OFF, output.frames.last()[3])
        wifi = ConnectionState.DISCONNECTED; loop.tick(550)
        assertEquals(PixelColor.RED, output.frames.last()[3])
        loop.close()
    }

    @Test fun durableBacklogIncludesEveryLiveOwnerAndHeldRecordsButExcludesSyntheticData() {
        val file = folder.newFile()
        val at = Instant.parse("2026-12-29T00:00:00Z")
        val first = "00000000-0000-4000-8000-000000000901"
        val second = "00000000-0000-4000-8000-000000000902"
        RecordingStore(JdbcRecordingDatabase(file)).use { store ->
            val synthetic = store.start(RecordingWorker.SYNTHETIC_OWNER, RecordingMode.SYNTHETIC, at, 1)
            store.stop(synthetic.sessionId, at.plusSeconds(1))
            assertEquals(0L, store.pendingLiveUploads())
            for (owner in listOf(first, second)) {
                val session = store.start(owner, RecordingMode.LIVE, at, 2)
                store.stop(session.sessionId, at.plusSeconds(1))
            }
            val queue = RecordingUploads(store)
            queue.quarantine(queue.next(first)!!, "SYNTHETIC_TEST_ERROR")
            queue.blockOwner(second, "SYNTHETIC_TEST_AUTH_REQUIRED")
            assertEquals(4L, store.pendingLiveUploads())
        }
        RecordingStore(JdbcRecordingDatabase(file)).use { store ->
            assertEquals(4L, store.pendingLiveUploads())
            val queue = RecordingUploads(store)
            for (owner in listOf(first, second)) {
                queue.retryHeld(owner)
                while (true) {
                    val request = queue.next(owner) ?: break
                    queue.acknowledge(request, receipt(request))
                }
                assertEquals(if (owner == first) 2L else 0L, store.pendingLiveUploads())
            }
            assertEquals(2L, store.stats().pending) // Fixture records still exist locally.
            val frame = PhysicalStatus(mapOf(Indicator.WIFI to ConnectionState.CONNECTED),
                pendingUploads = store.pendingLiveUploads()).pixels(0, PhysicalControlsConfig())
            assertEquals(PixelColor.GREEN, frame[3])
        }
    }
}
