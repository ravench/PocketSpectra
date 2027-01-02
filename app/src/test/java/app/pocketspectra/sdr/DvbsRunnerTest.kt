// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.ui.withLo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** State records of the engine -> [DvbsStats] and [TsInfo]; frequencies behind a converter. */
class DvbsRunnerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private fun rec(vararg f: Any) = f.joinToString("\u001f")

    @Test fun receiverState() {
        val r = DvbsRunner(scope)
        r.handle(rec(2, 1, "QPSK 3/4", 0, 0, 1, 35, 250000, -12345, -3.5, 12.25, 5.35, 0.00123, 0, 400, 2, 77, 398, 10, 1, -1, 345000))
        val s = r.stats.value
        assertTrue(s.locked && s.inverted && !s.pilots)
        assertEquals(listOf<Any>(1, "QPSK 3/4", 35, 250_000, -12_345, 400L, 2L, 77L, 398L, 10L, 345_000), listOf<Any>(s.standard, s.mode, s.rolloff, s.symbolRate, s.offsetHz, s.frames, s.badFrames, s.corrected, s.packets, s.dropped, s.bitrate))
        assertEquals(12.25f, s.merDb, 0f)
        r.handle("2\u001f1")
        assertEquals("a cut-off record changes nothing", s, r.stats.value)
    }

    @Test fun playerState() {
        val t = TsRunner(scope)
        t.handle(rec(5000, 3, 0, 1_500_000, 7, "Netz", "H.265", 720, 576, 64, 45, "25.0", "AC-3", 0, 0, 0) + "\u001e" + rec(7, "Prüfbild", "Relais", 0, "H.265", "AC-3") + "\u001e" + rec(8, "", "", 1, "H.264", ""))
        val i = t.info.value
        assertEquals("Prüfbild", i.current!!.name)
        assertEquals(2, i.services.size)
        assertTrue(i.services[1].scrambled && !i.softVideo)
        assertEquals("16:9 picture with wide pixels", 16f / 9f, i.aspect, 0.01f)
        assertEquals("no picture yet", 16f / 9f, TsInfo().aspect, 0.01f)
        t.handle("")
        assertEquals(i, t.info.value)
        assertNull(TsInfo().current)
    }

    @Test fun converter() {
        val s = DvbsSettings(freq = 10_492_500_000L)
        assertEquals(742_500_000L, s.ifHz)
        val direct = withLo(s, 0)
        assertEquals(742_500_000L, direct.freq)
        assertEquals(742_500_000L, direct.ifHz)
        assertEquals(s, withLo(direct, 9_750_000_000L))
        assertTrue(DvbsSettings(freq = 3_800_000_000L, loHz = 5_150_000_000L).let { it.mirrored && it.ifHz == 1_350_000_000L })
    }

    /** Input rates the engine can have: from 6 MS/s a HackRF's own, below at least half of its lowest; the signal fits with its slopes. */
    @Test fun inputRates() {
        for (r in listOf(0, 20_000, 333_000, 1_500_000, 2_000_000, 3_000_000, 4_000_000, 5_000_000, 6_000_000, 8_000_000, 10_000_000, 13_000_000)) for (wide in listOf(false, true)) {
            val s = DvbsSettings(symbolRate = r)
            val fs = s.inputRate(wide)
            assertTrue("$r $wide $fs", if (wide) fs <= 20_000_000 && (r == 0 || fs >= 1.45 * r) else fs == 2_400_000 || fs == 2_800_000)
            val off = s.offset(wide)
            assertTrue("$r $wide $off", off == 0 || (off >= 0.6 * r && off + 0.7 * r < 0.42 * fs))
        }
    }
}
