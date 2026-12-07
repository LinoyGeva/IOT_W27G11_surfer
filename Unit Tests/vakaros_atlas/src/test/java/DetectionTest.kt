package org.aerovision.vakarostest

import org.junit.Assert.*
import org.junit.Test

// Synthetic input; physical reception and value agreement are checked separately.
class DetectionTest {
    @Test fun detection() {
        assertTrue(AtlasProtocol.atlasHint("ATLAS270EF", emptyList()))
        assertTrue(AtlasProtocol.atlasHint(null, listOf(AtlasProtocol.SERVICE)))
        assertFalse(AtlasProtocol.atlasHint(null, emptyList()))
        assertFalse(AtlasProtocol.atlasHint("Other sensor", emptyList()))
    }
}
