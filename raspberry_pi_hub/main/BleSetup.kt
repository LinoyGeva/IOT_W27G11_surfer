package org.aerovision.hub

import java.util.UUID

data class BleProfile(
    val service: UUID,
    val notifications: List<UUID>,
    val command: UUID? = null,
    val activation: ByteArray = byteArrayOf(),
)

/** One serialized setup per GATT connection, including after a retry. */
class BleSetup(private val profile: BleProfile) {
    private var completed = 0
    var streaming = false
        private set
    val nextSubscription: UUID? get() = profile.notifications.getOrNull(completed)

    fun subscribed(channel: UUID) {
        check(channel == nextSubscription && !streaming) { "Unexpected subscription acknowledgement" }
        completed++
    }

    fun beginStreaming() {
        check(nextSubscription == null && !streaming) { "Subscribe all channels before activation, once" }
        streaming = true
    }
}
