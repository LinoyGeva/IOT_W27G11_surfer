package org.aerovision.hub

import org.aerovision.hub.maverick.*
import org.junit.Assert.*
import org.junit.Test

class HudStatusTest {
    @Test fun appearanceParametersAcceptOpaqueRgbAndSdkBrightnessRange() {
        assertEquals(HudAppearanceConfig(0xffffbf00.toInt(), 200),
            HudAppearanceConfig.fromParameters("#FFBF00", 200))
        assertEquals(HudAppearanceConfig(0xffabcdef.toInt(), 1),
            HudAppearanceConfig.fromParameters("#abcdef", 1))
        assertEquals(255, HudAppearanceConfig.fromParameters("#FFFFFF", 255).brightness)
        listOf("amber", "#FFFFBF00", "#GG0000", "#FFF").forEach { color ->
            assertThrows(IllegalArgumentException::class.java) { HudAppearanceConfig.fromParameters(color, 200) }
        }
        listOf(0, 256).forEach { level ->
            assertThrows(IllegalArgumentException::class.java) { HudAppearanceConfig.fromParameters("#FFBF00", level) }
        }
        assertThrows(IllegalArgumentException::class.java) { HudAppearanceConfig(0x00ffbf00, 200) }
    }

    @Test fun batteryThresholdsIncludeTheirBoundaryAndOnlyUnpluggedLowBatteryNeedsCharge() {
        listOf(100, 36).forEach { assertEquals(BatteryTone.GREEN, GlassesBattery(it).tone) }
        listOf(35, 21).forEach { assertEquals(BatteryTone.ORANGE, GlassesBattery(it).tone) }
        listOf(20, 11, 10, 0).forEach { assertEquals(BatteryTone.RED, GlassesBattery(it).tone) }
        assertFalse(GlassesBattery(11).chargeRequired)
        listOf(10, 1, 0).forEach {
            assertTrue(GlassesBattery(it).chargeRequired)
            assertFalse(GlassesBattery(it, charging = true).chargeRequired)
        }
        assertEquals(BatteryTone.UNKNOWN, GlassesBattery().tone)
        assertFalse(GlassesBattery().chargeRequired)
        listOf(-1, 101).forEach {
            assertThrows(IllegalArgumentException::class.java) { GlassesBattery(it) }
        }
    }

    @Test fun batteryFillIsProportionalAndUnknownIsDistinctFromEmpty() {
        fun fill(percent: Int?) = HudScene.batteryMarks(GlassesBattery(percent))
            .filterIsInstance<HudRect>().singleOrNull { it.x == 551f }
        assertEquals(26f, fill(100)!!.width, 0.001f)
        assertEquals(13f, fill(50)!!.width, 0.001f)
        assertEquals(2.6f, fill(10)!!.width, 0.001f)
        assertNull(fill(0))
        assertNull(fill(null))
        assertEquals(1, HudScene.batteryMarks(GlassesBattery()).filterIsInstance<HudStroke>().size)
        assertEquals(7, HudScene.batteryMarks(GlassesBattery(10)).filterIsInstance<HudStroke>().size)
        assertTrue(HudScene.batteryMarks(GlassesBattery(10, true)).none { it is HudStroke })
    }

    @Test fun statusIsIdenticalOnEveryActivePageAndIndependentOfMockUpdates() {
        val controller = SessionController()
        val battery = GlassesBattery(35)
        controller.updateGlassesBattery(battery)
        controller.start(1)
        controller.acceptMock(SessionSimulator().sample(1_000))
        controller.setSimulatorEnabled(false)
        repeat(MetricsPage.entries.size) {
            val frame = HudScene.frame(controller.state)
            assertEquals(battery, controller.state.glassesBattery)
            assertTrue(frame.marks.containsAll(HudScene.batteryMarks(battery)))
            assertTrue(frame.description.contains("Glasses battery 35 percent"))
            controller.nextPage()
        }
        controller.requestEnd(2)
        controller.confirmEnd(3)
        assertEquals(battery, controller.state.glassesBattery)
        val ready = HudScene.frame(controller.state)
        assertTrue(ready.marks.containsAll(HudScene.batteryMarks(battery)))
        assertTrue(ready.marks.none { it is HudSessionDot })
    }

