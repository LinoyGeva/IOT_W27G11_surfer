package org.aerovision.ledtest

enum class Role { GLASSES, ATLAS, HR, WIFI, SESSION }
enum class Link { DISCONNECTED, SEARCHING, CONNECTED }
enum class Session { IDLE, RECORDING, PAUSED, SAVED }

/** Manual/synthetic status inputs for isolated LED testing, not production connection sources. */
data class LedInputs(val links: Map<Role, Link> = emptyMap(), val session: Session = Session.IDLE) {
    fun rgb(now: Long, brightness: Int = 32, halfPeriod: Long = 500,
            order: List<Role> = Role.entries.toList()): IntArray {
        require(now >= 0 && brightness in 0..255 && halfPeriod in 100..2000)
        require(order.size == 5 && order.toSet() == Role.entries.toSet())
        return order.map { role ->
            val color = if (role == Role.SESSION) when(session) {
                Session.IDLE -> 0; Session.RECORDING -> 0x00ff00; Session.PAUSED -> 0xff8000; Session.SAVED -> 0xff0000
            } else when(links[role] ?: Link.DISCONNECTED) {
                Link.CONNECTED -> 0x00ff00; Link.DISCONNECTED -> 0xff0000
                Link.SEARCHING -> if (now / halfPeriod % 2L == 0L) 0x00ff00 else 0
            }
            scale(color, brightness)
        }.toIntArray()
    }
}
fun scale(rgb: Int, brightness: Int): Int {
    require(brightness in 0..255)
    var result=0
    for(shift in listOf(16,8,0)) result=result or (((rgb shr shift and 255)*brightness/255) shl shift)
    return result
}

/**
 * The reviewed rpi-6.12.y SMI character driver starts DMA before copying the
 * next userspace buffer. Prime then transmit the same frame, including blackout.
 * This is fixture-specific: recheck the protocol when changing kernel drivers.
 */
fun deliverSmiFrame(frame: ShortArray, write: (ShortArray) -> Unit) {
    write(frame)
    write(frame)
}

/** WS2812 pulse samples for SMI SD10/GPIO18. Kernel DMA transfers the frame; no GPIO bit-banging. */
object SmiWaveform {
    fun encode(rgb: IntArray, gpio: Int = 18, cycles: Int = 20, order: String = "GRB"): ShortArray {
        require(rgb.size == 5 && gpio in 8..23 && cycles in 8..40)
        require(order.length == 3 && order.toSet() == setOf('R','G','B'))
        // SMI clock 125 MHz, positive setup/hold/pace values; reset margin >=400us each end.
        val reset = (50000 + cycles - 1) / cycles
        val samples = ShortArray(reset*2 + 5*24*8)
        val mask = (1 shl (gpio-8)).toShort()
        var at = reset
        for(color in rgb) for(channel in order) {
            val shift = when(channel) { 'R' -> 16; 'G' -> 8; else -> 0 }
            val value = color shr shift and 255
            for(bit in 7 downTo 0) {
                val high = if(value and (1 shl bit) == 0) 2 else 5
                repeat(8) { if(it < high) samples[at]=mask; at++ }
            }
        }
        return samples
    }
}
