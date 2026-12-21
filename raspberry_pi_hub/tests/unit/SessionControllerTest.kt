package org.aerovision.hub

import org.junit.Assert.*
import org.junit.Test
import org.aerovision.hub.maverick.*

class SessionControllerTest {
    @Test fun startsOnHeartRateAndCyclesOnePagePerSwipeWithoutChangingSession() {
        val controller = SessionController()
        assertFalse(controller.state.active)
        controller.sideInput(SideInput.TAP, 100)
        val session = controller.state
        repeat(12) { i ->
            controller.sideInput(if (i % 2 == 0) SideInput.FORWARD else SideInput.BACKWARD, 200L + i)
            assertEquals(MetricsPage.entries[(i + 1) % MetricsPage.entries.size], controller.state.page)
            assertEquals(session.startedAtMillis, controller.state.startedAtMillis)
            assertEquals(session.sessionNumber, controller.state.sessionNumber)
            assertTrue(controller.state.active)
        }
        controller.start(500)
        assertEquals(session.startedAtMillis, controller.state.startedAtMillis)
    }

    @Test fun simulatorNextAndSideSwipeShareTheSameCycle() {
        val controller = SessionController()
        controller.start(0)
        controller.nextPage()
        assertEquals(MetricsPage.COURSE_SPEED, controller.state.page)
        controller.sideInput(SideInput.FORWARD, 1)
        assertEquals(MetricsPage.SPEED_HEEL_TRIM, controller.state.page)
        controller.nextPage()
        assertEquals(MetricsPage.COURSE_HEADING_OFFSET, controller.state.page)
        controller.nextPage()
        assertEquals(MetricsPage.BLANK, controller.state.page)
        controller.nextPage()
        assertEquals(MetricsPage.HEART_RATE, controller.state.page)
    }

    @Test fun tapPausesAndUnknownOrLongTapEventsDoNotNavigateOrEnd() {
        val controller = SessionController()
        controller.start(0)
        val before = controller.state
        listOf(SideInput.LONG_TAP, SideInput.UNKNOWN).forEach { controller.sideInput(it, 10) }
        assertEquals(before, controller.state)
        controller.sideInput(SideInput.TAP, 1_000)
        assertFalse(controller.state.active)
        assertTrue(controller.state.hasSession)
    }

    @Test fun endRequiresSeparateConfirmationAndReturnsToReady() {
        val controller = SessionController()
        controller.start(10)
        controller.confirmEnd(11)
        assertTrue(controller.state.active)
        controller.requestEnd(100)
        assertTrue(controller.state.active)
        controller.confirmEnd(102)
        assertFalse(controller.state.active)
        assertNull(controller.state.startedAtMillis)
        assertEquals(UiMetrics(), controller.state.metrics)
        controller.start(200)
        assertEquals(2, controller.state.sessionNumber)
        assertEquals(MetricsPage.HEART_RATE, controller.state.page)
    }

    @Test fun cancellingAndTimingOutPreserveThePageAndSession() {
        val controller = SessionController()
        controller.start(0)
        controller.nextPage()
        val before = controller.state
        controller.requestEnd(100)
        controller.cancelEnd()
        assertEquals(before, controller.state)
        controller.requestEnd(200)
        controller.expireEndConfirmation(8_200)
        assertEquals(before, controller.state)
        controller.requestEnd(9_000)
        controller.expireEndConfirmation(17_000)
        assertEquals(before, controller.state)
    }

    @Test fun disablingSimulationClearsBothDisplaysAndRejectsLateUpdates() {
        val controller = SessionController()
        controller.start(0)
        controller.acceptMock(SessionSimulator().sample(0))
        assertNotNull(controller.state.metrics.speedMetresPerSecond)
        controller.setSimulatorEnabled(false)
        controller.acceptMock(SessionSimulator().sample(1_000))
        assertEquals(UiMetrics(), controller.state.metrics)
        repeat(3) {
            val frame = HudScene.frame(controller.state)
            assertFalse(frame.description.contains("Simulation"))
            assertFalse(frame.marks.filterIsInstance<HudCaption>().any { it.value.contains("SIMULATION") })
            assertEquals(MetricsPage.BLANK, controller.state.page)
            controller.nextPage()
        }
        assertTrue(controller.state.active)
        controller.setSimulatorEnabled(true)
        controller.acceptMock(SessionSimulator().sample(2_000))
        assertTrue(HudScene.frame(controller.state).description.startsWith("Mock data."))
    }

    @Test fun noMockValuesAreAcceptedWhileIdleOrAfterEnd() {
        val controller = SessionController()
        controller.acceptMock(SessionSimulator().sample(0))
        assertEquals(UiMetrics(), controller.state.metrics)
        controller.start(1)
        controller.requestEnd(2)
        controller.confirmEnd(3)
        controller.acceptMock(SessionSimulator().sample(4))
        assertEquals(UiMetrics(), controller.state.metrics)
    }

