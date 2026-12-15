// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.Demod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The own range of the channel search: which channels it visits (edges, raster, a raster with an
 * offset), what it refuses and why, how the channels fall into stick windows, the estimate of one
 * pass and the stored form. Synthetic frequencies only.
 */
class VoiceRangeTest {
    @Before fun german() = app.pocketspectra.i18n.I18n.setForTest("de", emptyMap())

    @Test fun channelsIncludeBothEdgesOnTheRaster() {
        val ch = VoiceRange.channels(430_000_000, 430_500_000, 12_500)
        assertEquals(41, ch.size)
        assertEquals(430_000_000L, ch.first())
        assertEquals(430_500_000L, ch.last())
        assertTrue(ch.zipWithNext().all { (a, b) -> b - a == 12_500L })
        assertEquals(41L, VoiceRange.count(430_000_000, 430_500_000, 12_500))
    }

    @Test fun anEndBesideTheRasterIsNotPassed() {
        val ch = VoiceRange.channels(430_000_000, 430_030_000, 12_500)
        assertEquals(listOf(430_000_000L, 430_012_500L, 430_025_000L), ch)
    }

    @Test fun theStartSetsTheGrid() {
        // a 12.5 kHz raster shifted by 6.25 kHz: entered as its first channel
        val ch = VoiceRange.channels(430_006_250, 430_100_000, 12_500)
        assertEquals(430_006_250L, ch.first())
        assertEquals(430_093_750L, ch.last())
        assertTrue(ch.all { (it - 430_006_250L) % 12_500 == 0L })
        assertEquals(17, VoiceRange.channels(430_000_000, 430_100_000, 6_250).size)
        assertEquals(5, VoiceRange.channels(430_000_000, 430_100_000, 25_000).size)
    }

    @Test fun nothingForAnEmptyRange() {
        assertEquals(emptyList<Long>(), VoiceRange.channels(430_500_000, 430_000_000, 12_500))
        assertEquals(emptyList<Long>(), VoiceRange.channels(430_000_000, 430_500_000, 0))
        assertEquals(listOf(430_000_000L), VoiceRange.channels(430_000_000, 430_000_000, 12_500))
    }

    @Test fun validationMessages() {
        assertNull(VoiceRange.check(430_000_000, 430_500_000, 12_500))
        assertEquals("In MHz eingeben, z. B. 430,000.", VoiceRange.check(null, 430_500_000, 12_500))
        assertEquals("In MHz eingeben, z. B. 430,000.", VoiceRange.check(430_000_000, null, 12_500))
        assertEquals("Stick-Bereich: 24 bis 1766 MHz.", VoiceRange.check(20_000_000, 30_000_000, 12_500))
        assertEquals("Stick-Bereich: 24 bis 1766 MHz.", VoiceRange.check(1_760_000_000, 1_770_000_000, 12_500))
        assertEquals("Ende muss über dem Anfang liegen.", VoiceRange.check(430_500_000, 430_000_000, 12_500))
        assertEquals("Ende muss über dem Anfang liegen.", VoiceRange.check(430_000_000, 430_000_000, 12_500))
        assertEquals("Raster wählen.", VoiceRange.check(430_000_000, 430_500_000, 10_000))
        assertEquals(
            "Höchstens 2000 Kanäle: Bereich kleiner oder Raster gröber.",
            VoiceRange.check(430_000_000, 450_000_000, 6_250),
        )
        // the bound itself: 2000 channels pass, one more does not
        assertNull(VoiceRange.check(430_000_000, 430_000_000 + 1_999L * 12_500, 12_500))
        assertTrue(VoiceRange.check(430_000_000, 430_000_000 + 2_000L * 12_500, 12_500) != null)
        // the edges of the tuner range themselves are allowed
        assertNull(VoiceRange.check(VoiceRange.MIN_HZ, VoiceRange.MIN_HZ + 1_000_000, 25_000))
        assertNull(VoiceRange.check(VoiceRange.MAX_HZ - 1_000_000, VoiceRange.MAX_HZ, 25_000))
    }

