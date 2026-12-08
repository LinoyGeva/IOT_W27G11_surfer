package org.aerovision.hub.garmin_hrm

import java.util.UUID

data class HeartRateReading(
    val bpm: Int,
    val contactDetected: Boolean?,
    val energyExpendedKj: Int?,
    val rrIntervalsMs: List<Double>,
)

/** Kotlin port of the Garmin fixture's flag-aware SIG 0x2A37 decoder. */
object HeartRateProtocol {
    val SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
    val MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")

    fun decode(bytes: ByteArray): HeartRateReading? {
        if (bytes.isEmpty()) return null
        val flags = bytes[0].toInt() and 0xff
        var offset = 1
        fun take(size: Int): Int? {
            if (offset + size > bytes.size) return null
            var value = 0
            repeat(size) { value = value or ((bytes[offset++].toInt() and 0xff) shl (8 * it)) }
            return value
        }
        val bpm = take(if (flags and 1 != 0) 2 else 1) ?: return null
        val contact = if (flags and 4 != 0) flags and 2 != 0 else null
        val energy = if (flags and 8 != 0) take(2) ?: return null else null
        val rr = mutableListOf<Double>()
        if (flags and 16 != 0) {
            if (offset == bytes.size) return null
            while (offset < bytes.size) rr += (take(2) ?: return null) * 1000.0 / 1024.0
        }
        if (offset != bytes.size) return null
        return HeartRateReading(bpm, contact, energy, rr)
    }
}
