// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.PI
import kotlin.random.Random

/**
 * [findSignals], [SearchProfile] and [planSearchWindows] on synthetic search spectra (4096 bins at
 * 1.92 MS/s, noise floor at -70 dB with the bin-to-bin spread of a 120 ms dwell).
 */
class SignalSearchTest {
    private val rate = 1_920_000
    private val n = NativeSdr.SEARCH_BINS
    private val binHz = rate.toDouble() / n
    private val floor = -70.0

    /** A dwell's mean and maximum: noise only so far, its bin-to-bin spread in the mean [spreadDb]. */
    private inner class Spectra(seed: Int = 1, val spreadDb: Double = 0.6) {
        val rnd = Random(seed)
        // power per bin, linear; the noise spread is added at the end
        val mean = DoubleArray(n) { 10.0.pow(floor / 10) }
        val max = DoubleArray(n) { 10.0.pow(floor / 10) }

        /** A modulated signal: -10 dB [widthHz] wide, peak [snrDb] over the floor, in the mean and/or the maximum. */
        fun signal(centreHz: Double, widthHz: Double, snrDb: Double, inMean: Boolean = true, inMax: Boolean = true) {
            // super-Gaussian: exp(-(x/s)^4) is -10 dB at x = 1.232 s
            val s = widthHz / 2 / 1.232
            val peak = 10.0.pow((floor + snrDb) / 10)
            for (k in 0 until n) {
                val x = (k - n / 2) * binHz - centreHz
                val p = peak * exp(-(x / s).pow(4))
                if (inMean) mean[k] += p
                if (inMax) max[k] += p
            }
        }

        /** An unmodulated carrier as a Hann window shows it (main lobe and the first side lobes). */
        fun carrier(centreHz: Double, snrDb: Double) {
            val peak = 10.0.pow((floor + snrDb) / 10)
            for (k in 0 until n) {
                val d = (k - n / 2) - centreHz / binHz
                if (abs(d) > 6) continue
                fun sinc(x: Double) = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
                val h = 0.5 * sinc(d) + 0.25 * sinc(d - 1) + 0.25 * sinc(d + 1)
                mean[k] += peak * h * h
                max[k] += peak * h * h
            }
        }

        /** The stick's filters beyond the usable span: the floor falls linearly by [db] from 700 kHz to the band edge, plus the DC spike. */
        fun rollOff(db: Double) {
            for (k in 0 until n) {
                val f = abs((k - n / 2) * binHz)
                if (f > 700_000) { val g = 10.0.pow(-db * (f - 700_000) / (rate / 2 - 700_000) / 10); mean[k] *= g; max[k] *= g }
            }
            carrier(0.0, 25.0)
        }

        /** In dB with the spread of 57 transforms: about 0.6 dB in the mean, the maximum 6.6 dB higher and 1.1 dB spread. */
        fun db(): Pair<FloatArray, FloatArray> {
            val m = FloatArray(n) { (10 * log10(mean[it]) + spreadDb * gauss()).toFloat() }
            val x = FloatArray(n) { (10 * log10(max[it] + 10.0.pow((floor + 6.6) / 10) - 10.0.pow(floor / 10)) + 1.1 * gauss()).toFloat() }
            return m to x
        }

        private fun gauss(): Double {
            val u1 = rnd.nextDouble().coerceAtLeast(1e-12)
            return kotlin.math.sqrt(-2 * kotlin.math.ln(u1)) * cos(2 * PI * rnd.nextDouble())
        }
    }

    private fun find(s: Spectra, profile: SearchProfile = SearchProfile.DMR, lines: List<Double> = emptyList()): List<FoundSignal> =
        s.db().let { (m, x) -> findSignals(m, x, binHz, profile, lines) }

    private fun near(found: List<FoundSignal>, hz: Double, tol: Double = 1_000.0) = found.filter { abs(it.centreHz - hz) <= tol }

    @Test fun onRaster() {
        val s = Spectra()
        s.signal(200_000.0, 8_500.0, 20.0)
        val f = find(s)
        assertEquals(f.toString(), 1, f.size)
        val sig = f[0]
        assertEquals(200_000.0, sig.centreHz, 300.0)
        assertTrue("width ${sig.widthHz}", sig.widthHz in 7_000.0..10_000.0)
        assertEquals(20.0, sig.snrDb.toDouble(), 1.5)
        assertTrue(!sig.peakOnly)
        assertEquals(SignalKind.CANDIDATE, SearchProfile.DMR.classify(sig))
        assertEquals(430_200_000L, SearchProfile.DMR.name(430_000_000.0 + sig.centreHz))
    }

