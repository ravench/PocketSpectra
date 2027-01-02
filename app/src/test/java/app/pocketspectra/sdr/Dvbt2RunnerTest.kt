// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** State records of the engine -> [Dvbt2Stats]; rates of the settings. */
class Dvbt2RunnerTest {
    private fun record(vararg f: String) = f.joinToString("\u001f")

    @Test fun readsTheEnginesRecord() {
        val r = Dvbt2Runner(CoroutineScope(Dispatchers.Unconfined))
        r.handle(record("3", "32768", "19/256", "4", "1", "0", "0", "4660", "12421", "32769", "21.4", "-1250", "-12.5", "31.0", "6.1", "900", "2", "41000", "1", "22400000", "2",
            "0:0:QPSK:1/2:1:0:1:0:2;1:1:16-QAM:3/5:1:1:0:0:4;2:2:256-QAM:2/3:1:1:0:1:90;9:1:QPSK:1/2:0:0:0:0:1"))
        val s = r.stats.value
        assertTrue(s.locked)
        assertEquals("256QAM 2/3", s.mode)
        assertEquals("the common stream and the one without television cannot be chosen", listOf(1, 2), s.choices.map { it.id })
        assertEquals("16QAM 3/5", s.choices[0].mode)
        assertEquals(listOf(32768, 4, 4660, 12421, 32769, -1250, 22_400_000), listOf(s.fft, s.pilots, s.cell, s.network, s.system, s.offsetHz, s.bitrate))
        assertEquals(listOf("19/256", "DVB-T2"), listOf(s.guard, s.name))
        assertEquals(listOf(900L, 2L, 41000L, 1L), listOf(s.blocks, s.bad, s.packets, s.dropped))
        r.handle("3")
        assertEquals("a short record changes nothing", s, r.stats.value)
        // the search after another stream was chosen: the list stays
        r.handle(record("0", "0", "", "0", "0", "1", "0", "0", "0", "0", "0.0", "0", "0.0", "0.0", "0.0", "0", "0", "0", "0", "0", "-1", ""))
        assertEquals(4, r.stats.value.plps.size)
        assertEquals("", r.stats.value.mode)
        assertEquals("T2-Lite", r.stats.value.name)
    }

    @Test fun everyWidthFitsItsRate() {
        // elementary rates of the standard
        val rates = mapOf(8_000_000 to 64e6 / 7, 7_000_000 to 8e6, 6_000_000 to 48e6 / 7, 5_000_000 to 40e6 / 7, 1_700_000 to 131e6 / 71)
        for (w in Dvbt2Settings.WIDTHS) assertTrue("$w", Dvbt2Settings(widthHz = w).inputRate > 1.05 * rates.getValue(w))
        assertEquals(2_400_000, Dvbt2Settings(widthHz = 1_700_000).inputRate)
        assertEquals(36, Dvbt2Settings(594_000_000L).channel)
    }
}
