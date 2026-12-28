package org.aerovision.hub

import java.util.Locale
import org.aerovision.hub.garmin_hrm.HeartRateReading
import kotlin.math.roundToInt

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
    val recordingId: String? = null,
    val recordingBusy: Boolean = false,
    val accountBusy: Boolean = false,
    val configurationBusy: Boolean = false,
    val recordingError: String? = null,
    val sessionSaved: Boolean = false,
    val timeUnverified: Boolean = false,
    val sessionNumber: Int = 0,
    val startedAtMillis: Long? = null,
    val page: MetricsPage = MetricsPage.HEART_RATE,
    val endRequestedAtMillis: Long? = null,
    val metrics: UiMetrics = UiMetrics(),
    val glassesBattery: GlassesBattery = GlassesBattery(),
    val wifi: WifiStatus = WifiStatus.DISCONNECTED,
    val monitoringSensors: Boolean = false,
    val monitoringEquipment: Boolean = false,
    val inputGeneration: Long = 0,
    val liveStatus: String = "Select HR band and Atlas to check connections",
    val sensors: SensorAvailability = SensorAvailability(),
) {
    val hasSession: Boolean get() = active || recordingId != null || startedAtMillis != null
    val liveSensorsWanted: Boolean get() = !simulatorEnabled && (active || monitoringSensors || monitoringEquipment)
}

enum class SideInput { TAP, LONG_TAP, FORWARD, BACKWARD, UNKNOWN }