    @Test fun readyPausedAndEndedKeepTheSameStatusBarWithoutARecordingDot() {
        val ready = SessionUiState(simulatorEnabled = false, glassesBattery = GlassesBattery(10),
            wifi = WifiStatus.CONNECTED, sensors = SensorAvailability(true, false))
        val paused = ready.copy(recordingId = "paused-session", startedAtMillis = 1)
        val active = paused.copy(active = true)
        val expected = HudScene.batteryMarks(ready.glassesBattery) + HudScene.sensorMarks(ready.sensors) + HudScene.wifiMarks(ready.wifi)
        listOf(ready, paused, active.copy(endRequestedAtMillis = 2), active).forEach { state ->
            val frame = HudScene.frame(state)
            assertTrue(frame.marks.containsAll(expected))
            assertEquals(if (state.active) 1 else 0, frame.marks.count { it is HudSessionDot })
            assertTrue(frame.description.contains("Wi-Fi internet available"))
            assertTrue(frame.description.contains("Glasses battery 10 percent"))
        }
        assertTrue(HudScene.frame(paused).marks.none { it is HudCaption })
        assertTrue(HudScene.frame(ready).marks.none { it is HudCaption })
        assertTrue(HudScene.frame(paused).description.contains("paused"))
        assertTrue(HudScene.frame(paused.copy(endRequestedAtMillis = 2)).description.startsWith("End session?"))
    }

    @Test fun sessionIconShowsReadyRecordingAndPausedAtTheSamePosition() {
        val ready = SessionUiState(simulatorEnabled = false)
        val recording = ready.copy(active = true, recordingId = "session-1", startedAtMillis = 1)
        val paused = recording.copy(active = false)
        val ring = HudScene.sessionMarks(ready).single() as HudRing
        assertEquals(600f, ring.centerX)
        assertEquals(24f, ring.centerY)
        assertEquals(HudSessionDot(), HudScene.sessionMarks(recording).single())
        val bars = HudScene.sessionMarks(paused).map { it as HudRect }
        assertEquals(2, bars.size)
        assertTrue(bars.all { it.colorArgb == BatteryTone.ORANGE.argb && it.filled })
        assertTrue(bars.first().x < ring.centerX && bars.last().x > ring.centerX)
        assertTrue(bars.all { ring.centerY in it.y..(it.y + it.height) })
        // An end write in progress retains the paused icon; only durable completion clears it.
        assertEquals(bars, HudScene.sessionMarks(paused.copy(recordingBusy = true)))
        assertEquals(listOf(ring), HudScene.sessionMarks(ready.copy(recordingError = "Disk error")))
        assertTrue(HudScene.frame(ready.copy(recordingError = "Disk error")).marks.contains(HudCaption("CHECK PI", 320f, 270f)))
    }

    @Test fun wifiNeedsValidatedInternetAndMatchesTheSensorPalette() {
        assertEquals(WifiStatus.CONNECTED, WifiStatus.fromNetwork(true, true))
        listOf(false to false, false to true, true to false).forEach { (wifi, validated) ->
            assertEquals(WifiStatus.DISCONNECTED, WifiStatus.fromNetwork(wifi, validated))
        }
        val online = HudScene.wifiMarks(WifiStatus.CONNECTED)
        val offline = HudScene.wifiMarks(WifiStatus.DISCONNECTED)
        assertEquals(online.size + 1, offline.size)
        WifiStatus.entries.forEach { wifi ->
            val heart = HudScene.sensorMarks(SensorAvailability(heartRate = wifi == WifiStatus.CONNECTED))
                .filterIsInstance<HudStroke>().first()
            val marks = HudScene.wifiMarks(wifi)
            assertTrue(marks.filterIsInstance<HudStroke>().take(10).all { it.colorArgb == heart.colorArgb })
            assertEquals(heart.colorArgb, marks.filterIsInstance<HudRect>().single().colorArgb)
        }
        assertEquals(HudScene.sensorMarks(SensorAvailability()).filterIsInstance<HudStroke>().last().colorArgb,
            offline.filterIsInstance<HudStroke>().last().colorArgb)
        assertTrue(offline.filterIsInstance<HudStroke>().all {
            it.x1 < 415 && it.x2 < 415 && it.y1 in 10f..38f && it.y2 in 10f..38f
        })
        val controller = SessionController()
        val battery = GlassesBattery(35)
        controller.updateGlassesBattery(battery)
        controller.start(0)
        val session = controller.state
        controller.updateWifi(WifiStatus.CONNECTED)
        assertEquals(session.copy(wifi = WifiStatus.CONNECTED), controller.state)
        controller.updateWifi(WifiStatus.DISCONNECTED)
        assertEquals(session, controller.state) // A network change never stops or replaces a session.
    }
}