    @Test fun halfAChannelOffTheRaster() {
        val s = Spectra(2)
        s.signal(-306_250.0, 8_500.0, 15.0)
        val f = find(s)
        assertEquals(f.toString(), 1, f.size)
        assertEquals(-306_250.0, f[0].centreHz, 300.0)
        // not snapped: named by its own frequency to 100 Hz
        val named = SearchProfile.DMR.name(430_000_000.0 + f[0].centreHz)
        assertEquals(0L, named % 100)
        assertEquals(429_693_750.0, named.toDouble(), 400.0)
    }

    @Test fun neighbours12k5AreTwoSignals() {
        for ((a, b) in listOf(20.0 to 20.0, 25.0 to 10.0, 10.0 to 25.0)) {
            val s = Spectra(3)
            s.signal(300_000.0, 8_500.0, a)
            s.signal(312_500.0, 8_500.0, b)
            val f = find(s)
            assertEquals("$a/$b dB: $f", 2, f.size)
            assertEquals(300_000.0, f[0].centreHz, 500.0)
            assertEquals(312_500.0, f[1].centreHz, 500.0)
        }
    }

    /**
     * dPMR neighbours 6.25 kHz apart (4 kHz wide each): at equal strength the dip between them is
     * a few dB and they are told apart; a strong one beside a weak one hides it (one signal).
     */
    @Test fun neighbours6k25() {
        val s = Spectra(4)
        s.signal(300_000.0, 4_000.0, 20.0)
        s.signal(306_250.0, 4_000.0, 20.0)
        val f = find(s, SearchProfile.DPMR)
        assertEquals(f.toString(), 2, f.size)
        assertEquals(300_000.0, f[0].centreHz, 500.0)
        assertEquals(306_250.0, f[1].centreHz, 500.0)
        assertTrue(f.all { SearchProfile.DPMR.classify(it) == SignalKind.CANDIDATE })

        val t = Spectra(5)
        t.signal(300_000.0, 4_000.0, 30.0)
        t.signal(306_250.0, 4_000.0, 8.0)
        val g = find(t, SearchProfile.DPMR)
        assertEquals(1, near(g, 300_000.0).size)
        println("6.25 kHz neighbours 30/8 dB: ${g.size} signal(s) ${g.map { it.centreHz.toInt() }}")
    }

    @Test fun narrowCarrier() {
        for (off in listOf(250_000.0, 250_000.0 + binHz / 2)) {
            val s = Spectra(6)
            s.carrier(off, 30.0)
            val f = find(s)
            assertEquals(f.toString(), 1, f.size)
            assertEquals(off, f[0].centreHz, 100.0)
            assertTrue("width ${f[0].widthHz}", f[0].widthHz < 2_000)
            assertEquals(SignalKind.CARRIER, SearchProfile.DMR.classify(f[0]))
            assertEquals(SignalKind.CARRIER, SearchProfile.DPMR.classify(f[0]))
            assertEquals(SignalKind.CANDIDATE, SearchProfile.NFM.classify(f[0]))
        }
    }

    /** A line on a modulated signal (in its middle or at its edge) is a carrier of its own and neither hides nor splits the signal. */
    @Test fun lineOnASignal() {
        for (at in listOf(0.0, 3_500.0, -6_000.0)) {
            val s = Spectra(13)
            s.signal(300_000.0, 8_500.0, 12.0)
            s.carrier(300_000.0 + at, 35.0)
            val f = find(s)
            val kinds = f.map { SearchProfile.DMR.classify(it) }
            assertEquals("line at $at: $f", 1, kinds.count { it == SignalKind.CANDIDATE })
            assertEquals("line at $at: $f", 1, kinds.count { it == SignalKind.CARRIER })
            val sig = f[kinds.indexOf(SignalKind.CANDIDATE)]
            assertEquals("line at $at", 300_000.0, sig.centreHz, 1_000.0)
            assertTrue("line at $at: width ${sig.widthHz}", sig.widthHz in 6_000.0..11_000.0)
            assertEquals(300_000.0 + at, f[kinds.indexOf(SignalKind.CARRIER)].centreHz, 200.0)
        }
    }

    @Test fun broadcastSignalIsOneAndTooWide() {
        val s = Spectra(7)
        s.signal(-400_000.0, 180_000.0, 30.0)
        val f = find(s)
        assertEquals(f.toString(), 1, f.size)
        assertEquals(-400_000.0, f[0].centreHz, 2_000.0)
        assertTrue("width ${f[0].widthHz}", f[0].widthHz in 160_000.0..200_000.0)
        assertEquals(SignalKind.TOO_WIDE, SearchProfile.DMR.classify(f[0]))
        assertEquals(SignalKind.TOO_WIDE, SearchProfile.TETRA.classify(f[0]))
    }

