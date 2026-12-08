package org.aerovision.hub

import org.aerovision.hub.garmin_hrm.HeartRateProtocol
import org.junit.Assert.*
import org.junit.Test

/** Synthetic packets ported from the Garmin Flutter fixture. */
class HeartRateProtocolTest {
    private fun decode(vararg bytes: Int) = HeartRateProtocol.decode(bytes.map(Int::toByte).toByteArray())

    @Test fun flagsLengthsContactAndOptionalFields() {
        assertEquals(72, decode(0, 72)!!.bpm)
        assertEquals(300, decode(1, 0x2c, 1)!!.bpm)
        assertNull(decode(2, 60)!!.contactDetected)
        assertEquals(true, decode(6, 60)!!.contactDetected)
        assertEquals(false, decode(4, 60)!!.contactDetected)
        val optional = decode(0x18, 65, 2, 1, 0, 4, 0, 2)!!
        assertEquals(258, optional.energyExpendedKj)
        assertEquals(listOf(1000.0, 500.0), optional.rrIntervalsMs)
        for (bad in listOf(intArrayOf(), intArrayOf(1, 72), intArrayOf(16, 72),
            intArrayOf(16, 72, 0), intArrayOf(0, 72, 0), intArrayOf(8, 72, 1))) {
            assertNull(decode(*bad))
        }
    }
}
