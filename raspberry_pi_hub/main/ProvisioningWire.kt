package org.aerovision.hub

import java.io.ByteArrayOutputStream
import java.util.UUID

/** Application framing, independent of ATT MTU and Android callbacks. No credential diagnostics. */
object ProvisioningWire {
    val SERVICE: UUID = UUID.fromString("47b10001-76c1-4d45-a4e4-66a8ea62d185")
    val INFO: UUID = UUID.fromString("47b10002-76c1-4d45-a4e4-66a8ea62d185")
    val STATE: UUID = UUID.fromString("47b10003-76c1-4d45-a4e4-66a8ea62d185")
    val COMMAND: UUID = UUID.fromString("47b10004-76c1-4d45-a4e4-66a8ea62d185")
    const val MAX_REPLY_BYTES = 8192
    const val PAGE_BYTES = 384
    const val FRAME_TIMEOUT_MS = 30_000L
    fun u16(bytes: ByteArray, offset: Int) = (bytes[offset].toInt() and 255) or ((bytes[offset + 1].toInt() and 255) shl 8)
}

sealed interface ProvisioningAction {
    class Command(val bytes: ByteArray) : ProvisioningAction { override fun toString() = "Command([redacted])" }
    data class Diagnostics(val after: Long) : ProvisioningAction
    data object Snapshot : ProvisioningAction
    data class Seek(val offset: Int) : ProvisioningAction
}

class ProvisioningFrames {
    private val buffer = ByteArrayOutputStream()
    private var startedAt = 0L
    val pending: Boolean get() = buffer.size() > 0
    fun reset() { buffer.reset() }
    fun accept(fragment: ByteArray, nowMs: Long): ProvisioningAction? {
        try {
            require(fragment.isNotEmpty())
            if (buffer.size() > 0) require(nowMs - startedAt in 0..ProvisioningWire.FRAME_TIMEOUT_MS)
            if (buffer.size() == 0) {
                when (fragment[0].toInt()) {
                    4 -> { require(fragment.size == 5)
                        val after = (0..3).fold(0L) { value, n -> value or ((fragment[n + 1].toLong() and 255) shl (n * 8)) }
                        require(after <= 1_000_000_000)
                        return ProvisioningAction.Diagnostics(after)
                    }
                    2 -> { require(fragment.size == 1); return ProvisioningAction.Snapshot }
                    3 -> { require(fragment.size == 3); return ProvisioningAction.Seek(ProvisioningWire.u16(fragment, 1)) }
                    1 -> startedAt = nowMs
                    else -> error("Invalid frame")
                }
            }
            require(buffer.size() + fragment.size <= WifiProvisioning.MAX_COMMAND_BYTES + 3)
            buffer.write(fragment)
            val bytes = buffer.toByteArray()
            if (bytes.size < 3) return null
            val length = ProvisioningWire.u16(bytes, 1)
            require(length in 1..WifiProvisioning.MAX_COMMAND_BYTES && bytes.size <= length + 3)
            if (bytes.size < length + 3) return null
            reset()
            return ProvisioningAction.Command(bytes.copyOfRange(3, bytes.size))
        } catch (_: Exception) { reset(); throw IllegalArgumentException("Invalid provisioning frame") }
    }
}

/** Freeze one reply while Android/Chrome perform offset reads of <=512-byte attributes. */
class ProvisioningPages {
    private var bytes = byteArrayOf()
    private var cursor = 0
    fun capture(reply: ByteArray) {
        require(reply.size in 1..ProvisioningWire.MAX_REPLY_BYTES)
        bytes = reply.copyOf(); cursor = 0
    }
    fun seek(offset: Int) { require(offset in bytes.indices); cursor = offset }
    fun read(offset: Int, mtu: Int): ByteArray {
        require(bytes.isNotEmpty() && mtu >= 23)
        val data = bytes.copyOfRange(cursor, minOf(cursor + ProvisioningWire.PAGE_BYTES, bytes.size))
        val page = byteArrayOf(1, bytes.size.toByte(), (bytes.size shr 8).toByte(), cursor.toByte(), (cursor shr 8).toByte()) + data
        require(offset in 0..page.size)
        return page.copyOfRange(offset, minOf(page.size, offset + mtu - 1))
    }
}
