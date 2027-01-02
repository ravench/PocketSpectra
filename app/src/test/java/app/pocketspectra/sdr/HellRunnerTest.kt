// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.rtty.HellDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Hellschreiber presets, and how the printed columns become lines and pixels. */
class HellRunnerTest {
    private val rows = HellDecoder.ROWS

    /** Columns counted through: every row of column i is i + 1. */
    private fun columns(from: Int, n: Int) = ByteArray(n * rows) { ((from + it / rows) % 250 + 1).toByte() }

    @Test fun presets() {
        for (b in HellBands.HAM) assertEquals(b, HellBands.bandAt(b.freq))
        assertEquals("20 m", HellBands.bandAt(HellSettings().freq)?.band)
        assertNull(HellBands.bandAt(14_090_000))
    }

    @Test fun stripIsCutIntoLines() {
        val r = HellRunner(CoroutineScope(Dispatchers.Unconfined))
        r.print(columns(0, 200))
        assertEquals(listOf(200), r.lines.value.map { it.count })
        r.print(columns(200, 300))
        assertEquals(listOf(210, 210, 80), r.lines.value.map { it.count })
        val all = r.lines.value.fold(ByteArray(0)) { a, l -> a + l.columns }
        assertEquals(columns(0, 500).toList(), all.toList())
        r.print(columns(0, HellLine.WIDTH * (HellRunner.MAX_LINES + 3)))
        assertEquals(HellRunner.MAX_LINES, r.lines.value.size)
    }

    @Test fun printedTwiceAndContinued() {
        val r = HellRunner(CoroutineScope(Dispatchers.Unconfined))
        r.print(columns(0, 211))
        val px = r.lines.value.first().pixels(0xFF000000.toInt(), -1)
        fun ink(x: Int, y: Int) = 255 - (px[y * HellLine.WIDTH + x] and 255)
        // lower half: the column itself; upper half: the one after it, also across the end of the line
        assertEquals(1, ink(0, HellLine.HEIGHT - 1))
        assertEquals(2, ink(0, 0))
        assertEquals(210, ink(209, rows))
        assertEquals(211, ink(209, rows - 1))
        // the line being printed is white where nothing has come yet
        assertEquals(0, 255 - (r.lines.value.last().pixels(0xFF000000.toInt(), -1)[5] and 255))
    }
}
