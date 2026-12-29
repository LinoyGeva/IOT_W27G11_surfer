package org.aerovision.hub

/** One serial I/O owner. A fault latches off until an explicit reopen; no phantom release. */
class PhysicalControlLoop(
    private val io: PhysicalIo,
    private val config: PhysicalControlsConfig,
    private val status: () -> PhysicalStatus,
    private val input: (ButtonGesture, Long) -> Unit,
    private val failed: (Exception) -> Unit,
) : AutoCloseable {
    private val button = SessionButton(config)
    private var opened = false
    private var closed = false
    private var previous: List<PixelColor>? = null
    fun open(): Boolean {
        check(!opened && !closed)
        try { io.open(config); opened = true } catch (error: Exception) { close(); failed(error) }
        return opened && !closed
    }
    fun tick(now: Long) {
        if (!opened || closed) return
        try {
            val events = button.sample(io.buttonHigh(), now)
            val colors = status().pixels(now, config)
            if (colors != previous) { io.pixels(colors); previous = colors }
            events.forEach { input(it, now) }
        } catch (error: Exception) { close(); failed(error) }
    }
    override fun close() {
        if (closed) return
        closed = true; button.reset()
        if (opened) runCatching { io.pixels(List(5) { PixelColor.OFF }) }
        runCatching { io.close() }
    }
}
