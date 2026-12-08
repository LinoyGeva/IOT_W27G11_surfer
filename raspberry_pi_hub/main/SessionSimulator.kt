package org.aerovision.hub

import kotlin.math.sin

/** Stateless synthetic source. Scheduling and cancellation belong to the UI lifecycle. */
enum class SimulationScenario { SAILING, WIDE, MISSING }

class SessionSimulator {
    fun sample(elapsedMillis: Long, scenario: SimulationScenario = SimulationScenario.SAILING): UiMetrics {
        when (scenario) {
            SimulationScenario.WIDE -> return UiMetrics(999.0, 359.0, 99.9 / 3.6, -180.0, -180.0, 179.0)
            SimulationScenario.MISSING -> return UiMetrics()
            else -> Unit
        }
        val t = elapsedMillis / 1000.0
        return UiMetrics(
            heartRateBpm = 138.0 + 12.0 * sin(t / 11.0),
            courseDegrees = (247.0 + t * 0.7) % 360.0,
            speedMetresPerSecond = 9.4 + 1.6 * sin(t / 9.0),
            heelDegrees = 17.0 * sin(t * kotlin.math.PI / 6.0),
            trimDegrees = 5.5 * sin(t * kotlin.math.PI / 6.0 + kotlin.math.PI / 2.0),
            headingDegrees = ((247.0 + t * 0.7 - 25.0 * sin(t / 6.0)) % 360.0 + 360.0) % 360.0,
        )
    }
}