    @Test fun weakSignalNearTheThreshold() {
        val s = Spectra(8)
        s.signal(200_000.0, 8_500.0, 6.0)
        s.signal(400_000.0, 8_500.0, -6.0)  // too weak: 1 dB over the noise
        val f = find(s)
        assertEquals(f.toString(), 1, near(f, 200_000.0).size)
        assertEquals(200_000.0, near(f, 200_000.0)[0].centreHz, 1_000.0)
        // the too weak one is no candidate (a noise peak on it may show as a narrow line)
        assertTrue(f.toString(), near(f, 400_000.0, 10_000.0).none { SearchProfile.DMR.classify(it) == SignalKind.CANDIDATE })
        assertEquals(f.toString(), 1, f.count { SearchProfile.DMR.classify(it) == SignalKind.CANDIDATE })
    }

    /** The floor drooping beyond the usable span (6 dB at the band edge) and the DC spike do not raise the threshold: a weak signal is still found. */
    @Test fun rollOffBeyondTheUsableSpan() {
        for (droop in listOf(0.0, 3.0, 6.0, 10.0)) {
            val s = Spectra(14)
            s.rollOff(droop)
            // as strong as the noise: 3 dB over the floor, above the 2 dB threshold of a flat floor
            s.signal(300_000.0, 8_500.0, 0.0)
            s.signal(-450_000.0, 8_500.0, 0.0)
            val f = find(s).filter { SearchProfile.DMR.classify(it) == SignalKind.CANDIDATE }
            assertEquals("droop $droop dB: $f", 1, near(f, 300_000.0).size)
            assertEquals("droop $droop dB: $f", 1, near(f, -450_000.0).size)
            assertEquals("droop $droop dB: $f", 2, f.size)
        }
    }

    /** Signals in 40 % of the usable bins: the floor (lower quartile) and the SNRs stay right. */
    @Test fun busyWindow() {
        val s = Spectra(9)
        val centres = (0 until 48).map { i -> (if (i % 2 == 0) 1 else -1) * (160_000.0 + (i / 2) * 21_000.0) }
        centres.forEachIndexed { i, c -> s.signal(c, 8_500.0, 10.0 + (i % 5) * 4) }
        val f = find(s)
        for ((i, c) in centres.withIndex()) {
            val m = near(f, c)
            assertEquals("$c: $m", 1, m.size)
            assertEquals("snr at $c", 10.0 + (i % 5) * 4, m[0].snrDb.toDouble(), 1.5)
        }
        assertEquals(centres.size, f.size)
    }

    @Test fun burstOnlyInTheMaximum() {
        val s = Spectra(10)
        s.signal(250_000.0, 8_500.0, 15.0, inMean = false)
        s.signal(-250_000.0, 8_500.0, 15.0)
        val f = find(s)
        assertEquals(f.toString(), 2, f.size)
        assertTrue(near(f, 250_000.0).single().peakOnly)
        assertTrue(!near(f, -250_000.0).single().peakOnly)
    }

    @Test fun dcHoleAndEdgesLeftOut() {
        val s = Spectra(11)
        s.carrier(0.0, 30.0)                 // the stick's DC spike
        s.signal(120_000.0, 8_500.0, 20.0)   // inside the hole: the neighbour window has it
        s.signal(700_000.0, 8_500.0, 20.0)   // beyond the usable edge
        s.signal(-500_000.0, 8_500.0, 20.0)
        val f = find(s)
        assertEquals(f.toString(), 1, f.size)
        assertEquals(-500_000.0, f[0].centreHz, 500.0)
    }

    @Test fun naming() {
        val p = SearchProfile.DMR
        assertEquals(430_012_500L, p.name(430_013_400.0))     // 900 Hz off: snapped
        assertEquals(430_014_000L, p.name(430_013_960.0))     // 1460 Hz off: own frequency to 100 Hz
        // dPMR446: raster through 446.103125 MHz
        val d = SearchProfile.DPMR
        assertEquals(446_109_375L, d.name(446_109_900.0, 446_103_125L))
        assertEquals(446_110_800L, d.name(446_110_750.0, 446_103_125L))
        // no raster: always the measured frequency
        assertEquals(430_013_400L, SearchProfile(0, 20_000).name(430_013_449.0))
    }