    @Test fun unitConversionAndLabelsAreConsistentOnBothSpeedPages() {
        assertEquals("36.0", SpeedUnit.KM_H.display(10.0))
        assertEquals("19.4", SpeedUnit.KNOTS.display(10.0))
        SpeedUnit.entries.forEach { unit ->
            val controller = SessionController(speedUnit = unit)
            controller.start(0)
            controller.acceptMock(UiMetrics(speedMetresPerSecond = 10.0))
            repeat(2) {
                controller.nextPage()
                val frame = HudScene.frame(controller.state)
                assertTrue(frame.description.contains("Speed ${unit.display(10.0)} ${unit.label}"))
                assertEquals(1, frame.marks.filterIsInstance<HudCaption>().count { it.value == unit.label })
            }
        }
    }

    @Test fun unavailableInvalidZeroAndNumericBoundsAreDistinct() {
        assertEquals("--", SpeedUnit.KNOTS.display(null))
        assertEquals("--", SpeedUnit.KM_H.display(Double.NaN))
        assertEquals("--", SpeedUnit.KM_H.display(Double.POSITIVE_INFINITY))
        assertEquals("--", SpeedUnit.KM_H.display(-1.0))
        assertEquals("--", SpeedUnit.KM_H.display(1000.0))
        assertEquals("99.9", SpeedUnit.KM_H.display(99.9 / 3.6))
        assertEquals("--", SpeedUnit.KM_H.display(100.0 / 3.6))
        assertEquals("--", SpeedUnit.KNOTS.display(100.0 * 1852.0 / 3600.0))
        assertEquals("0.0", SpeedUnit.KM_H.display(0.0))
        assertEquals("0.0", UiMetrics(heelDegrees = -0.001).heelText())
        assertEquals("-180.0", UiMetrics(heelDegrees = -180.0).heelText())
        assertEquals("--", UiMetrics(trimDegrees = 181.0).trimText())
        assertEquals("999", UiMetrics(heartRateBpm = 999.0).heartRateText())
        assertEquals("--", UiMetrics(heartRateBpm = 1000.0).heartRateText())
        assertEquals("0", UiMetrics(courseDegrees = 359.9).courseText())
    }

    @Test fun hudHasNoGestureInstructionsOrSessionExplanations() {
        val states = listOf(SessionUiState(), SessionUiState(active = true, endRequestedAtMillis = 0)) +
            MetricsPage.entries.map { SessionUiState(active = true, page = it) }
        states.forEach { state ->
            val captions = HudScene.frame(state).marks.filterIsInstance<HudCaption>().map { it.value }
            assertFalse(captions.any { caption -> listOf("tap", "swipe", "hold", "recorded", "UI session").any { caption.contains(it, ignoreCase = true) } })
        }
    }

