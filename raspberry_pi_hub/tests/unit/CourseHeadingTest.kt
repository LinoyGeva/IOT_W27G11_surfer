package org.aerovision.hub

import org.aerovision.hub.maverick.*
import org.junit.Assert.*
import org.junit.Test

class CourseHeadingTest {
    @Test fun shortestDifferenceHandlesWrapBothSidesZeroAndAmbiguousOpposite() {
        data class Case(val cog: Double, val hdg: Double, val signed: Double, val side: CourseSide?)
        listOf(
            Case(5.0, 355.0, 10.0, CourseSide.RIGHT),
            Case(355.0, 5.0, -10.0, CourseSide.LEFT),
            Case(90.0, 0.0, 90.0, CourseSide.RIGHT),
            Case(0.0, 90.0, -90.0, CourseSide.LEFT),
            Case(0.0, 0.0, 0.0, null), Case(360.0, 0.0, 0.0, null),
            Case(180.0, 0.0, -180.0, null), Case(0.0, 180.0, -180.0, null),
            Case(180.1, 0.0, -179.9, CourseSide.LEFT),
        ).forEach { test ->
            val offset = UiMetrics(courseDegrees = test.cog, headingDegrees = test.hdg).courseHeadingOffset()!!
            assertEquals(test.signed, offset.signedDegrees, 0.000001)
            assertEquals(kotlin.math.abs(test.signed), offset.absoluteDegrees, 0.000001)
            assertEquals(test.side, offset.side)
        }
        for (cog in 0..360) for (hdg in 0..360) {
            val offset = UiMetrics(courseDegrees = cog.toDouble(), headingDegrees = hdg.toDouble()).courseHeadingOffset()!!
            assertTrue(offset.absoluteDegrees in 0.0..180.0)
        }
    }

    @Test fun absentOrInvalidBearingNeverInventsAnOffsetOrArrow() {
        for (bad in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -1.0, 361.0)) {
            assertNull(UiMetrics(courseDegrees = bad, headingDegrees = 20.0).courseHeadingOffset())
            assertNull(UiMetrics(courseDegrees = 20.0, headingDegrees = bad).courseHeadingOffset())
        }
        assertEquals("0", UiMetrics(headingDegrees = 360.0).headingText())
        val frame = HudScene.frame(SessionUiState(active = true, page = MetricsPage.COURSE_HEADING_OFFSET))
        assertTrue(frame.description.contains("Course–Heading Offset -- degrees"))
        assertTrue(frame.marks.filterIsInstance<HudStroke>().none { it.thickness == 4 && it.x1 >= 512f })
    }

    @Test fun offsetArrowsAreHorizontalAndSimulatorExercisesBothDirections() {
        for (side in CourseSide.entries) {
            val shaft = HudScene.courseOffsetArrow(side, 512f, 306f).first() as HudStroke
            assertEquals(shaft.y1, shaft.y2, 0f)
            assertEquals(side == CourseSide.RIGHT, shaft.x2 > shaft.x1)
        }
        val simulator = SessionSimulator()
        assertEquals(CourseSide.RIGHT, simulator.sample(9_000).courseHeadingOffset()!!.side)
        assertEquals(CourseSide.LEFT, simulator.sample(27_000).courseHeadingOffset()!!.side)
        assertNull(simulator.sample(0).courseHeadingOffset()!!.side)
        val wide = simulator.sample(0, SimulationScenario.WIDE).courseHeadingOffset()!!
        assertEquals(180.0, wide.absoluteDegrees, 0.0)
        assertNull(wide.side)
        assertNull(simulator.sample(0, SimulationScenario.MISSING).courseHeadingOffset())
    }

    @Test fun pageOrderIncludesOffsetBeforeBlankAndListsSourceRequirements() {
        assertEquals(listOf(MetricsPage.HEART_RATE, MetricsPage.COURSE_SPEED, MetricsPage.SPEED_HEEL_TRIM,
            MetricsPage.COURSE_HEADING_OFFSET, MetricsPage.BLANK), MetricsPage.entries)
        assertEquals(SensorKind.HR, MetricsPage.HEART_RATE.requiredSensor)
        listOf(MetricsPage.COURSE_SPEED, MetricsPage.SPEED_HEEL_TRIM, MetricsPage.COURSE_HEADING_OFFSET).forEach {
            assertEquals(SensorKind.ATLAS, it.requiredSensor)
        }
        assertNull(MetricsPage.BLANK.requiredSensor)
    }
}
