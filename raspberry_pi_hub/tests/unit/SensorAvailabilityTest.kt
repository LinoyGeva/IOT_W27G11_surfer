package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateProtocol
import org.aerovision.hub.vakaros_atlas.AtlasSample
import org.aerovision.hub.maverick.*
import org.junit.Assert.*
import org.junit.Test

class SensorAvailabilityTest {
    @Test fun sourceLossChangesOnlyItsMetricsAndCrossedOutIconOnEveryPage() {
        val live = LiveTelemetry()
        val band = HeartRateProtocol.decode(byteArrayOf(6, 72))!!
        val atlas = AtlasSample(0f, 0f, null, null, 0f, 355f, 5)
        live.atlas(atlas, 0)
        assertEquals(SensorAvailability(false, true), live.availability(0))
        assertEquals(10.0, live.metrics(0).courseHeadingOffset()!!.absoluteDegrees, 0.0)
        live.heartRate(band, 0)
        assertEquals(SensorAvailability(true, true), live.availability(0))
        assertEquals(SensorAvailability(true, false), live.availability(2_000))
        assertEquals(72.0, live.metrics(2_000).heartRateBpm!!, 0.0)
        assertNull(live.metrics(2_000).courseHeadingOffset())
        assertEquals(SensorAvailability(), live.availability(5_000))
        live.atlas(atlas, 5_000)
        assertEquals(SensorAvailability(false, true), live.availability(5_000))
        live.heartRate(band, 5_000)
        live.clearAtlas()
        assertEquals(SensorAvailability(true, false), live.availability(5_000))
        live.atlas(atlas, 5_000)
        live.clearHeartRate()
        assertEquals(SensorAvailability(false, true), live.availability(5_000))

        for (hr in listOf(false, true)) for (board in listOf(false, true)) {
            val sensors = SensorAvailability(hr, board)
            val icons = HudScene.sensorMarks(sensors)
            val crosses = icons.filterIsInstance<HudStroke>().filter { it.colorArgb == 0xffff4444.toInt() }
            assertEquals((if (hr) 0 else 2) + (if (board) 0 else 2), crosses.size)
            for (page in MetricsPage.entries) {
                val frame = HudScene.frame(SessionUiState(active = true, page = page, sensors = sensors))
                assertTrue(frame.marks.containsAll(icons))
                assertTrue(frame.description.contains("HR band ${if (hr) "available" else "unavailable"}"))
                assertTrue(frame.description.contains(page.requirement))
            }
        }
    }

    @Test fun statusFollowsSyntheticInputAndCannotLeakAcrossModesOrSessions() {
        val controller = SessionController()
        controller.start(0)
        controller.acceptMock(SessionSimulator().sample(0))
        assertEquals(SensorAvailability(true, true), controller.state.sensors)
        controller.acceptMock(SessionSimulator().sample(0, SimulationScenario.MISSING))
        assertEquals(SensorAvailability(), controller.state.sensors)
        controller.setSimulatorEnabled(false)
        val generation = controller.state.inputGeneration
        controller.acceptLive(UiMetrics(heartRateBpm = 80.0), "HR only", generation)
        assertEquals(SensorAvailability(true, false), controller.state.sensors)
        controller.setSimulatorEnabled(true)
        controller.acceptLive(UiMetrics(heartRateBpm = 80.0), "Late", generation)
        assertEquals(SensorAvailability(), controller.state.sensors)
        controller.requestEnd(1)
        controller.confirmEnd(2)
        assertEquals(SensorAvailability(), controller.state.sensors)
    }
}
