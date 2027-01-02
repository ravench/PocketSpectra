// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MFSK presets and kinds. */
class MfskBandsTest {
    @Test fun presets() {
        for (b in MfskBands.HAM) assertEquals(b, MfskBands.bandAt(b.freq))
        assertEquals("20 m", MfskBands.bandAt(MfskSettings().freq)?.band)
        assertNull(MfskBands.bandAt(14_090_000))
        // the receiver's dial for a broadcast station: 500 Hz above its carrier, which stays outside the filter
        for (f in MfskBands.RADIOGRAM) assertTrue(TextRunner.dialHz(f + MfskBands.AM_AUDIO) - f == 500L)
    }

    @Test fun kinds() {
        for (k in MfskBands.KINDS) assertEquals(k, MfskBands.kindOf(k))
        assertEquals(MfskBands.AUTO, MfskBands.kindOf(128))
    }
}