    @Test fun channelsAreGroupedIntoStickWindows() {
        val r = VoiceRange(430_000_000, 440_000_000, 12_500)
        val chs = VoiceRange.channels(r.from, r.to, r.raster).map { ScanChannel(it, Demod.NFM, 12_500) }
        val windows = planScanWindows(chs, NativeSdr.RATE_ANALOG)
        // every channel in exactly one window, many channels per retune
        assertEquals(chs.map { it.freq }.sorted(), windows.flatMap { w -> w.channels.map { it.freq } }.sorted())
        assertTrue("${windows.size} windows for ${chs.size} channels", windows.size in 8..20)
        assertTrue(windows.all { it.channels.isNotEmpty() } && chs.size / windows.size > 40)
        // each channel lies inside its window and away from the centre (DC spike) and the band edges
        for (w in windows) for (c in w.channels) assertTrue(kotlin.math.abs(c.freq - w.center) in 151_000L until 667_000L)
        assertEquals(windows.size, VoiceRange.windows(r))
        // a narrow range needs one window
        assertEquals(1, VoiceRange.windows(VoiceRange(430_000_000, 430_500_000, 12_500)))
    }

    /** A range ending at the top of the tuner: no stick centre above MAX_FREQ_HZ, every channel still in a window. */
    @Test fun windowsNeverTunePastTheTuner() {
        for (from in listOf(VoiceRange.MAX_HZ - 2_000_000, VoiceRange.MAX_HZ - 500_000, VoiceRange.MAX_HZ - 100_000)) {
            val chs = VoiceRange.channels(from, VoiceRange.MAX_HZ, 12_500).map { ScanChannel(it, Demod.NFM, 12_500) }
            val windows = planScanWindows(chs, NativeSdr.RATE_ANALOG)
            assertTrue("centre above the tuner from $from", windows.all { it.center <= VoiceRange.MAX_HZ })
            assertEquals(chs.map { it.freq }, windows.flatMap { w -> w.channels.map { it.freq } }.sorted())
            for (w in windows) for (c in w.channels) assertTrue(kotlin.math.abs(c.freq - w.center) in 151_000L until 667_000L)
        }
        // a fixed band far below keeps its windows (centre 666 kHz above the first channel)
        val low = planScanWindows(listOf(ScanChannel(438_000_000, Demod.NFM, 12_500)), NativeSdr.RATE_ANALOG)
        assertEquals(438_666_000L, low.single().center)
    }

    @Test fun passEstimate() {
        val r = VoiceRange(430_000_000, 440_000_000, 12_500)
        val w = VoiceRange.windows(r)
        assertEquals(w * VoiceRange.WINDOW_MS, VoiceRange.passMs(r, network = false))
        assertEquals(w * VoiceRange.WINDOW_NET_MS, VoiceRange.passMs(r, network = true))
        assertEquals(
            "41 Kanäle · 1 Stick-Fenster · Durchlauf ohne Funde ca. 0,2 s",
            VoiceRange.summary(VoiceRange(430_000_000, 430_500_000, 12_500), network = false),
        )
    }

    @Test fun storedFormRoundTrip() {
        val r = VoiceRange(430_006_250, 430_500_000, 6_250)
        assertEquals(r, VoiceRange.decode(r.encode()))
        assertNull(VoiceRange.decode(null))
        assertNull(VoiceRange.decode(""))
        assertNull(VoiceRange.decode("430000000,abc,12500"))
        assertNull(VoiceRange.decode("430500000,430000000,12500"))  // not searchable: not used
    }

    @Test fun defaultFollowsTheModeAndStaysInRange() {
        assertEquals(VoiceRange(430_000_000, 431_000_000, 12_500), VoiceRange.default(VoiceMode.DMR, 430_000_000))
        assertEquals(6_250, VoiceRange.default(VoiceMode.DPMR, 430_000_000).raster)
        assertEquals(12_500, VoiceRange.default(VoiceMode.M17, 430_000_000).raster)
        for (f in listOf(0L, 10_000_000L, 2_000_000_000L)) {
            val d = VoiceRange.default(VoiceMode.DMR, f)
            assertNull("default from $f", VoiceRange.check(d.from, d.to, d.raster))
        }
    }
}