    @Test fun attitudeArrowsReplaceSignsAndDisappearForZeroOrMissingValues() {
        assertEquals(AttitudeDisplay("12.3", AttitudeDirection.LEFT), UiMetrics(heelDegrees = -12.3).heelDisplay())
        assertEquals(AttitudeDisplay("12.3", AttitudeDirection.RIGHT), UiMetrics(heelDegrees = 12.3).heelDisplay())
        assertEquals(AttitudeDisplay("3.5", AttitudeDirection.DOWN), UiMetrics(trimDegrees = -3.5).trimDisplay())
        assertEquals(AttitudeDisplay("3.5", AttitudeDirection.UP), UiMetrics(trimDegrees = 3.5).trimDisplay())
        for (value in listOf(0.0, -0.001, 0.001)) {
            assertEquals(AttitudeDisplay("0.0", null), UiMetrics(heelDegrees = value).heelDisplay())
            assertEquals(AttitudeDisplay("0.0", null), UiMetrics(trimDegrees = value).trimDisplay())
        }
        for (value in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -181.0, 181.0)) {
            assertEquals(AttitudeDisplay("--", null), UiMetrics(heelDegrees = value).heelDisplay())
            assertEquals(AttitudeDisplay("--", null), UiMetrics(trimDegrees = value).trimDisplay())
        }
    }

    @Test fun arrowShaftsPointInTheRequestedDirections() {
        AttitudeDirection.entries.forEach { direction ->
            val shaft = HudScene.directionArrow(direction, 40f, 273f).first() as HudStroke
            when (direction) {
                AttitudeDirection.LEFT -> { assertTrue(shaft.x2 < shaft.x1); assertTrue(shaft.y2 > shaft.y1) }
                AttitudeDirection.RIGHT -> { assertTrue(shaft.x2 > shaft.x1); assertTrue(shaft.y2 > shaft.y1) }
                AttitudeDirection.DOWN -> { assertEquals(shaft.x1, shaft.x2); assertTrue(shaft.y2 > shaft.y1) }
                AttitudeDirection.UP -> { assertEquals(shaft.x1, shaft.x2); assertTrue(shaft.y2 < shaft.y1) }
            }
        }
    }

    @Test fun blankPageKeepsOnlySessionStatusAndWrapsWithoutEnding() {
        val controller = SessionController()
        controller.start(100)
        val session = controller.state
        repeat(MetricsPage.BLANK.ordinal) { controller.nextPage() }
        assertEquals(MetricsPage.BLANK, controller.state.page)
        assertEquals(HudScene.statusMarks(controller.state), HudScene.frame(controller.state).marks)
        assertTrue(controller.state.active)
        assertEquals(session.startedAtMillis, controller.state.startedAtMillis)
        controller.sideInput(SideInput.FORWARD, 200)
        assertEquals(MetricsPage.HEART_RATE, controller.state.page)
        assertEquals(session.sessionNumber, controller.state.sessionNumber)
        controller.requestEnd(300)
        assertEquals(0, HudScene.frame(controller.state).marks.filterIsInstance<HudSessionDot>().size)
        controller.confirmEnd(301)
        assertTrue(HudScene.frame(controller.state).marks.none { it is HudSessionDot })
    }

    @Test fun allHudPagesOmitSimulationCountersAndAngleUnits() {
        for (enabled in listOf(true, false)) {
            val states = listOf(SessionUiState(simulatorEnabled = enabled)) + MetricsPage.entries.map {
                SessionUiState(active = true, page = it, simulatorEnabled = enabled)
            }
            states.forEach { state ->
                val captions = HudScene.frame(state).marks.filterIsInstance<HudCaption>().map { it.value }
                assertFalse(captions.any { it.contains("SIMULATION", ignoreCase = true) || it.contains("/") && it != "km/h" || it == "deg" || it == "HEART RATE" })
                assertEquals(0, HudScene.frame(state).marks.count { it is HudSessionDot })
            }
        }
        assertTrue(HudScene.frame(SessionUiState(active = true)).marks.filterIsInstance<HudCaption>().any { it.value == "HR" })
    }

    @Test fun mockAttitudeCrossesBothSignsWithinTwelveSeconds() {
        val simulator = SessionSimulator()
        assertEquals(AttitudeDirection.RIGHT, simulator.sample(3_000).heelDisplay().direction)
        assertEquals(AttitudeDirection.LEFT, simulator.sample(9_000).heelDisplay().direction)
        assertEquals(AttitudeDirection.UP, simulator.sample(0).trimDisplay().direction)
        assertEquals(AttitudeDirection.DOWN, simulator.sample(6_000).trimDisplay().direction)
    }

    @Test fun lowerLayoutSeparatesCourseFromSpeedAndKeepsDotInsideDisplay() {
        val state = SessionUiState(active = true, recordingId = "synthetic-layout-fixture", page = MetricsPage.COURSE_SPEED,
            metrics = UiMetrics(courseDegrees = 359.0, speedMetresPerSecond = 99.9 / 3.6))
        val frame = HudScene.frame(state)
        val strokes = frame.marks.filterIsInstance<HudStroke>().filter { it.colorArgb == null }
        assertTrue(strokes.all { it.y1 >= 230 && it.y2 >= 230 })
        assertTrue(strokes.none { it.x1 in 265f..375f || it.x2 in 265f..375f })
        val dot = frame.marks.filterIsInstance<HudSessionDot>().single()
        assertTrue(dot.centerX + dot.radius < HudLayout.WIDTH)
        assertTrue(dot.centerY - dot.radius > 0)
    }

    @Test fun allScenesKeepStrokesInsideComfortableMargins() {
        SpeedUnit.entries.forEach { unit ->
            val controller = SessionController(speedUnit = unit)
            controller.start(0)
            SimulationScenario.entries.forEach { scenario ->
                controller.acceptMock(SessionSimulator().sample(1_000, scenario))
                repeat(MetricsPage.entries.size) {
                    HudScene.frame(controller.state).marks.filterIsInstance<HudStroke>().filter { it.colorArgb == null }.forEach { line ->
                        val pad = line.thickness / 2f
                        listOf(line.x1, line.x2).forEach { assertTrue("horizontal clipping: $line", it - pad >= 32 && it + pad <= 608) }
                        listOf(line.y1, line.y2).forEach { assertTrue("vertical clipping: $line", it - pad >= 32 && it + pad <= 388) }
                    }
                    controller.nextPage()
                }
            }
        }
    }
}
