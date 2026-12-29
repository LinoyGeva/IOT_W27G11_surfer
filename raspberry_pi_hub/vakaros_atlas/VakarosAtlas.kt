package org.aerovision.hub.vakaros_atlas

import android.content.Context
import org.aerovision.hub.BleProfile
import org.aerovision.hub.BleSensorConnection

class VakarosAtlas(context: Context, status: (String) -> Unit, clear: () -> Unit,
                   reading: (AtlasSample, Long) -> Unit) {
    private val connection = BleSensorConnection(context, profile, status, clear) { channel, bytes, receivedMs ->
        val sample = AtlasProtocol.decode(channel, bytes)
        if (sample != null) reading(sample, receivedMs)
        sample != null
    }
    val connectionState get() = connection.connectionState
    fun start(address: String) = connection.start(address)
    fun stop() = connection.stop()

    companion object {
        val profile get() = BleProfile(AtlasProtocol.SERVICE, listOf(AtlasProtocol.MAIN, AtlasProtocol.AUX),
            AtlasProtocol.COMMAND, AtlasProtocol.activation())
    }
}
