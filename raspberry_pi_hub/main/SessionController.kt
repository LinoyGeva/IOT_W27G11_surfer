package org.aerovision.hub

import java.util.Locale

enum class SpeedUnit(val label: String, private val perMetrePerSecond: Double) {
    KM_H("km/h", 3.6), KNOTS("kts", 3600.0 / 1852.0);

    fun display(metresPerSecond: Double?): String =
        formatMetric(metresPerSecond?.times(perMetrePerSecond), 0.0, 99.9, 1)

    companion object {
        fun fromConfiguration(value: String): SpeedUnit = when (value) {
            "km/h" -> KM_H
            "knots" -> KNOTS
            else -> error("Unsupported speed unit: $value")
        }
    }
}

enum class MetricsPage(val title: String) {
    HEART_RATE("HR"), COURSE_SPEED("Course and speed"), SPEED_HEEL_TRIM("Speed, heel and trim"), BLANK("Blank");
    fun next() = entries[(ordinal + 1) % entries.size]
}

// Only an in-memory UI sample, deliberately separate from the future telemetry contract.
data class UiMetrics(
    val heartRateBpm: Double? = null,
    val courseDegrees: Double? = null,
    val speedMetresPerSecond: Double? = null,
    val heelDegrees: Double? = null,
    val trimDegrees: Double? = null,
)

data class SessionUiState(
    val simulatorEnabled: Boolean = true,
    val speedUnit: SpeedUnit = SpeedUnit.KM_H,
    val active: Boolean = false,
    val sessionNumber: Int = 0,
    val startedAtMillis: Long? = null,
    val page: MetricsPage = MetricsPage.HEART_RATE,
    val endRequestedAtMillis: Long? = null,
    val metrics: UiMetrics = UiMetrics(),
    val glassesBattery: GlassesBattery = GlassesBattery(),
)

enum class SideInput { TAP, LONG_TAP, FORWARD, BACKWARD, UNKNOWN }

class SessionController(
    simulatorEnabled: Boolean = true,
    speedUnit: SpeedUnit = SpeedUnit.KM_H,
) {
    var state = SessionUiState(simulatorEnabled = simulatorEnabled, speedUnit = speedUnit)
        private set
    var onChange: (SessionUiState) -> Unit = {}

    private fun update(next: SessionUiState) {
        if (next != state) {
            state = next
            onChange(state)
        }
    }

    fun start(nowMillis: Long) {
        if (state.active) return
        update(state.copy(active = true, sessionNumber = state.sessionNumber + 1,
            startedAtMillis = nowMillis, page = MetricsPage.HEART_RATE,
            endRequestedAtMillis = null, metrics = UiMetrics()))
    }

    fun nextPage() {
        if (state.active && state.endRequestedAtMillis == null) update(state.copy(page = state.page.next()))
    }

    fun requestEnd(nowMillis: Long) {
        if (state.active && state.endRequestedAtMillis == null) update(state.copy(endRequestedAtMillis = nowMillis))
    }

    fun cancelEnd() = update(state.copy(endRequestedAtMillis = null))

    fun confirmEnd(nowMillis: Long) {
        val requested = state.endRequestedAtMillis ?: return
        if (nowMillis - requested !in 0 until END_CONFIRMATION_MILLIS) {
            cancelEnd()
            return
        }
        update(state.copy(active = false, startedAtMillis = null, page = MetricsPage.HEART_RATE,
            endRequestedAtMillis = null, metrics = UiMetrics()))
    }

    fun expireEndConfirmation(nowMillis: Long) {
        val requested = state.endRequestedAtMillis ?: return
        if (nowMillis - requested >= END_CONFIRMATION_MILLIS) cancelEnd()
    }

    fun sideInput(input: SideInput, nowMillis: Long) {
        // An expired confirmation consumes the gesture; it cannot accidentally end or start a session.
        val wasConfirming = state.endRequestedAtMillis != null
        expireEndConfirmation(nowMillis)
        if (wasConfirming && state.endRequestedAtMillis == null) return
        if (state.endRequestedAtMillis != null) {
            when (input) {
                SideInput.FORWARD -> confirmEnd(nowMillis)
                SideInput.TAP, SideInput.BACKWARD -> cancelEnd()
                else -> Unit
            }
        } else when (input) {
            SideInput.TAP -> if (!state.active) start(nowMillis)
            SideInput.FORWARD, SideInput.BACKWARD -> nextPage()
            SideInput.LONG_TAP -> requestEnd(nowMillis)
            else -> Unit
        }
    }

    fun setSimulatorEnabled(enabled: Boolean) {
        if (enabled != state.simulatorEnabled) update(state.copy(simulatorEnabled = enabled, metrics = UiMetrics()))
    }

    // The sole synthetic input boundary. Late ticks cannot repopulate disabled/ended sessions.
    fun acceptMock(metrics: UiMetrics) {
        if (state.active && state.simulatorEnabled) update(state.copy(metrics = metrics))
    }

    fun updateGlassesBattery(battery: GlassesBattery) = update(state.copy(glassesBattery = battery))

    companion object { const val END_CONFIRMATION_MILLIS = 8_000L }
}

internal fun formatMetric(value: Double?, minimum: Double, maximum: Double, decimals: Int): String {
    if (value == null || !value.isFinite() || value !in minimum..maximum) return "--"
    val rounded = if (kotlin.math.abs(value) < 0.05 && decimals == 1) 0.0 else value
    return String.format(Locale.US, "%.${decimals}f", rounded)
}

fun UiMetrics.heartRateText() = formatMetric(heartRateBpm, 0.0, 999.0, 0)
fun UiMetrics.courseText(): String {
    val course = courseDegrees ?: return "--"
    if (!course.isFinite() || course !in 0.0..360.0) return "--"
    return (kotlin.math.round(course).toInt() % 360).toString()
}
fun UiMetrics.heelText() = formatMetric(heelDegrees, -180.0, 180.0, 1)
fun UiMetrics.trimText() = formatMetric(trimDegrees, -180.0, 180.0, 1)

enum class AttitudeDirection { LEFT, RIGHT, DOWN, UP }
data class AttitudeDisplay(val magnitude: String, val direction: AttitudeDirection?)

// UI convention for synthetic angles; physical sensor axes remain unconnected.
fun UiMetrics.heelDisplay() = attitudeDisplay(heelText(), AttitudeDirection.LEFT, AttitudeDirection.RIGHT)
fun UiMetrics.trimDisplay() = attitudeDisplay(trimText(), AttitudeDirection.DOWN, AttitudeDirection.UP)

private fun attitudeDisplay(value: String, negative: AttitudeDirection, positive: AttitudeDirection): AttitudeDisplay {
    val direction = when (value) {
        "--", "0.0" -> null
        else -> if (value.startsWith('-')) negative else positive
    }
    val magnitude = if (value == "--") value else value.removePrefix("-")
    return AttitudeDisplay(magnitude, direction)
}