    /** Every frequency of a range lies in the usable part of a window; no centre above the tuner's top. */
    @Test fun windowsCoverEveryFrequency() {
        val rnd = Random(12)
        val edge = scanEdgeHz(rate)
        val ranges = (0 until 60).map {
            val from = 24_000_000L + rnd.nextLong(1_700_000_000L)
            from to minOf(MAX_FREQ_HZ, from + rnd.nextLong(1_000, 30_000_000))
        } + listOf(MAX_FREQ_HZ - 5_000_000 to MAX_FREQ_HZ, MAX_FREQ_HZ - 200_000 to MAX_FREQ_HZ, 430_000_000L to 430_000_001L)
        for ((from, to) in ranges) {
            val c = planSearchWindows(from, to, rate)
            assertTrue(c.all { it <= MAX_FREQ_HZ })
            var x = from
            while (x <= to) {
                assertTrue("$from..$to: $x not covered by $c", c.any { abs(x - it) in SCAN_HOLE_HZ until edge })
                x += if (x == to) 1 else minOf(997, to - x)
            }
            // about two windows per MHz (the usable stretch beside the hole, 516 kHz)
            assertTrue("$from..$to: ${c.size} windows", c.size <= (to - from) / 500_000 + 2)
        }
        println("10 MHz: ${planSearchWindows(430_000_000, 440_000_000, rate).size} windows")
    }

    /**
     * A jumpy floor (3 times the spread of a 120 ms dwell) raises the threshold to 8 sigma of it:
     * a signal a few dB over such a floor is no candidate, a clear one still is.
     */
    @Test fun thresholdFollowsAJumpyFloor() {
        for (seed in 30 until 40) {
            val s = Spectra(seed, spreadDb = 1.8)
            s.signal(200_000.0, 8_500.0, 2.0)    // about 4 dB over the floor in a channel measurement
            s.signal(-300_000.0, 8_500.0, 12.0)
            val f = find(s).filter { SearchProfile.DMR.classify(it) == SignalKind.CANDIDATE }
            assertEquals("seed $seed: $f", 1, near(f, -300_000.0).size)
            assertEquals("seed $seed: $f", 0, near(f, 200_000.0, 5_000.0).size)
        }
    }

    /** The stick's lines from the table: comb positions in a window, in the stick's frequency frame. */
    @Test fun stickLineTable() {
        // airband: the 600 kHz comb
        assertEquals(listOf(-600_000.0, 0.0, 600_000.0), stickLines(120_600_000, 960_000))
        // 28.8 MHz harmonic (14 x 28.8 = 403.2 MHz); no 600 kHz comb outside the airband
        assertEquals(listOf(-200_000.0), stickLines(403_400_000, 960_000))
        // 14.4 MHz multiples from 950 MHz (69 x 14.4 = 993.6 MHz), not below
        assertEquals(listOf(200_000.0), stickLines(993_400_000, 960_000))
        assertEquals(emptyList<Double>(), stickLines(921_600_000 - 14_400_000, 960_000))   // 907.2 MHz: half the crystal, below 950 MHz
        assertEquals(emptyList<Double>(), stickLines(430_000_000, 960_000))
        assertEquals(emptyList<Double>(), stickLines(138_300_000, 960_000))               // 138.0 would be on the comb, beyond 137 MHz
        // with a correction set on the stick the lines move with it: 403.2 MHz x (1 + 50e-6)
        assertEquals(-200_000.0 + 403_200_000 * 50e-6, stickLines(403_400_000, 960_000, ppm = 50).single(), 1.0)
        assertEquals(-200_000.0 - 403_200_000 * 30e-6, stickLines(403_400_000, 960_000, ppm = -30).single(), 1.0)
    }

    /** A line on the stick's comb is not reported, nor its skirt; a signal beside it is. */
    @Test fun stickLinesLeftOut() {
        for (profile in listOf(SearchProfile.DMR, SearchProfile.AM, SearchProfile.NFM)) {
            val s = Spectra(15)
            s.carrier(240_000.0, 18.0)                 // the stick's line
            s.signal(240_000.0 + 1_500.0, 3_000.0, 6.0)  // and its skirt
            s.signal(260_000.0, 8_500.0, 15.0)         // a station 20 kHz beside it
            s.carrier(-360_000.0, 30.0)                // a carrier off the comb
            val f = find(s, profile, lines = listOf(240_000.0))
            assertEquals("$profile: $f", 0, near(f, 240_000.0, STICK_LINE_HZ.toDouble()).size)
            assertEquals("$profile: $f", 1, near(f, 260_000.0).size)
            assertEquals("$profile: $f", 1, near(f, -360_000.0, 200.0).size)
            // without the table the line is found
            assertTrue("$profile", near(find(s, profile), 240_000.0, STICK_LINE_HZ.toDouble()).isNotEmpty())
        }
    }

