package org.aerovision.vakarostest

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

// Protocol source: sensor_understanding/vakaros_atlas/README.md.
object AtlasProtocol {
    val SERVICE: UUID = uuid("0001")
    val COMMAND: UUID = uuid("0002")
    val MAIN: UUID = uuid("0003")
    val AUX: UUID = uuid("0005")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    fun activation() = byteArrayOf(0x02, 0x09, 0x01)
    private fun uuid(part: String) = UUID.fromString("ac51$part-0000-5a11-0076-616b61726f73")

    // A hint for the picker, never an identity check or automatic selection.
    fun atlasHint(name: String?, services: List<UUID>): Boolean =
        name?.contains("atlas", ignoreCase = true) == true || SERVICE in services

    fun signed(raw: Float): Float = (((raw.toDouble() + 180) % 360 + 360).rem(360) - 180).toFloat()

    fun fresh(receivedMs: Long?, nowMs: Long): Boolean =
        receivedMs != null && nowMs - receivedMs in 0L until 2_000L

    fun decode(channel: UUID, bytes: ByteArray): AtlasSample? {
        if (channel != MAIN || bytes.size < 28 || bytes[0] != 0x02.toByte() || bytes[1] != 0x0a.toByte()) return null
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val trim = data.getFloat(20)
        val heel = data.getFloat(24)
        if (!trim.isFinite() || !heel.isFinite()) return null
        val lat = data.getFloat(8).takeIf { it.isFinite() && it in -90f..90f }
        val lon = data.getFloat(12).takeIf { it.isFinite() && it in -180f..180f }
        return AtlasSample(trim, heel, lat, lon,
            if (bytes.size >= 32) data.getFloat(28).takeIf { it.isFinite() && it >= 0f } else null,
            data.getFloat(16).takeIf { it.isFinite() },
            if (bytes.size >= 34) (data.getShort(32).toInt() and 0xffff).takeIf { it < 360 } else null)
    }
}

data class AtlasSample(
    val trimRaw: Float,
    val heelRaw: Float,
    val latitude: Float?,
    val longitude: Float?,
    val sogMetersPerSecond: Float?, // Offset 28; screen agreement confirmed by the user.
    val headingCandidateDegrees: Float?, // Offset 16; true/magnetic reference not established.
    val cogDegrees: Int?, // U16 LE at 32; user confirmed agreement with the Atlas COG screen.
) {
    val sogKnots: Double? get() = sogMetersPerSecond?.toDouble()?.times(3600.0 / 1852.0)
}

// One plan per connection: both CCCD acknowledgements must precede one activation.
class AtlasSetup {
    private val channels = listOf(AtlasProtocol.MAIN, AtlasProtocol.AUX)
    private var completed = 0
    var activationSent = false
        private set
    val nextSubscription: UUID? get() = channels.getOrNull(completed)
    fun subscribed(channel: UUID) {
        check(channel == nextSubscription) { "Unexpected subscription acknowledgement: $channel" }
        completed++
    }
    fun activate() {
        check(nextSubscription == null && !activationSent) { "Activation requires both subscriptions, once" }
        activationSent = true
    }
}

// Bound repeated failures; only valid telemetry or an explicit new run resets the budget.
class AtlasRetries {
    var attempt = 0
        private set
    fun nextDelayMs(): Long? = listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L).getOrNull(attempt)
        ?.also { attempt++ }
    fun reset() { attempt = 0 }
}
