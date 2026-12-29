package org.aerovision.hub

enum class Indicator { GLASSES, ATLAS, HR, WIFI, SESSION }
enum class ConnectionState { DISCONNECTED, ATTEMPTING, CONNECTED }
enum class PixelColor(val rgb: Int) { OFF(0), GREEN(0x00ff00), RED(0xff0000), ORANGE(0xff8000) }
enum class ButtonGesture { DOWN, SHORT, LONG }

data class PhysicalControlsConfig(
    val buttonBcm: Int = 23,
    val pixelsBcm: Int = 18,
    val order: List<Indicator> = Indicator.entries.toList(),
    val debounceMillis: Long = 50,
    val longPressMillis: Long = 1_500,
    val blinkHalfPeriodMillis: Long = 500,
    val pixelBrightness: Int = 32,
    val pixelCycles: Int = 20,
    val pixelColorOrder: String = "GRB",
) {
    init {
        require(buttonBcm in 0..27 && pixelsBcm in 0..27 && buttonBcm != pixelsBcm)
        require(order.size == 5 && order.toSet() == Indicator.entries.toSet())
        require(debounceMillis in 10..200 && longPressMillis in 500..10_000 && longPressMillis > debounceMillis)
        require(blinkHalfPeriodMillis in 100..2_000)
        require(pixelBrightness in 0..255 && pixelCycles in 8..40)
        require(pixelColorOrder.length == 3 && pixelColorOrder.toSet() == setOf('R', 'G', 'B'))
    }
}

/** Monotonic samples of an active-low, pulled-up input. No sleeping or GPIO calls here. */
class SessionButton(private val config: PhysicalControlsConfig = PhysicalControlsConfig()) {
    private var raw: Boolean? = null
    private var candidateAt = 0L
    private var stable = false
    private var armed = false
    private var downAt: Long? = null
    private var consumed = false
    private var previousAt: Long? = null

    fun reset() { raw = null; armed = false; stable = false; downAt = null; consumed = false; previousAt = null }

    fun sample(high: Boolean, now: Long): List<ButtonGesture> {
        require(now >= 0)
        if (previousAt?.let { now < it } == true) reset()
        previousAt = now
        val pressed = !high
        if (raw != pressed) { raw = pressed; candidateAt = now }
        val result = mutableListOf<ButtonGesture>()
        if (now - candidateAt >= config.debounceMillis) {
            if (!armed) {
                // Startup, unplug and read failures must never manufacture a press.
                if (!pressed) { armed = true; stable = false }
            } else if (pressed != stable) {
                stable = pressed
                if (pressed) {
                    downAt = candidateAt; consumed = false; result += ButtonGesture.DOWN
                } else {
                    val started = downAt
                    if (started != null && !consumed)
                        result += if (candidateAt - started >= config.longPressMillis) ButtonGesture.LONG else ButtonGesture.SHORT
                    downAt = null; consumed = true
                }
            }
        }
        val started = downAt
        if (armed && stable && pressed && started != null && !consumed && now - started >= config.longPressMillis) {
            consumed = true; result += ButtonGesture.LONG
        }
        return result
    }
}

/** Main-thread delivery; another control changing the session during a hold consumes that press. */
class PhysicalSessionControl(private val controller: SessionController) {
    private var generation: Long? = null
    fun input(gesture: ButtonGesture, now: Long) {
        val state = controller.state
        when (gesture) {
            ButtonGesture.DOWN -> generation = state.inputGeneration.takeUnless {
                state.recordingBusy || state.accountBusy || state.configurationBusy
            }
            else -> {
                val expected = generation
                generation = null
                if (expected != null && expected == state.inputGeneration) controller.physicalPress(gesture, now)
            }
        }
    }
    fun cancel() { generation = null }
}

data class PhysicalStatus(
    val connections: Map<Indicator, ConnectionState> = emptyMap(),
    val recording: Boolean = false,
    val paused: Boolean = false,
    val saved: Boolean = false,
    val pendingUploads: Long? = null,
) {
    init { require(pendingUploads == null || pendingUploads >= 0) }
    fun pixels(now: Long, config: PhysicalControlsConfig): List<PixelColor> = config.order.map { indicator ->
        if (indicator == Indicator.SESSION) when {
            recording -> PixelColor.GREEN
            paused -> PixelColor.ORANGE
            saved -> PixelColor.RED
            else -> PixelColor.OFF
        } else when (connections[indicator] ?: ConnectionState.DISCONNECTED) {
            ConnectionState.CONNECTED -> if (indicator == Indicator.WIFI && pendingUploads != 0L)
                PixelColor.ORANGE else PixelColor.GREEN
            ConnectionState.DISCONNECTED -> PixelColor.RED
            ConnectionState.ATTEMPTING -> if (now / config.blinkHalfPeriodMillis % 2 == 0L) PixelColor.ORANGE else PixelColor.OFF
        }
    }

    companion object {
        fun from(state: SessionUiState, connections: Map<Indicator, ConnectionState>, pendingUploads: Long? = null) = PhysicalStatus(
            connections.toMap(), state.active, !state.active && state.hasSession, state.sessionSaved, pendingUploads)
    }
}

/** A driver owns its verified inputs/outputs. Button-only drivers leave pixel operations inert.
 * Input provisioning must establish exclusive kernel ownership, input direction and pull-up.
 * Calls are serialized on a dedicated I/O thread; WS2812 timing is never Java bit-banging.
 */
interface PhysicalIo : AutoCloseable {
    fun open(config: PhysicalControlsConfig)
    fun buttonHigh(): Boolean
    fun pixels(colors: List<PixelColor>)
}