    /**
     * AM airband: the carrier is the signal. With a carrier on its sidebands the DMR profile takes
     * the carrier out as a line of its own (lineOnASignal); the AM profile lists one candidate.
     */
    @Test fun amCarrierStaysOneSignal() {
        for (at in listOf(300_000.0, -420_000.0)) {
            val s = Spectra(16)
            s.signal(at, 8_500.0, 12.0)   // speech sidebands (as in lineOnASignal)
            s.carrier(at, 35.0)
            val f = find(s, SearchProfile.AM)
            assertEquals("$at: $f", 1, f.size)
            // with the line rule the same station would be two signals, the carrier and the rest
            assertEquals("$at", 2, find(s, SearchProfile.AM.copy(removeLines = true)).size)
            assertEquals(at, f[0].centreHz, 300.0)
            assertEquals(SignalKind.CANDIDATE, SearchProfile.AM.classify(f[0]))
            // a bare carrier (no speech) is a candidate too
            val t = Spectra(17)
            t.carrier(at, 30.0)
            assertEquals(SignalKind.CANDIDATE, SearchProfile.AM.classify(find(t, SearchProfile.AM).single()))
        }
        assertTrue(!SearchProfile.AM.removeLines)
        assertTrue(SearchProfile.DMR.removeLines && SearchProfile.TETRAPOL.removeLines && SearchProfile.NFM.removeLines)
    }

    /** A long dwell only where bursty systems live and only for the modes that have them; what a pass costs. */
    @Test fun dwellPerBand() {
        assertEquals(SearchProfile.LONG_DWELL_MS, SearchProfile.DMR.dwellMs(160_950_000))
        assertEquals(SearchProfile.LONG_DWELL_MS, SearchProfile.DMR.dwellMs(460_250_000))
        assertEquals(SearchProfile.LONG_DWELL_MS, SearchProfile.DPMR.dwellMs(446_100_000))
        assertEquals(SearchProfile.SHORT_DWELL_MS, SearchProfile.DMR.dwellMs(438_500_000))   // 70 cm amateur band
        assertEquals(SearchProfile.SHORT_DWELL_MS, SearchProfile.DMR.dwellMs(145_000_000))   // 2 m amateur band
        assertEquals(SearchProfile.SHORT_DWELL_MS, SearchProfile.TETRAPOL.dwellMs(392_000_000))
        assertEquals(SearchProfile.SHORT_DWELL_MS, SearchProfile.TETRAPOL.dwellMs(160_000_000))
        assertEquals(SearchProfile.SHORT_DWELL_MS, SearchProfile.AM.dwellMs(127_000_000))
        // 146-174 MHz: 31 windows; about 30 s instead of 4 s with a USB stick (10 ms per retune)
        assertEquals(31, planSearchWindows(146_000_000, 174_000_000, rate).size)
        val long = SearchProfile.DMR.passMs(146_000_000, 174_000_000, rate, 10)
        val short = SearchProfile.TETRAPOL.passMs(146_000_000, 174_000_000, rate, 10)
        assertTrue("$long ms", long in 29_000L..32_000L)
        assertTrue("$short ms", short in 3_500L..4_500L)
        // the 70 cm amateur band stays quick
        assertTrue(SearchProfile.DMR.passMs(430_000_000, 439_000_000, rate, 10) < 2_000)
        println("146-174 MHz: DMR $long ms, short dwell $short ms per pass")
    }

    /** A station on a line's frequency, far stronger than the stick's lines, is reported (an airband channel on the comb). */
    @Test fun strongStationOnAStickLine() {
        for (profile in listOf(SearchProfile.AM, SearchProfile.NFM, SearchProfile.DMR)) {
            val s = Spectra(18)
            s.signal(240_000.0, 6_000.0, 20.0)     // speech
            s.carrier(240_000.0, 45.0)             // the station's carrier on the stick's line
            s.carrier(-360_000.0, 15.0)            // a weak line of the stick
            val f = find(s, profile, lines = listOf(240_000.0, -360_000.0))
            val on = near(f, 240_000.0, STICK_LINE_HZ.toDouble())
            assertTrue("$profile: $f", on.isNotEmpty())
            assertTrue("$profile: $f", on.maxOf { it.snrDb } > STICK_LINE_MAX_DB)
            assertEquals("$profile: $f", 0, near(f, -360_000.0, STICK_LINE_HZ.toDouble()).size)
        }
    }
}
