// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.rtty.DominoDecoder.Family
import app.pocketspectra.rtty.DominoDecoder.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DominoEX and Thor: presets, kinds and speeds. */
class DominoBandsTest {
    @Test fun presets() {
        for (b in DominoBands.HAM) assertEquals(b, DominoBands.bandAt(b.freq))
        assertEquals("20 m", DominoBands.bandAt(DominoSettings().freq)?.band)
        assertNull(DominoBands.bandAt(14_090_000))
    }

    @Test fun speedStaysWithTheKind() {
        assertEquals(Mode.THOR_16, DominoBands.inFamily(Family.THOR, Mode.DOMINO_16))
        assertEquals(Mode.FEC_8, DominoBands.inFamily(Family.DOMINO_FEC, Mode.THOR_8))
        assertEquals(Mode.THOR_11, DominoBands.inFamily(Family.THOR, Mode.DOMINO_88))
        assertEquals(Mode.DOMINO_11, DominoBands.inFamily(Family.DOMINO, Mode.THOR_50X1))
        for (f in Family.entries) assertEquals("speeds of $f differ", DominoBands.speeds(f).size, DominoBands.speeds(f).map { it.speed }.toSet().size)
    }

    @Test fun modeByItsName() {
        for (m in Mode.entries) assertEquals(m, DominoBands.modeOf(m.name))
        assertEquals(Mode.DOMINO_11, DominoBands.modeOf(null))
        assertEquals(Mode.DOMINO_11, DominoBands.modeOf("?"))
    }

    /** The receiver passes 1800 Hz. */
    @Test fun allFitTheReceiver() = assertTrue(Mode.entries.all { it.bandwidth() <= TextRunner.BANDWIDTH })
}
