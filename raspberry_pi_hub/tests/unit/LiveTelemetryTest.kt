package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateProtocol
import org.aerovision.hub.vakaros_atlas.AtlasProtocol
import org.aerovision.hub.maverick.HudScene
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LiveTelemetryTest {
    @Test fun idleMonitoringShowsFreshSourceReadinessWithoutMetricsAndClearsAfterDisconnect() {
        val controller = SessionController(simulatorEnabled = false)
        val live = LiveTelemetry()
        controller.monitorSensors(true)
        assertTrue(controller.state.liveSensorsWanted)
        live.heartRate(HeartRateProtocol.decode(byteArrayOf(6, 72))!!, 1_000)
        live.atlas(AtlasProtocol.decode(AtlasProtocol.MAIN, board())!!, 1_000)
        fun publish(at: Long) = controller.acceptLive(live.metrics(at), "fixture", controller.state.inputGeneration,
            live.availability(at))
        publish(1_000)
        assertEquals(SensorAvailability(true, true), controller.state.sensors)
        assertEquals(UiMetrics(), controller.state.metrics)
        assertFalse(controller.state.hasSession)
        publish(3_000)
        assertEquals(SensorAvailability(true, false), controller.state.sensors)
        publish(6_000)
        assertEquals(SensorAvailability(), controller.state.sensors)
        live.heartRate(HeartRateProtocol.decode(byteArrayOf(6, 72))!!, 6_001)
        publish(6_001)
        controller.monitorSensors(false)
        assertFalse(controller.state.liveSensorsWanted)
        controller.sensorsStopped("Stopped")
        publish(6_001) // Late callbacks cannot revive readiness after monitoring stops.
        assertEquals(SensorAvailability(), controller.state.sensors)
        controller.start(0)
        assertTrue(controller.state.liveSensorsWanted) // Background recording retains acquisition.
        controller.pause()
        assertFalse(controller.state.liveSensorsWanted)
        controller.monitorSensors(true)
        controller.setSimulatorEnabled(true)
        assertFalse(controller.state.liveSensorsWanted)
    }

    private fun board(trim: Float = 357.5f, heel: Float = 45f, speed: Float = 10f, cog: Int = 300) =
        ByteBuffer.allocate(35).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(0, 2); put(1, 10)
            putFloat(16, 120f) // Heading deliberately differs from native COG.
            putFloat(20, trim); putFloat(24, heel); putFloat(28, speed)
            putShort(32, cog.toShort())
        }.array()

    @Test fun independentSourceLossAndRecoveryNeverLeaveOldNumbersOnHud() {
        val live = LiveTelemetry()
        assertEquals(UiMetrics(), live.metrics(1_000))
        live.heartRate(HeartRateProtocol.decode(byteArrayOf(6, 72))!!, 1_000)
        live.atlas(AtlasProtocol.decode(AtlasProtocol.MAIN, board())!!, 1_000)
        val metrics = live.metrics(1_000)
        assertEquals(UiMetrics(72.0, 300.0, 10.0, 45.0, -2.5, 120.0), metrics)
        assertEquals("36.0", SpeedUnit.KM_H.display(metrics.speedMetresPerSecond))
        assertEquals("19.4", SpeedUnit.KNOTS.display(metrics.speedMetresPerSecond))
        assertEquals(metrics, live.metrics(2_999))
        assertEquals(UiMetrics(heartRateBpm = 72.0), live.metrics(3_000))
        assertEquals(UiMetrics(heartRateBpm = 72.0), live.metrics(5_999))
        assertEquals(UiMetrics(), live.metrics(6_000))
        assertEquals(UiMetrics(), live.metrics(999))
        live.atlas(AtlasProtocol.decode(AtlasProtocol.MAIN, board(speed = 0f, cog = 0))!!, 6_001)
        assertEquals(0.0, live.metrics(6_001).speedMetresPerSecond!!, 0.0)
        assertEquals(0.0, live.metrics(6_001).courseDegrees!!, 0.0)
        live.clearHeartRate()
        assertNotNull(live.metrics(6_001).heelDegrees)
        live.clearAtlas()
        assertEquals(UiMetrics(), live.metrics(6_001))
    }

    @Test fun contactLossMakesOnlyHeartRateUnavailable() {
        val live = LiveTelemetry()
        live.atlas(AtlasProtocol.decode(AtlasProtocol.MAIN, board())!!, 0)
        live.heartRate(HeartRateProtocol.decode(byteArrayOf(4, 72))!!, 0)
        assertNull(live.metrics(0).heartRateBpm)
        assertEquals("No skin contact", live.heartRateQuality(0))
        assertNotNull(live.metrics(0).courseDegrees)
        live.heartRate(HeartRateProtocol.decode(byteArrayOf(6, 72))!!, 1)
        assertEquals(72.0, live.metrics(1).heartRateBpm!!, 0.0)
    }

    @Test fun liveInputCannotCrossSessionsOrSyntheticMode() {
        val controller = SessionController(simulatorEnabled = false)
        val metrics = UiMetrics(72.0, 300.0, 10.0, 45.0, -2.5)
        controller.acceptLive(metrics, "Live", 0)
        assertEquals(UiMetrics(), controller.state.metrics)
        controller.start(0)
        val first = controller.state.inputGeneration
        controller.acceptLive(metrics, "Live", first)
        assertEquals(metrics, controller.state.metrics)
        assertTrue(HudScene.frame(controller.state).description.contains("HR 72 bpm"))
        controller.nextPage()
        assertTrue(HudScene.frame(controller.state).description.contains("COG 300"))
        controller.nextPage()
        assertTrue(HudScene.frame(controller.state).description.contains("Heel 45.0"))
        controller.setSimulatorEnabled(true)
        controller.acceptMock(UiMetrics(heartRateBpm = 123.0))
        controller.acceptLive(metrics, "Live", first)
        assertEquals(123.0, controller.state.metrics.heartRateBpm!!, 0.0)
        controller.setSimulatorEnabled(false)
        controller.acceptLive(metrics, "Live", first)
        assertEquals(UiMetrics(), controller.state.metrics)
        controller.requestEnd(1)
        controller.confirmEnd(2)
        controller.start(3)
        controller.acceptLive(metrics, "Live", first)
        assertEquals(UiMetrics(), controller.state.metrics)
        controller.acceptMock(metrics)
        assertEquals(UiMetrics(), controller.state.metrics)
        controller.acceptLive(metrics, "Live", controller.state.inputGeneration)
        assertEquals(metrics, controller.state.metrics)
    }
}
