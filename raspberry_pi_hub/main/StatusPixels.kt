package org.aerovision.hub

interface StatusPixelOutput : AutoCloseable {
    fun open(config: PhysicalControlsConfig)
    fun pixels(colors: List<PixelColor>)
}

/** Independent from button/session handling: a pixel fault latches only this output off. */
class StatusPixelLoop(
    private val output: StatusPixelOutput,
    private val config: PhysicalControlsConfig,
    private val status: () -> PhysicalStatus,
    private val failed: (Exception) -> Unit,
) : AutoCloseable {
    private var opened = false
    private var closed = false
    private var previous: List<PixelColor>? = null

    fun open(): Boolean {
        check(!opened && !closed)
        try {
            output.open(config)
            opened = true
        } catch (error: Exception) {
            shutdown(reportFailure = false)
            failed(error)
        }
        return opened && !closed
    }

    fun tick(now: Long) {
        if (!opened || closed) return
        try {
            val colors = status().pixels(now, config)
            if (colors != previous) {
                output.pixels(colors)
                previous = colors
            }
        } catch (error: Exception) {
            shutdown(reportFailure = false)
            failed(error)
        }
    }

    override fun close() = shutdown(reportFailure = true)

    private fun shutdown(reportFailure: Boolean) {
        if (closed) return
        closed = true
        var error: Exception? = null
        if (opened) try { output.pixels(List(5) { PixelColor.OFF }) }
        catch (failure: Exception) { error = failure }
        try { output.close() } catch (failure: Exception) { if (error == null) error = failure }
        if (reportFailure) error?.let(failed)
    }
}

class SmiStatusPixels : StatusPixelOutput {
    private var handle = 0L
    private lateinit var config: PhysicalControlsConfig

    override fun open(config: PhysicalControlsConfig) {
        check(handle == 0L)
        this.config = config
        try {
            handle = NativeStatusPixels.open(config.pixelsBcm, config.pixelCycles,
                "/data/misc/aerovision-pixels/ready")
        } catch (error: LinkageError) {
            throw java.io.IOException("SMI native library unavailable; rebuild with physicalPixelsEnabled=true", error)
        }
    }

    override fun pixels(colors: List<PixelColor>) {
        check(handle != 0L)
        val rgb = colors.map { scalePixel(it.rgb, config.pixelBrightness) }.toIntArray()
        val frame = SmiWaveform.encode(rgb, config.pixelsBcm, config.pixelCycles, config.pixelColorOrder)
        deliverSmiFrame(frame) { NativeStatusPixels.write(handle, it) }
    }

    override fun close() {
        val old = handle
        handle = 0
        if (old != 0L) NativeStatusPixels.close(old)
    }
}
