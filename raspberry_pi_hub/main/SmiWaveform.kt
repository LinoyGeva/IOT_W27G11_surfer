package org.aerovision.hub

fun scalePixel(rgb: Int, brightness: Int): Int {
    require(brightness in 0..255)
    var result = 0
    for (shift in listOf(16, 8, 0)) {
        result = result or (((rgb shr shift and 255) * brightness / 255) shl shift)
    }
    return result
}

/** The reviewed SMI character driver transmits its old buffer before copying the new one. */
fun deliverSmiFrame(frame: ShortArray, write: (ShortArray) -> Unit) {
    write(frame) // Prime the kernel buffer.
    write(frame) // Transmit it, including a final blackout frame.
}

/** Hardware-clocked SMI samples, not software-timed GPIO edges. */
object SmiWaveform {
    fun encode(rgb: IntArray, gpio: Int = 18, cycles: Int = 20, order: String = "GRB"): ShortArray {
        require(rgb.size == 5 && gpio in 8..23 && cycles in 8..40)
        require(order.length == 3 && order.toSet() == setOf('R', 'G', 'B'))
        // Nominal 125MHz clock: at least 400us reset before and after pixel data.
        val reset = (50_000 + cycles - 1) / cycles
        val samples = ShortArray(reset * 2 + 5 * 24 * 8)
        val mask = (1 shl (gpio - 8)).toShort()
        var at = reset
        for (color in rgb) for (channel in order) {
            val shift = when (channel) { 'R' -> 16; 'G' -> 8; else -> 0 }
            val value = color shr shift and 255
            for (bit in 7 downTo 0) {
                val high = if (value and (1 shl bit) == 0) 2 else 5
                repeat(8) {
                    if (it < high) samples[at] = mask
                    at++
                }
            }
        }
        return samples
    }
}
