package org.aerovision.hub

import org.junit.Assert.*
import org.junit.Test

class ProvisioningWireTest {
    private fun frame(bytes: ByteArray) = byteArrayOf(1, bytes.size.toByte(), (bytes.size shr 8).toByte()) + bytes

    @Test fun commandSurvivesEveryFragmentBoundaryIncludingUtf8AndOneByteHeaders() {
        val bytes = "{\"ssid\":\"תחרות é\"}".toByteArray(Charsets.UTF_8)
        val message = frame(bytes)
        for (size in 1..message.size) {
            val reader = ProvisioningFrames()
            var result: ProvisioningAction? = null
            message.toList().chunked(size).forEach { chunk -> result = reader.accept(chunk.toByteArray(), 1) }
            assertArrayEquals(bytes, (result as ProvisioningAction.Command).bytes)
            assertFalse(result.toString().contains("ssid"))
            assertFalse(reader.pending)
        }
    }

    @Test fun rejectsOverflowTrailingMessagesTimeoutAndUnknownOpcodesThenCanRestart() {
        val reader = ProvisioningFrames()
        for (bytes in listOf(byteArrayOf(), byteArrayOf(5), byteArrayOf(1, 0, 0), byteArrayOf(3),
            frame(byteArrayOf(65)) + byteArrayOf(0), byteArrayOf(1, 1, 16))) {
            assertThrows(IllegalArgumentException::class.java) { reader.accept(bytes, 0) }
            assertFalse(reader.pending)
        }
        reader.accept(byteArrayOf(1), 0)
        assertThrows(IllegalArgumentException::class.java) { reader.accept(byteArrayOf(2), ProvisioningWire.FRAME_TIMEOUT_MS + 1) }
        assertEquals(ProvisioningAction.Snapshot, reader.accept(byteArrayOf(2), 50_000))
        assertEquals(ProvisioningAction.Seek(1025), reader.accept(byteArrayOf(3, 1, 4), 50_000))
    }

    @Test fun pageSnapshotsStayStableAcrossStatusChangesAndGattOffsetReads() {
        val bytes = ByteArray(8192) { (it % 251).toByte() }
        for (mtu in listOf(23, 185, 517)) {
            val pages = ProvisioningPages()
            pages.capture(bytes)
            val expected = bytes.copyOf()
            bytes[0] = (bytes[0] + 1).toByte() // Original buffer cannot mutate an in-flight snapshot.
            var cursor = 0
            val reconstructed = mutableListOf<Byte>()
            while (cursor < expected.size) {
                pages.seek(cursor)
                val page = mutableListOf<Byte>()
                while (true) {
                    val chunk = pages.read(page.size, mtu)
                    page.addAll(chunk.toList())
                    if (chunk.size < mtu - 1) break
                }
                val data = page.toByteArray()
                assertEquals(1, data[0].toInt())
                assertEquals(expected.size, ProvisioningWire.u16(data, 1))
                assertEquals(cursor, ProvisioningWire.u16(data, 3))
                assertTrue(data.size <= 512)
                reconstructed.addAll(data.drop(5)); cursor += data.size - 5
            }
            assertArrayEquals(expected, reconstructed.toByteArray())
        }
    }

    @Test fun pageBoundsAndReadsBeforeCaptureFailWithoutPartialData() {
        val pages = ProvisioningPages()
        assertThrows(IllegalArgumentException::class.java) { pages.read(0, 23) }
        assertThrows(IllegalArgumentException::class.java) { pages.capture(ByteArray(8193)) }
        pages.capture(byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java) { pages.seek(1) }
        assertThrows(IllegalArgumentException::class.java) { pages.read(7, 23) }
        assertEquals(0, pages.read(6, 23).size)
    }
}
