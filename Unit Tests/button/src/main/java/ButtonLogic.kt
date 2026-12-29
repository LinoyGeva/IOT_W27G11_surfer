package org.aerovision.buttontest

enum class Press { SHORT, LONG }

/** Fixture-only monotonic, active-low classifier. No Android, session uploads or sensor code. */
class ButtonLogic(val debounceMs: Long = 50, val longMs: Long = 1500) {
    init { require(debounceMs in 10..200 && longMs in 500..10000 && longMs > debounceMs) }
    private var raw: Boolean? = null
    private var candidateAt = 0L
    private var previousAt = 0L
    private var armed = false
    private var stable = false
    private var downAt: Long? = null
    private var consumed = false
    fun reset() { raw = null; armed = false; stable = false; downAt = null; consumed = false; previousAt = 0 }
    fun sample(high: Boolean, now: Long): Press? {
        require(now >= 0)
        if (now < previousAt) reset()
        previousAt = now
        val pressed = !high
        if (raw != pressed) { raw = pressed; candidateAt = now }
        if (now - candidateAt >= debounceMs) {
            if (!armed) {
                if (!pressed) { armed = true; stable = false }
            } else if (stable != pressed) {
                stable = pressed
                if (pressed) { downAt = candidateAt; consumed = false }
                else {
                    val start = downAt; downAt = null
                    if (start != null && !consumed) {
                        consumed = true
                        return if (candidateAt - start >= longMs) Press.LONG else Press.SHORT
                    }
                }
            }
        }
        val start = downAt
        if (armed && stable && pressed && start != null && !consumed && now - start >= longMs) {
            consumed = true; return Press.LONG
        }
        return null
    }
}

enum class DemoState { IDLE, RECORDING, PAUSED, SAVING, SAVED }

/** Explicitly synthetic session/counter; never a training session or sensor measurement. */
class DemoSession(private val id: () -> String = { java.util.UUID.randomUUID().toString() }) {
    var state = DemoState.IDLE; private set
    var sessionId: String? = null; private set
    var samples = 0; private set
    fun syntheticSample() { if (state == DemoState.RECORDING) samples++ }
    fun input(press: Press): Boolean {
        if (state == DemoState.SAVING) return false
        if (press == Press.LONG) {
            if (state in listOf(DemoState.RECORDING, DemoState.PAUSED)) { state = DemoState.SAVING; return true }
        } else when (state) {
            DemoState.IDLE, DemoState.SAVED -> { sessionId = id(); samples = 0; state = DemoState.RECORDING }
            DemoState.RECORDING -> state = DemoState.PAUSED
            DemoState.PAUSED -> state = DemoState.RECORDING
            else -> Unit
        }
        return false
    }
    fun saved(success: Boolean) { check(state == DemoState.SAVING); state = if (success) DemoState.SAVED else DemoState.PAUSED }
}
