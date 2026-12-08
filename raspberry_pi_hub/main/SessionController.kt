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

enum class MetricsPage(val title: String, val requiredSensor: SensorKind?) {
    HEART_RATE("HR", SensorKind.HR),
    COURSE_SPEED("Course and speed", SensorKind.ATLAS),
    SPEED_HEEL_TRIM("Speed, heel and trim", SensorKind.ATLAS),
    COURSE_HEADING_OFFSET("Course–Heading Offset", SensorKind.ATLAS),
    BLANK("Blank", null);
    fun next() = entries[(ordinal + 1) % entries.size]
    val requirement: String get() = requiredSensor?.let { "Requires ${it.label}" } ?: "No sensor required"
}

// In-memory HUD values; deliberately separate from any persistence/upload contract.
data class UiMetrics(
    val heartRateBpm: Double? = null,
    val courseDegrees: Double? = null,
    val speedMetresPerSecond: Double? = null,
    val heelDegrees: Double? = null,
    val trimDegrees: Double? = null,
    val headingDegrees: Double? = null,
)

data class SensorAvailability(val heartRate: Boolean = false, val atlas: Boolean = false) {
    companion object {
        fun fromMetrics(metrics: UiMetrics) = SensorAvailability(
            heartRate = metrics.heartRateBpm?.let { it.isFinite() && it > 0 } == true,
            atlas = listOf(metrics.courseDegrees, metrics.speedMetresPerSecond, metrics.heelDegrees,
                metrics.trimDegrees, metrics.headingDegrees).any { it?.isFinite() == true },
        )
    }
}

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
    val inputGeneration: Long = 0,
    val liveStatus: String = "Select HR band and Atlas, then start a session",
    val sensors: SensorAvailability = SensorAvailability(),
)

enum class SideInput { TAP, LONG_TAP, FORWARD, BACKWARD, UNKNOWN }

class SessionController(
    private val simulatorEnabled: Boolean = true,
    private val speedUnit: SpeedUnit = SpeedUnit.KM_H,
) {
    var state = SessionUiState(simulatorEnabled = simulatorEnabled, speedUnit = speedUnit)
        private set
    var onChange: (SessionUiState) -> Unit = {}
    private var automaticBlank = false

    private fun MetricsPage.available(sensors: SensorAvailability) = when (requiredSensor) {
        SensorKind.HR -> sensors.heartRate
        SensorKind.ATLAS -> sensors.atlas
        null -> true
    }

    private fun navigable(next: SessionUiState): SessionUiState {
        // Mock mode retains every page so missing-value fixtures can still be inspected.
        if (!next.active || next.simulatorEnabled) return next
        val first = MetricsPage.entries.firstOrNull { it != MetricsPage.BLANK && it.available(next.sensors) }
        if (automaticBlank && first != null) {
            automaticBlank = false
            return next.copy(page = first)
        }
        if (!next.page.available(next.sensors)) {
            val page = (1..MetricsPage.entries.size).asSequence()
                .map { MetricsPage.entries[(next.page.ordinal + it) % MetricsPage.entries.size] }
                .first { it.available(next.sensors) && (first == null || it != MetricsPage.BLANK) }
            automaticBlank = page == MetricsPage.BLANK && first == null
            return next.copy(page = page)
        }
        return next
    }

    private fun update(next: SessionUiState) {
        val resolved = navigable(next)
        if (resolved != state) {
            state = resolved
            onChange(state)
        }
    }

    fun start(nowMillis: Long) {
        if (state.active) return
        automaticBlank = !state.simulatorEnabled
        update(state.copy(active = true, sessionNumber = state.sessionNumber + 1,
            startedAtMillis = nowMillis, page = MetricsPage.HEART_RATE,
            endRequestedAtMillis = null, metrics = UiMetrics(), sensors = SensorAvailability(),
            inputGeneration = state.inputGeneration + 1))
    }

    fun nextPage() {
        if (state.active && state.endRequestedAtMillis == null) {
            automaticBlank = false
            val page = (1..MetricsPage.entries.size).asSequence()
                .map { MetricsPage.entries[(state.page.ordinal + it) % MetricsPage.entries.size] }
                .first { state.simulatorEnabled || it.available(state.sensors) }
            if (page == MetricsPage.BLANK && !state.sensors.heartRate && !state.sensors.atlas)
                automaticBlank = true
            update(state.copy(page = page))
        }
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
            endRequestedAtMillis = null, metrics = UiMetrics(), sensors = SensorAvailability(),
            inputGeneration = state.inputGeneration + 1))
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
        if (enabled != state.simulatorEnabled) update(state.copy(simulatorEnabled = enabled, metrics = UiMetrics(),
            sensors = SensorAvailability(), inputGeneration = state.inputGeneration + 1))
    }

    // The sole synthetic input boundary. Late ticks cannot repopulate disabled/ended sessions.
    fun acceptMock(metrics: UiMetrics) {
        if (state.active && state.simulatorEnabled)
            update(state.copy(metrics = metrics, sensors = SensorAvailability.fromMetrics(metrics)))
    }

    // A queued callback from another session or input mode cannot repopulate this HUD.
    fun acceptLive(metrics: UiMetrics, status: String, generation: Long,
                   sensors: SensorAvailability = SensorAvailability.fromMetrics(metrics)) {
        if (state.active && !state.simulatorEnabled && generation == state.inputGeneration)
            update(state.copy(metrics = metrics, liveStatus = status, sensors = sensors))
    }

    fun updateGlassesBattery(battery: GlassesBattery) = update(state.copy(glassesBattery = battery))

    internal fun reset() = update(SessionUiState(simulatorEnabled = simulatorEnabled, speedUnit = speedUnit,
        inputGeneration = state.inputGeneration + 1))

    companion object { const val END_CONFIRMATION_MILLIS = 8_000L }
}

