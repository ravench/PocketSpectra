// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** State records of the engine -> [DvbtStats]; rates and channels of the settings. */
class DvbtRunnerTest {
    @Test fun readsTheEnginesRecord() {
        val r = DvbtRunner(CoroutineScope(Dispatchers.Unconfined))
        r.handle(listOf("2", "2048", "32", "4", "2", "0", "2", "-1", "14.5", "-61000", "-100.0", "12.4", "4429", "7", "31", "5").joinToString("\u001f"))
        val s = r.stats.value
        assertEquals("16QAM 1/2 + 3/4", s.mode)
        assertEquals(listOf(2, 2048, 32, -1, -61000), listOf(s.stage, s.fft, s.guard, s.cell, s.offsetHz))
        assertEquals(listOf(4429L, 7L, 31L, 5L), listOf(s.packets, s.bad, s.corrected, s.dropped))
        r.handle("3")
        assertEquals("a short record changes nothing", s, r.stats.value)
    }

    @Test fun everyWidthFitsItsRate() {
        for (w in DvbtSettings.WIDTHS) DvbtSettings(widthHz = w).let {
            assertTrue("$w", it.inputRate >= 8.0 / 7 * w)
            assertTrue("$w stays in the flat part", it.offset + w / 2 <= (if (w <= DvbtSettings.STICK_WIDTH) 0.42 else 0.4) * it.inputRate)
        }
    }

    @Test fun channelsAndFrequencies() {
        assertEquals(474_000_000L, DvbtSettings.channelHz(21))
        assertEquals(690_000_000L, DvbtSettings.channelHz(48))
        assertEquals(36, DvbtSettings(594_000_000L).channel)
        assertEquals(null, DvbtSettings(594_100_000L).channel)
        assertEquals(null, DvbtSettings(594_000_000L, 7_000_000).channel)
    }
}
