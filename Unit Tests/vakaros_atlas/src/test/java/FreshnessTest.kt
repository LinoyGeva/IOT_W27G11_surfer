package org.aerovision.vakarostest

import org.junit.Assert.*
import org.junit.Test

// Synthetic input; physical reception and value agreement are checked separately.
class FreshnessTest {
    @Test fun freshness() {
        assertFalse(AtlasProtocol.fresh(null, 1_000))
        assertTrue(AtlasProtocol.fresh(1_000, 1_000))
        assertTrue(AtlasProtocol.fresh(1_000, 2_999))
        assertFalse(AtlasProtocol.fresh(1_000, 3_000))
        assertFalse(AtlasProtocol.fresh(1_000, 999))
    }
}