internal fun formatMetric(value: Double?, minimum: Double, maximum: Double, decimals: Int): String {
    if (value == null || !value.isFinite() || value !in minimum..maximum) return "--"
    val rounded = if (kotlin.math.abs(value) < 0.05 && decimals == 1) 0.0 else value
    return String.format(Locale.US, "%.${decimals}f", rounded)
}

fun UiMetrics.heartRateText() = formatMetric(heartRateBpm, 0.0, 999.0, 0)
fun UiMetrics.courseText(): String {
    return bearingText(courseDegrees)
}
fun UiMetrics.headingText() = bearingText(headingDegrees)
private fun bearingText(value: Double?): String = validBearing(value)?.let {
    (kotlin.math.round(it).toInt() % 360).toString()
} ?: "--"

private fun validBearing(value: Double?): Double? = value?.takeIf { it.isFinite() && it in 0.0..360.0 }

enum class CourseSide { LEFT, RIGHT }
data class CourseHeadingOffset(val signedDegrees: Double) {
    val absoluteDegrees get() = kotlin.math.abs(signedDegrees)
    val side: CourseSide? get() = when {
        signedDegrees == 0.0 || absoluteDegrees == 180.0 -> null
        signedDegrees > 0 -> CourseSide.RIGHT
        else -> CourseSide.LEFT
    }
    fun text() = formatMetric(absoluteDegrees, 0.0, 180.0, 1)
}

fun UiMetrics.courseHeadingOffset(): CourseHeadingOffset? {
    val cog = validBearing(courseDegrees) ?: return null
    val hdg = validBearing(headingDegrees) ?: return null
    return CourseHeadingOffset(((cog - hdg + 540.0) % 360.0) - 180.0)
}
fun UiMetrics.heelText() = formatMetric(heelDegrees, -180.0, 180.0, 1)
fun UiMetrics.trimText() = formatMetric(trimDegrees, -180.0, 180.0, 1)

enum class AttitudeDirection { LEFT, RIGHT, DOWN, UP }
data class AttitudeDisplay(val magnitude: String, val direction: AttitudeDirection?)

// Atlas signed angles use the same direction convention as the simulator.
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
