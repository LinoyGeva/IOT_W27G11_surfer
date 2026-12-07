package org.aerovision.hub.maverick

import org.aerovision.hub.BuildConfig

/** Value object for the future settings UI; no settings screen or persistence yet. */
data class HudAppearanceConfig(val colorArgb: Int, val brightness: Int) {
    init {
        require((colorArgb ushr 24) == 255) { "HUD color must be opaque" }
        require(brightness in 1..255) { "Brightness must be in the SDK's 1–255 range" }
    }

    companion object {
        fun fromParameters(color: String, brightness: Int): HudAppearanceConfig {
            require(color.matches(Regex("#[0-9a-fA-F]{6}"))) { "HUD color must be #RRGGBB" }
            return HudAppearanceConfig((0xff000000L or color.drop(1).toLong(16)).toInt(), brightness)
        }
    }
}

fun configuredHudAppearance() = HudAppearanceConfig.fromParameters(BuildConfig.HUD_COLOR, BuildConfig.HUD_BRIGHTNESS)
