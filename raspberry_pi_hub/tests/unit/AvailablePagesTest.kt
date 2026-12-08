package org.aerovision.hub

import org.junit.Assert.*
import org.junit.Test

class AvailablePagesTest {
    @Test fun liveCycleUsesOnlyAvailableSourcesAndReturnsPagesOnRecovery() {
        val controller = SessionController(simulatorEnabled = false)
        controller.start(0)
        val generation = controller.state.inputGeneration
        assertEquals(MetricsPage.BLANK, controller.state.page)
        fun sources(hr: Boolean, atlas: Boolean) = controller.acceptLive(UiMetrics(), "fixture", generation,
            SensorAvailability(hr, atlas))
        sources(false, true)
        assertEquals(MetricsPage.COURSE_SPEED, controller.state.page)
        repeat(12) {
            assertNotEquals(MetricsPage.HEART_RATE, controller.state.page)
            controller.nextPage()
        }
        sources(true, false)
        assertEquals(MetricsPage.HEART_RATE, controller.state.page)
        repeat(8) {
            assertTrue(controller.state.page in listOf(MetricsPage.HEART_RATE, MetricsPage.BLANK))
            controller.nextPage()
        }
        sources(false, false)
        repeat(5) { controller.nextPage(); assertEquals(MetricsPage.BLANK, controller.state.page) }
        sources(true, true)
        assertEquals(MetricsPage.HEART_RATE, controller.state.page)
        controller.nextPage()
        assertEquals(MetricsPage.COURSE_SPEED, controller.state.page)
        sources(true, false)
        assertEquals(MetricsPage.HEART_RATE, controller.state.page)
    }

    @Test fun deliberateBlankStaysBlankAndMockKeepsMissingValuePages() {
        val controller = SessionController(simulatorEnabled = false)
        controller.start(0)
        controller.acceptLive(UiMetrics(), "fixture", controller.state.inputGeneration, SensorAvailability(true, true))
        repeat(MetricsPage.BLANK.ordinal) { controller.nextPage() }
        controller.updateGlassesBattery(GlassesBattery(50))
        assertEquals(MetricsPage.BLANK, controller.state.page)
        controller.setSimulatorEnabled(true)
        repeat(MetricsPage.entries.size) { controller.nextPage() }
        assertEquals(MetricsPage.BLANK, controller.state.page)
    }
}
