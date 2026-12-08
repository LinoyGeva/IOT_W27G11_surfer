package org.aerovision.hub

import org.aerovision.hub.vakaros_atlas.AtlasProtocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

// Synthetic input; physical reception and value agreement are checked separately.
class AtlasProtocolTest {
    private fun packet(trim: Float = 45f, heel: Float = 90f, lat: Float = 32f,
                       lon: Float = 34f, sog: Float = 1.5f, heading: Float = 120f, cog: Int = 300): ByteArray =
        ByteBuffer.allocate(35).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(0, 0x02); put(1, 0x0a)
            putFloat(8, lat); putFloat(12, lon)
            putFloat(16, heading)
            putFloat(20, trim); putFloat(24, heel); putFloat(28, sog)
            putShort(32, cog.toShort())
        }.array()

    @Test fun valuesAndUnits() {
        for (angle in listOf(0f, 45f, 90f, -45f, -90f)) {
            val sample = AtlasProtocol.decode(AtlasProtocol.MAIN, packet(trim = angle, heel = -angle, lat = 0f, lon = 0f))!!
            assertEquals(angle, sample.trimRaw, 0f)
            assertEquals(-angle, sample.heelRaw, 0f)
            assertEquals(0f, sample.latitude!!, 0f)
            assertEquals(0f, sample.longitude!!, 0f)
        }
        assertEquals(-2.52f, AtlasProtocol.signed(357.48f), 0.0001f)
        for (heading in listOf(0f, 90f, 180f, 270f, 359.5f)) {
            assertEquals(heading, AtlasProtocol.decode(AtlasProtocol.MAIN, packet(heading = heading))!!.headingCandidateDegrees!!, 0f)
        }
        for (cog in listOf(0, 90, 180, 270, 300, 359)) {
            assertEquals(cog, AtlasProtocol.decode(AtlasProtocol.MAIN, packet(cog = cog))!!.cogDegrees!!)
        }
        assertNull(AtlasProtocol.decode(AtlasProtocol.MAIN, packet().copyOf(33))!!.cogDegrees)
        assertEquals(300, AtlasProtocol.decode(AtlasProtocol.MAIN, packet().copyOf(34))!!.cogDegrees!!)
        for (bad in listOf(360, 65535)) {
            val sample = AtlasProtocol.decode(AtlasProtocol.MAIN, packet(cog = bad))!!
            assertNull(sample.cogDegrees)
            assertEquals(45f, sample.trimRaw, 0f)
        }
        // One nautical mile/hour is exactly 1,852 metres / 3,600 seconds.
        val oneKnot = AtlasProtocol.decode(AtlasProtocol.MAIN, packet(sog = 1852f / 3600f))!!
        assertEquals(1852f / 3600f, oneKnot.sogMetersPerSecond!!, 0f)
        assertEquals(1.0, oneKnot.sogKnots!!, 0.000001)
        assertNull(AtlasProtocol.decode(AtlasProtocol.AUX, packet()))
        assertNull(AtlasProtocol.decode(AtlasProtocol.MAIN, packet().apply { this[1] = 0x0b }))
        for (size in 0..27) assertNull(AtlasProtocol.decode(AtlasProtocol.MAIN, packet().copyOf(size)))
        assertNull(AtlasProtocol.decode(AtlasProtocol.MAIN, packet().copyOf(28))!!.sogKnots)
        val missingGps = AtlasProtocol.decode(AtlasProtocol.MAIN, packet(lat = Float.NaN))!!
        assertNull(missingGps.latitude)
        assertEquals(45f, missingGps.trimRaw, 0f)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertNull(AtlasProtocol.decode(AtlasProtocol.MAIN, packet(trim = bad)))
            assertNull(AtlasProtocol.decode(AtlasProtocol.MAIN, packet(heel = bad)))
            assertNull(AtlasProtocol.decode(AtlasProtocol.MAIN, packet(sog = bad))!!.sogKnots)
            val noHeading = AtlasProtocol.decode(AtlasProtocol.MAIN, packet(heading = bad))!!
            assertNull(noHeading.headingCandidateDegrees)
            assertEquals(45f, noHeading.trimRaw, 0f)
        }
        assertNull(AtlasProtocol.decode(AtlasProtocol.MAIN, packet(sog = -1f))!!.sogKnots)
        assertEquals(0.0, AtlasProtocol.decode(AtlasProtocol.MAIN, packet(sog = 0f))!!.sogKnots!!, 0.0)
    }
}
