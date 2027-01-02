// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MT63 presets, and that the widest signal lies within the receiver's filter. */
class Mt63BandsTest {
    @Test fun presets() {
        for (b in Mt63Bands.HAM) assertEquals(b, Mt63Bands.bandAt(b.freq))
        assertEquals("20 m", Mt63Bands.bandAt(Mt63Settings().freq)?.band)
        assertNull(Mt63Bands.bandAt(14_074_000))
        assertTrue(Mt63Settings().bandwidth in Mt63Bands.BANDWIDTHS)
    }

    @Test fun widestSignalFitsTheFilter() {
        assertEquals(14_108_500L, Mt63Bands.dialHz(14_110_000))
        val half = Mt63Bands.BANDWIDTHS.max() / 2
        assertTrue(Mt63Bands.AUDIO_CENTER - half > 100)
        assertTrue(Mt63Bands.AUDIO_CENTER + half < 100 + Mt63Bands.FILTER)
    }
}
