package org.aerovision.hub.garmin_hrm

import android.content.Context
import org.aerovision.hub.BleProfile
import org.aerovision.hub.BleSensorConnection

class GarminHrm(context: Context, status: (String) -> Unit, clear: () -> Unit,
                reading: (HeartRateReading, Long) -> Unit) {
    private val connection = BleSensorConnection(context,
        BleProfile(HeartRateProtocol.SERVICE, listOf(HeartRateProtocol.MEASUREMENT)), status, clear,
    ) { channel, bytes, receivedMs ->
        val sample = if (channel == HeartRateProtocol.MEASUREMENT) HeartRateProtocol.decode(bytes) else null
        if (sample != null) reading(sample, receivedMs)
        sample != null
    }
    val connectionState get() = connection.connectionState
    fun start(address: String) = connection.start(address)
    fun stop() = connection.stop()
}
