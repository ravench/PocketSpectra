// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The gain control for signals that come and go ([BurstGain] inside [AutoGain]) against a simulated
 * stick: band noise and bursts at the antenna, the tuner's real gain per step (which need not be the
 * nominal one), the ADC's own floor (-45 dBFS, as the engine measures it), one reading every 150 ms.
 */
class BurstGainTest {
    /** R820T/R828D (librtlsdr). */
    private val gains = listOf(0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328, 338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496)

    /** Real gain of each step over the nominal one at FM, from a fixed-gain sweep: the low steps give more. */
    private val fmExtra = mapOf(9 to 2.6, 14 to 3.7, 27 to 7.3, 37 to 7.4, 77 to 3.0, 87 to 2.0, 125 to 0.5)

    private fun erfc(x: Double): Double {
        val t = 1 / (1 + 0.3275911 * x)
        val y = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))))
        return y * exp(-x * x)
    }

    /** What the engine measures at [gainTenth]: noise and [signals] at the antenna (dB at 0 dB gain), the ADC floor. */
    private fun reading(gainTenth: Int, noiseDb: Double, signals: List<Double>, extra: Map<Int, Double> = emptyMap()): DoubleArray {
        val g = gainTenth / 10.0 + (extra[gainTenth] ?: 0.0)
        var pow = 10.0.pow((noiseDb + g) / 10) + 10.0.pow(-4.51)
        for (s in signals) pow += 10.0.pow((s + g) / 10)
        val clip = minOf(0.5, erfc(1 / sqrt(pow)))
        return doubleArrayOf(clip, minOf(10 * log10(pow), -1.0), 300_000.0)
    }

    private class Sim(val p: AutoGain.Profile, val gains: List<Int>, var gain: Int, stored: Boolean = false) {
        val ag = AutoGain(p).also { it.acquire(0, stored = stored) }
        var t = 0L
        val changes = mutableListOf<Pair<Long, Int>>()
        var clipped = 0
        var n = 0
        val atBurstStart = mutableListOf<Int>()  // the gain each burst met

        fun run(ms: Long, level: (t: Long, gain: Int) -> DoubleArray) {
            val end = t + ms
            while (t < end) {
                t += 150
                val r = level(t, gain)
                n++
                if (r[0] > p.clipDown) clipped++
                ag.step(r, t, gains, gain)?.let { gain = it; changes += t to it }
            }
        }
    }

    private val packet = AutoGain.PACKET

    /** Bursts every [periodMs] for [lenMs] at [db] (antenna), noise [noise]. */
    private fun bursty(periodMs: Long, lenMs: Long, db: Double, noise: Double = -68.0, extra: Map<Int, Double> = emptyMap()) =
        { t: Long, g: Int -> reading(g, noise, if (t % periodMs in 1_000 until 1_000 + lenMs) listOf(db) else emptyList(), extra) }

    @Test
    fun packetProfilesTrackBursts() {
        for (f in listOf(Function.PAGER, Function.ACARS, Function.APRS, Function.ISM, Function.ADSB, Function.DIGIVOICE, Function.MPT1327))
            assertTrue(f.name, AutoGain.profileFor(f)?.bursts != null)
        for (f in listOf(Function.DAB, Function.TETRA, Function.TETRAPOL, Function.RADIO))
            assertTrue(f.name, AutoGain.profileFor(f)?.bursts == null)
    }

    /**
     * A strong pager (+45 dB over the noise) every 2 min for 3 s: one burst clips a little, the
     * budget allows it, so the gain is not pulled to the floor between them and stays put.
     */
    @Test
    fun rareStrongBurstsDoNotPinTheGain() {
        val s = Sim(packet, gains, 330)
        val scene = bursty(120_000, 2_000, -30.0)
        s.run(1_800_000, scene)
        // the noise between bursts stays well above the ADC floor (-45 dBFS)
        val quiet = reading(s.gain, -68.0, emptyList())[1]
        assertTrue("gain ${s.gain}, quiet level $quiet", quiet > -40.0)
        // no gain change within the last 20 minutes: held, not pumping with the bursts
        assertTrue("changes ${s.changes}", s.changes.count { it.first > 600_000 } <= 2)
    }

    /**
     * A neighbour that transmits a quarter of the time far over full scale: the gain comes down to
     * where it fits within seconds of its first long burst, and stays down: the gaps do not release it.
     */
    @Test
    fun frequentNeighbourBringsTheGainDownAndKeepsIt() {
        val s = Sim(packet, gains, 330)
        val scene = bursty(20_000, 5_000, -35.0)
        s.run(30_000, scene)
        val t0 = s.t
        s.run(1_200_000, scene)
        // held low: the bursts fit (no clipping) at the end, the gain never rose to where they clip for long
        assertTrue("still clipping at ${s.gain}", reading(s.gain, -68.0, listOf(-35.0))[0] <= packet.clipDown)
        val clippedShare = s.clipped.toDouble() / s.n
        assertTrue("clipped share $clippedShare", clippedShare <= packet.bursts!!.clipBudget)
        // a probe after a bar ends is allowed, but no pumping: few changes per 20 minutes
        assertTrue("changes ${s.changes.filter { it.first > t0 }}", s.changes.count { it.first > t0 } <= 6)
    }

    /**
     * No release in a long gap: after 8 quiet minutes (longer than a first bar) the next burst does
     * not meet a gain at which the bursts before clipped: their bars were renewed while they came.
     */
    @Test
    fun noReleaseDuringALongGap() {
        val s = Sim(packet, gains, 330)
        fun scene(t: Long, g: Int) = reading(g, -68.0, if (t < 300_000 && t % 15_000 in 1_000 until 6_000) listOf(-35.0) else if (t in 780_000..783_000) listOf(-35.0) else emptyList())
        s.run(300_000) { t, g -> scene(t, g) }
        s.run(479_000) { t, g -> scene(t, g) }
        val clean = gains.last { reading(it, -68.0, listOf(-35.0))[0] <= packet.clipDown }
        assertTrue("gain ${s.gain} before the burst after the gap, clean up to $clean", s.gain <= clean)
    }

    /**
     * The tuner's real gain per step differs from the nominal one (at FM the low steps give up to
     * 7 dB more): nothing in the control relies on a table, the bursts decide at each step. It
     * settles where the bursts fit, without being locked lower.
     */
    @Test
    fun realStepGainDoesNotMatter() {
        for (extra in listOf(emptyMap(), fmExtra)) {
            val s = Sim(packet, gains, 77)
            s.run(1_800_000, bursty(10_000, 4_000, -22.0, extra = extra))
            // the highest step where the bursts stay clean (allowing for the real gain)
            val best = gains.last { reading(it, -68.0, listOf(-22.0), extra)[0] <= packet.clipDown }
            val i = gains.indexOf(best)
            assertTrue("extra ${extra.size}: gain ${s.gain}, best $best", s.gain >= gains[maxOf(0, i - 2)] && s.gain <= best)
        }
    }

    /** The first measurement still from the stick's own AGC (clipped hard) is measured again, not answered with 20 dB down. */
    @Test
    fun clippedFirstBlockIsNotTrusted() {
        val s = Sim(packet, gains, 330)
        s.run(1_500) { t, g -> if (t <= 900) doubleArrayOf(0.2, -1.0, 300_000.0) else reading(g, -75.0, emptyList()) }
        assertTrue("changes ${s.changes}", s.changes.none { it.second <= 130 })
        // and the other profiles too
        val a = Sim(AutoGain.ANALOG, gains, 300)
        a.run(1_500) { t, g -> if (t <= 900) doubleArrayOf(0.2, -1.0, 300_000.0) else reading(g, -80.0, emptyList()) }
        assertTrue("changes ${a.changes}", a.changes.none { it.second <= 100 })
        // a stick that really clips is still found within seconds
        val b = Sim(packet, gains, 330)
        b.run(4_000) { _, g -> reading(g, -75.0, listOf(-20.0)) }
        assertTrue("gain ${b.gain}", reading(b.gain, -75.0, listOf(-20.0))[0] <= packet.clipDown)
    }

    /** A gain stored for the bursts is not raised by an acquisition that happens to measure between them. */
    @Test
    fun storedGainIsOnlyTakenDown() {
        val s = Sim(packet, gains, 125, stored = true)
        s.run(5_000, bursty(120_000, 2_000, -35.0))
        assertEquals(125, s.gain)
        // but overload at the stored gain still brings it down
        val o = Sim(packet, gains, 445, stored = true)
        o.run(5_000) { _, g -> reading(g, -75.0, listOf(-40.0)) }
        assertTrue("gain ${o.gain}", o.gain < 445)
    }

    /** A continuous loud band: the quiet level itself is over the ceiling, the gain comes down until it is not. */
    @Test
    fun loudBandComesDown() {
        val s = Sim(packet, gains, 496)
        s.run(120_000) { _, g -> reading(g, -55.0, emptyList()) }
        val q = reading(s.gain, -55.0, emptyList())[1]
        assertTrue("quiet level $q at ${s.gain}", q <= packet.bursts!!.floorMaxDbfs + BurstGain.FLOOR_HYST_DB)
    }

    /** A steady band just under the ceiling: no probe a step up and back (the up rule and the too-loud rule must not meet). */
    @Test
    fun steadyBandAtTheCeilingStays() {
        val p = AutoGain.MPT1327
        val ceiling = p.bursts!!.floorMaxDbfs
        // the band's noise lies 1 dB under the ceiling at 40.2 dB, the next step is 1.9 dB higher
        val noise = ceiling - 1.0 - 40.2
        val s = Sim(p, gains, 402, stored = true)
        s.run(600_000) { _, g -> reading(g, noise, emptyList()) }
        assertTrue("changes ${s.changes}", s.changes.isEmpty())
    }

    /**
     * A step that breaks the budget again soon after its bar ended is barred twice as long; a burst
     * that would clip there while it is barred renews the bar.
     */
    @Test
    fun barsGrowWhenBrokenAgain() {
        val rules = BurstGain.Rules()
        val b = BurstGain(packet, rules)
        b.reset(0)
        var g = 280
        var t = 0L
        fun run(ms: Long, burst: (Long) -> Boolean) {
            val end = t + ms
            while (t < end) {
                t += 150
                val on = burst(t)
                // at 280 a burst clips hard; at 254 it lies at -6 dBFS (it would be over -8 at 280: renews)
                val clip = if (on && g >= 280) 0.05 else 0.0
                val rms = if (!on) -35.0 else if (g >= 280) -1.0 else -6.0
                b.step(clip, rms, t, gains, g)?.let { g = it }
            }
        }
        run(20_000) { it in 5_000L..15_000L }  // a 10 s burst breaks the budget at 280
        assertTrue("gain $g", g < 280)
        val first = b.barEnd(280)!!
        assertTrue(first - t in rules.barMs - 20_000..rules.barMs)
        run(300_000) { it % 60_000 < 3_000 }  // more bursts: the bar is renewed by each
        assertTrue("renewed: ${b.barEnd(280)} after $first", b.barEnd(280)!! > first + 200_000)
        run(rules.barMs + 120_000) { false }  // quiet: the bar ends, the gain goes back up
        assertEquals(280, g)
        val back = t
        run(20_000) { it - back in 5_000L..15_000L }  // broken again soon after: twice as long
        assertTrue("gain $g", g < 280)
        assertTrue("bar ${b.barEnd(280)!! - t}", b.barEnd(280)!! - t > rules.barMs * 2 - 20_000)
    }
}
