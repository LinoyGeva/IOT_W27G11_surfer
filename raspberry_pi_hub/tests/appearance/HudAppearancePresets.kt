package org.aerovision.hub

data class HudAppearancePreset(val name: String, val argb: Int, val brightness: Int) {
    init { require(brightness in 1..255) }
}

/** Hardware brightness values use the SDK's raw 1–255 scale, not perceptual percentages. */
object HudAppearancePresets {
    const val CYCLE_INTERVAL_MILLIS = 12_000L

    fun create(originalBrightness: Int): List<HudAppearancePreset> = listOf(
        HudAppearancePreset("Green · reference", 0xff00ff00.toInt(), originalBrightness.coerceIn(1, 255)),
        HudAppearancePreset("Green", 0xff00ff00.toInt(), if (originalBrightness == 64) 32 else 64),
        HudAppearancePreset("White", 0xffffffff.toInt(), 64),
        HudAppearancePreset("White", 0xffffffff.toInt(), 112),
        HudAppearancePreset("Warm white", 0xffffe0b2.toInt(), 80),
        HudAppearancePreset("Cyan", 0xff00ffff.toInt(), 64),
        HudAppearancePreset("Cyan", 0xff00ffff.toInt(), 112),
        HudAppearancePreset("Amber", 0xffffbf00.toInt(), 80),
    )
}
