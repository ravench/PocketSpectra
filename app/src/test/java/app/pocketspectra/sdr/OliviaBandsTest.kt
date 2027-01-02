// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Olivia presets and the names of the kinds. */
class OliviaBandsTest {
    @Test fun presets() {
        for (b in OliviaBands.HAM) {
            assertEquals(b, OliviaBands.bandAt(b.freq))
            assertTrue(b.kind in OliviaBands.KINDS)
        }
        assertEquals("20 m", OliviaBands.bandAt(OliviaSettings().freq)?.band)
        assertNull(OliviaBands.bandAt(14_090_000))
    }

    @Test fun kindByItsLabel() {
        for (k in OliviaBands.KINDS) assertEquals(k, OliviaBands.kindOf(k.label))
        assertEquals("8/250", OliviaBands.kindOf(null).label)
        assertEquals("8/250", OliviaBands.kindOf("3/77").label)
    }
}