class SessionController(
    private val simulatorEnabled: Boolean = true,
    private val speedUnit: SpeedUnit = SpeedUnit.KM_H,
    private val recording: RecordingActions? = null,
) {
    var state = SessionUiState(simulatorEnabled = simulatorEnabled, speedUnit = speedUnit)
        private set
    var onChange: (SessionUiState) -> Unit = {}
    internal var onDisplayChange: (SessionUiState) -> Unit = {}
    private var automaticBlank = false
    private var lastSideEventAt: Long? = null
    private var lastSessionControlAt: Long? = null
    private var lastSessionControlWasPhysical: Boolean? = null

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
            onDisplayChange(state)
            onChange(state)
        }
    }

    fun start(nowMillis: Long) {
        if (state.active || state.recordingBusy || state.accountBusy || state.configurationBusy) return
        if (state.hasSession) {
            val id = state.recordingId
            if (recording != null && id != null) {
                update(state.copy(recordingBusy = true, recordingError = null))
                recording.resume(id) { result -> result.fold(
                    onSuccess = { resumed() },
                    onFailure = { recordingFailed(it.message ?: "Unable to resume local recording") }) }
            } else resumed()
            return
        }
        val mode = if (state.simulatorEnabled) RecordingMode.SYNTHETIC else RecordingMode.LIVE
        if (recording != null) {
            update(state.copy(recordingBusy = true, recordingError = null))
            recording.start(mode) { result ->
                result.fold(onSuccess = { begin(nowMillis, it.sessionId,
                    it.timeQuality == RecordingTimeQuality.DEVICE_UNVERIFIED) },
                    onFailure = { recordingFailed(it.message ?: "Unable to start local recording") })
            }
        } else begin(nowMillis, null) // Pure HUD previews never claim persistent recording.
    }

    private fun resumed() {
        update(state.copy(active = true, recordingBusy = false, recordingError = null,
            endRequestedAtMillis = null, inputGeneration = state.inputGeneration + 1))
    }

    private fun begin(nowMillis: Long, id: String?, timeUnverified: Boolean = false) {
        automaticBlank = !state.simulatorEnabled
        update(state.copy(active = true, sessionNumber = state.sessionNumber + 1,
            recordingId = id, recordingBusy = false, recordingError = null, sessionSaved = false,
            timeUnverified = timeUnverified,
            startedAtMillis = nowMillis, page = MetricsPage.HEART_RATE,
            endRequestedAtMillis = null, metrics = UiMetrics(),
            sensors = if (state.simulatorEnabled) SensorAvailability() else state.sensors,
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
        if (state.hasSession && !state.recordingBusy && !state.accountBusy && state.endRequestedAtMillis == null)
            update(state.copy(endRequestedAtMillis = nowMillis))
    }

    fun cancelEnd() = update(state.copy(endRequestedAtMillis = null))

    fun confirmEnd(nowMillis: Long) {
        val requested = state.endRequestedAtMillis ?: return
        if (nowMillis - requested !in 0 until END_CONFIRMATION_MILLIS) {
            cancelEnd()
            return
        }
        stop()
    }

    fun pause() {
        if (!state.active || state.recordingBusy || state.accountBusy) return
        val id = state.recordingId
        if (recording != null && id != null) {
            update(state.copy(recordingBusy = true, inputGeneration = state.inputGeneration + 1))
            recording.pause(id) { result -> result.fold(
                onSuccess = { paused() },
                onFailure = { recordingFailed("Unable to pause; local data is retained for recovery.") }) }
        } else paused()
    }

    private fun paused() {
        update(state.copy(active = false, recordingBusy = false, endRequestedAtMillis = null,
            metrics = UiMetrics(), sensors = if (state.simulatorEnabled) SensorAvailability() else state.sensors,
            inputGeneration = state.inputGeneration + 1))
    }

    // Final end, also used before completing an account change. Pause never calls this.
    fun stop(done: (Boolean) -> Unit = {}) {
        if (state.recordingBusy) { done(false); return }
        if (!state.hasSession) { done(true); return }
        val id = state.recordingId
        if (recording != null && id != null) {
            update(state.copy(recordingBusy = true, inputGeneration = state.inputGeneration + 1))
            recording.stop(id) { result -> result.fold(
                onSuccess = { stopped(saved = true); done(true) },
                onFailure = { recordingFailed("Unable to save end; local data is retained for recovery."); done(false) }) }
        } else { stopped(); done(true) }
    }

    private fun stopped(saved: Boolean = false) {
        update(state.copy(active = false, recordingId = null, recordingBusy = false,
            recordingError = null, sessionSaved = saved, timeUnverified = false, startedAtMillis = null, page = MetricsPage.HEART_RATE,
            endRequestedAtMillis = null, metrics = UiMetrics(),
            sensors = if (state.simulatorEnabled) SensorAvailability() else state.sensors,
            inputGeneration = state.inputGeneration + 1))
    }

    fun recordingFailed(message: String) {
        update(state.copy(active = false, recordingId = null, recordingBusy = false,
            recordingError = message, timeUnverified = false, startedAtMillis = null, endRequestedAtMillis = null,
            metrics = UiMetrics(), sensors = SensorAvailability(), inputGeneration = state.inputGeneration + 1))
    }

    fun expireEndConfirmation(nowMillis: Long) {
        val requested = state.endRequestedAtMillis ?: return
        if (nowMillis - requested >= END_CONFIRMATION_MILLIS) cancelEnd()
    }

    fun sideInput(input: SideInput, nowMillis: Long) {
        if (state.recordingBusy || state.accountBusy || state.configurationBusy) return
        if (input != SideInput.TAP) expireEndConfirmation(nowMillis)
        when (input) {
            SideInput.TAP -> {
                val previous = lastSideEventAt
                if (previous != null && nowMillis - previous < TAP_DEBOUNCE_MILLIS) return
                lastSideEventAt = nowMillis
                if (acceptSessionControl(nowMillis)) toggleRecording(nowMillis)
            }
            SideInput.FORWARD, SideInput.BACKWARD -> {
                lastSideEventAt = nowMillis
                if (state.active) nextPage() else if (state.hasSession && acceptSessionControl(nowMillis)) stop()
            }
            else -> Unit
        }
    }

    private fun toggleRecording(nowMillis: Long) {
        if (state.active) pause() else start(nowMillis)
    }

    fun physicalPress(gesture: ButtonGesture, nowMillis: Long) {
        if (state.recordingBusy || state.accountBusy || state.configurationBusy) return
        if (gesture == ButtonGesture.DOWN || gesture == ButtonGesture.LONG && !state.hasSession) return
        if (!acceptSessionControl(nowMillis, physical = true)) return
        when (gesture) {
            ButtonGesture.SHORT -> toggleRecording(nowMillis)
            ButtonGesture.LONG -> if (state.hasSession) stop()
            ButtonGesture.DOWN -> Unit
        }
    }

    private fun acceptSessionControl(now: Long, physical: Boolean = false): Boolean {
        val previous = lastSessionControlAt
        if (previous != null && lastSessionControlWasPhysical != physical &&
            now >= previous && now - previous < TAP_DEBOUNCE_MILLIS) return false
        lastSessionControlAt = now
        lastSessionControlWasPhysical = physical
        return true
    }

    fun setSimulatorEnabled(enabled: Boolean) {
        if (state.recordingBusy || state.configurationBusy || recording != null && state.hasSession) {
            if (enabled != state.simulatorEnabled)
                update(state.copy(recordingError = "End the session before changing input mode."))
            return
        }
        if (enabled != state.simulatorEnabled) update(state.copy(simulatorEnabled = enabled, metrics = UiMetrics(),
            sensors = SensorAvailability(), inputGeneration = state.inputGeneration + 1))
    }
    fun setAccountBusy(busy: Boolean) {
        check(!busy || !state.active && !state.recordingBusy)
        if (busy != state.accountBusy)
            update(state.copy(accountBusy = busy, inputGeneration = state.inputGeneration + 1))
    }

    // The sole synthetic input boundary. Late ticks cannot repopulate disabled/ended sessions.
    fun acceptMock(metrics: UiMetrics, receivedNanos: Long? = null) {
        if (state.active && state.simulatorEnabled && !state.recordingBusy) {
            update(state.copy(metrics = metrics, sensors = SensorAvailability.fromMetrics(metrics)))
            // Explicit synthetic boundary. These derived fixtures are never live readings.
            val id = state.recordingId
            if (id != null && receivedNanos != null) {
                val bpm = metrics.heartRateBpm?.takeIf { it.isFinite() && it >= 0 }
                if (bpm != null) recording?.capture(id, "heart_rate",
                    RecordedSamples.heartRate(HeartRateReading(bpm.roundToInt(), null, null, emptyList())), receivedNanos)
                val board = listOf(metrics.speedMetresPerSecond, metrics.courseDegrees, metrics.headingDegrees,
                    metrics.heelDegrees, metrics.trimDegrees)
                if (board.any { it != null && it.isFinite() }) recording?.capture(id, "atlas", mapOf(
                    "trim_raw_deg" to metrics.trimDegrees?.takeIf { it.isFinite() },
                    "heel_raw_deg" to metrics.heelDegrees?.takeIf { it.isFinite() },
                    "sog_mps" to metrics.speedMetresPerSecond?.takeIf { it.isFinite() }, "latitude" to null, "longitude" to null,
                    "heading_deg" to metrics.headingDegrees?.takeIf { it.isFinite() },
                    "cog_deg" to metrics.courseDegrees?.takeIf { it.isFinite() }?.roundToInt()), receivedNanos)
            }
        }
    }

    fun capture(stream: String, fields: Map<String, Any?>, receivedNanos: Long, generation: Long) {
        val id = state.recordingId ?: return
        if (state.active && !state.recordingBusy && !state.simulatorEnabled && generation == state.inputGeneration)
            recording?.capture(id, stream, fields, receivedNanos)
    }

    // Idle monitoring updates readiness only. It never exposes/persists pre-recording metrics.
    fun acceptLive(metrics: UiMetrics, status: String, generation: Long,
                   sensors: SensorAvailability = SensorAvailability.fromMetrics(metrics)) {
        if (state.liveSensorsWanted && generation == state.inputGeneration)
            update(state.copy(metrics = if (state.active && !state.recordingBusy) metrics else UiMetrics(),
                liveStatus = status, sensors = sensors))
    }

    fun monitorSensors(enabled: Boolean) = update(state.copy(monitoringSensors = enabled))
    fun monitorEquipment(enabled: Boolean) = update(state.copy(monitoringEquipment = enabled))
    fun configureEquipment(enabled: Boolean) {
        if (enabled != state.configurationBusy)
            update(state.copy(configurationBusy = enabled, inputGeneration = state.inputGeneration + 1))
    }
    fun sensorsStopped(status: String) {
        if (!state.simulatorEnabled) update(state.copy(metrics = UiMetrics(), sensors = SensorAvailability(), liveStatus = status))
    }
    fun updateWifi(status: WifiStatus) = update(state.copy(wifi = status))
    fun updateGlassesBattery(battery: GlassesBattery) = update(state.copy(glassesBattery = battery))

    internal fun reset() = update(SessionUiState(simulatorEnabled = simulatorEnabled, speedUnit = speedUnit,
        inputGeneration = state.inputGeneration + 1))

    companion object {
        const val END_CONFIRMATION_MILLIS = 8_000L
        const val TAP_DEBOUNCE_MILLIS = 350L
    }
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
