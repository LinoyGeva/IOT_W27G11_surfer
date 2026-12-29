package org.aerovision.hub

/** Wi-Fi on Android's default route; internet validation is not a cloud upload acknowledgement. */
enum class WifiStatus(val description: String) {
    DISCONNECTED("Wi-Fi internet unavailable"),
    CONNECTED("Wi-Fi internet available");

    companion object {
        fun fromNetwork(wifi: Boolean, validatedInternet: Boolean): WifiStatus =
            if (wifi && validatedInternet) CONNECTED else DISCONNECTED
    }
}
