package org.aerovision.hub

import org.junit.Assert.*
import org.junit.Test

class HudAppearancePresetsTest {
    @Test fun comparisonHasEightDistinctValidColorBrightnessPairs() {
        for (reference in listOf(1, 64, 128, 255)) {
            val presets = HudAppearancePresets.create(reference)
            assertEquals(8, presets.size)
            assertEquals(8, presets.map { it.argb to it.brightness }.toSet().size)
            assertTrue(presets.map { it.argb }.toSet().size >= 5)
            assertTrue(presets.all { it.brightness in 1..255 && (it.argb ushr 24) == 255 })
            assertEquals(reference, presets.first().brightness)
        }
    }

    @Test fun referenceBrightnessIsClampedAndInvalidPresetIsRejected() {
        assertEquals(1, HudAppearancePresets.create(0).first().brightness)
        assertEquals(255, HudAppearancePresets.create(300).first().brightness)
        assertThrows(IllegalArgumentException::class.java) { HudAppearancePreset("Invalid", -1, 0) }
    }
}
