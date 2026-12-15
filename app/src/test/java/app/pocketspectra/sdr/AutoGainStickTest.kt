// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The app's gain control on a simulated R820T stick, built from measurements:
 * - the real gain per step as measured (145.1 MHz, two steady carriers), with its three falling steps;
 * - the engine's floor: each sample read as (v - 127.5) / 127.5, nothing under -45.12 dBFS;
 * - a quiet channel whose level rises less than the gain near the top (measured 0.6-0.8 dB per
 *   nominal dB): part of the noise arises behind the gain ([AFTER_DBFS]);
 * - an out-of-band blocker the samples do not contain, only its third-order products (3 dB per dB);
 * - clipping of Gaussian I and Q beyond full scale.
 */
class AutoGainStickTest {
    /** R820T steps (librtlsdr). */
    private val gains = listOf(0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328, 338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496)

    /** Real gain per step as measured, with the falling steps (the model; the control uses [GainScale.R820T]). */
    private val measured = mapOf(
        0 to 0.0, 9 to 3.2, 14 to 4.3, 27 to 5.3, 37 to 7.0, 77 to 8.6, 87 to 9.3, 125 to 10.4, 144 to 13.7, 157 to 14.8,
        166 to 13.4, 197 to 17.1, 207 to 18.2, 229 to 21.6, 254 to 22.9, 280 to 26.4, 297 to 27.5, 328 to 31.1, 338 to 32.8,
        364 to 33.5, 372 to 35.1, 386 to 35.8, 402 to 37.2, 421 to 36.5, 434 to 38.8, 439 to 42.2, 445 to 42.4, 480 to 44.5,
        496 to 44.0,
    )

    /** The top of the control's ladder on the R820T: 48.0 dB (49.6 gives less). */
    private val top = 480

    private companion object {
        /** Noise that arises behind the gain (mixer, IF, ADC driver), dBFS. */
        const val AFTER_DBFS = -48.0

        /** Third-order intercept of the front end referred to the antenna scale (dB). */
        const val IIP3 = 46.0
    }

    /** Complementary error function (Abramowitz/Stegun 7.1.26). */
    private fun erfc(x: Double): Double {
        val t = 1 / (1 + 0.3275911 * x)
        val y = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))))
        return y * exp(-x * x)
    }

    /** The simulated stick and the control, one reading every 150 ms. */
    private inner class Stick(val p: AutoGain.Profile, var gain: Int, seed: Int = 1) {
        val ag = AutoGain(p, GainScale.R820T).also { it.acquire(0) }
        var t = 0L
        /** Band noise at the antenna (dB; at 0 dB real gain the same in dBFS). */
        var noise: (Long) -> Double = { -81.0 }
        /** A clean signal inside the sampled band (null: none). */
        var carrier: (Long) -> Double? = { null }
        /** A strong station outside the sampled band: only its third-order products reach the samples. */
        var blocker: (Long) -> Double? = { null }
        val changes = mutableListOf<Pair<Long, Int>>()
        val notes = mutableListOf<Pair<Long, String>>()
        val trace = mutableListOf<Pair<Long, Int>>()
        private val rnd = java.util.Random(seed.toLong())

        /** What the engine reads at nominal step [g] now: [clipped share, RMS dBFS, samples]. */
        fun read(g: Int, at: Long = t): DoubleArray {
            val gr = measured.getValue(g)
            var pow = 10.0.pow(AutoGain.ADC_FLOOR_DBFS / 10) + 10.0.pow(AFTER_DBFS / 10) + 10.0.pow((noise(at) + gr) / 10)
            carrier(at)?.let { pow += 10.0.pow((it + gr) / 10) }
            blocker(at)?.let { pow += 10.0.pow((3 * (it + gr) - 2 * IIP3) / 10) }
            pow *= 10.0.pow(rnd.nextGaussian() * 0.15 / 10)  // 150 ms of noise: a few tenths of a dB
            val clip = minOf(0.5, erfc(1 / sqrt(pow)))
            return doubleArrayOf(clip, minOf(10 * log10(pow), -1.0), 36_000.0)
        }

        /** The level of the products alone at [g] (dBFS), for the assertions. */
        fun products(g: Int, b: Double) = 3 * (b + measured.getValue(g)) - 2 * IIP3

        fun run(ms: Long) {
            val end = t + ms
            while (t < end) {
                t += 150
                val r = read(gain)
                val g = ag.step(r, t, gains, gain)
                ag.note?.let { notes += t to it }
                if (g != null) { gain = g; changes += t to g }
                trace += t to gain
            }
        }

        /** The run for the test log: every change with its reason. */
        fun report(name: String) = println("STICK | $name | " + changes.joinToString { (t, g) -> "${t / 1000.0} s ${g / 10.0} dB" + (notes.lastOrNull { it.first == t }?.let { " (${it.second})" } ?: "") })

        fun changesIn(from: Long, to: Long) = changes.count { it.first in from until to }
        fun visitsTo(step: Int) = changes.count { it.second == step }
        /** The first time at or after [from] when the gain was at least [step]. */
        fun reached(step: Int, from: Long) = trace.firstOrNull { it.first >= from && it.second >= step }?.first
    }

    @Test
    fun realGainPerStep() {
        val s = GainScale.R820T
        // the three falling steps (16.6, 42.1, 49.6) are not on the ladder: they give less than a lower step
        assertEquals(gains - listOf(166, 421, 496), s.ladder(gains))
        assertEquals(top, s.ladder(gains).last())
        assertEquals(424, s.real(445))
        assertEquals(445, s.real(496))  // never less than a lower step
        // 3 dB down from 48.0 (44.5 real) lands on 43.4 (38.8): 43.9 (42.2) is less than 3 dB down
        assertEquals(434, s.atOrBelow(s.ladder(gains), s.real(480) - AutoGain.CHECK_DROP_TENTH))
        // nominal tuners: what they report
        assertEquals(gains, GainScale.NOMINAL.ladder(gains))
        assertEquals(328, GainScale.NOMINAL.real(328))
        // only the measured tuner with its own steps
        assertEquals(GainScale.R820T, GainScale.forTuner("RTL2838UHIDIR, Tuner R820T", gains))
        assertEquals(GainScale.R820T, GainScale.forTuner("rtl_tcp 192.0.2.1:1234, Tuner R820T", gains))
        assertEquals(GainScale.NOMINAL, GainScale.forTuner("Blog V4, Tuner R828D", gains))
        assertEquals(GainScale.NOMINAL, GainScale.forTuner("x, Tuner E4000", listOf(-10, 15, 40, 65)))
        assertEquals(GainScale.NOMINAL, GainScale.forTuner("x, Tuner R820T", gains + 500))
        // acquisition jumps by real dB: 10 dB up from 33.8 (32.8 real) is 42.8 real -> 44.5 (42.4)
        val p = AutoGain.DIGITAL_VOICE
        assertEquals(445, AutoGain.acquireStep(p, 0.0, p.lowDbfs + AutoGain.ACQUIRE_ABOVE_LOW_DB - 10.0, -60.0, gains, 338, s))
        assertEquals(434, AutoGain.acquireStep(p, 0.0, p.lowDbfs + AutoGain.ACQUIRE_ABOVE_LOW_DB - 10.0, -60.0, gains, 338))  // nominal: 43.8 -> 43.4
    }

    @Test
    fun overloadAnswer() {
        val p = AutoGain.DIGITAL_VOICE
        // a clean signal falls by the step
        assertEquals(false, AutoGain.overloadAnswer(p, -25.0, 0.0, -28.0, 0.0, 3.0))
        // noise near the floor falls by less (part of it arises behind the gain): not taken as compression
        assertEquals(false, AutoGain.overloadAnswer(p, -36.0, 0.0, -37.0, 0.0, 3.0))
        // third-order products fall 3 dB per dB
        assertEquals(true, AutoGain.overloadAnswer(p, -25.0, 0.0, -34.0, 0.0, 3.0))
        // just over the step plus 3 dB, just under
        assertEquals(true, AutoGain.overloadAnswer(p, -20.0, 0.0, -26.2, 0.0, 3.0))
        assertEquals(false, AutoGain.overloadAnswer(p, -20.0, 0.0, -25.8, 0.0, 3.0))
        // clipping that goes away one step down
        assertEquals(true, AutoGain.overloadAnswer(p, -6.0, 1e-3, -9.0, 0.0, 3.0))
        // clipping at both steps: the clipping rules decide; the upper level at the floor: nothing to judge
        assertNull(AutoGain.overloadAnswer(p, -6.0, 1e-3, -9.0, 1e-3, 3.0))
        assertNull(AutoGain.overloadAnswer(p, -42.0, 0.0, -44.9, 0.0, 3.0))
        // a lower reading at the floor: the drop is at least the upper level's excess over the floor
        assertEquals(true, AutoGain.overloadAnswer(p, -30.0, 0.0, -45.1, 0.0, 3.0))
    }

    /** A quiet channel so weak that even the top step reads the floor: one probe to the top, back, nothing more for an hour. */
    @Test
    fun oneProbeWhereTheTopLiftsNothing() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 328)
        s.noise = { -100.0 }
        s.run(3_600_000)
        s.report("oneProbeWhereTheTopLiftsNothing")
        assertEquals("visits to the top: ${s.changes}", 1, s.visitsTo(top))
        assertEquals("back where it started: ${s.changes}", 328, s.gain)
        assertEquals("${s.changes}", 2, s.changes.size)
        assertEquals(328, s.ag.bandTenth)
        assertEquals(Int.MAX_VALUE, s.ag.lockTenth)
    }

    /** A quiet channel that lifts at the top (noise 9 dB over the floor there): probe, one check that finds it clean, stays at the top. */
    @Test
    fun oneProbeWhereTheTopLifts() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 328)
        s.run(3_600_000)
        s.report("oneProbeWhereTheTopLifts")
        assertEquals("${s.changes}", top, s.gain)
        assertEquals("visits to the top: ${s.changes}", 2, s.visitsTo(top))  // the probe, back after the check
        assertEquals("probe, check down, back: ${s.changes}", 3, s.changes.size)
        assertTrue("${s.changes}", s.changes.last().first < 15_000)
        assertEquals(Int.MAX_VALUE, s.ag.lockTenth)
        assertTrue(s.notes.any { it.second.startsWith("Prüfung: sauber") })
    }

    /**
     * #54: a quiet narrow channel next to a strong station outside it. At the top its products fill
     * the samples at -18 dBFS, inside the digital voice window and without clipping: the level alone
     * gives no reason to come down. The check does: the products fall 3 dB per dB.
     */
    @Test
    fun overloadByAStationOutsideIsFoundAndLocked() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 328)
        s.blocker = { -20.0 }
        val atTop = s.read(top)
        assertTrue("no clipping at the top: ${atTop.toList()}", atTop[0] < AutoGain.DIGITAL_VOICE.clipUpMax && atTop[1] in -20.0..AutoGain.DIGITAL_VOICE.highDbfs)
        s.run(60_000)
        s.report("overloadByAStationOutsideIsFoundAndLocked")
        val lock = s.ag.lockTenth
        assertTrue("locked at $lock: ${s.changes}", lock <= 386)
        // where the products no longer stand out of the noise (the check cannot see them any more)
        assertTrue("products at ${s.gain}", s.products(s.gain, -20.0) < -81.0 + measured.getValue(s.gain) + 3)
        assertTrue("the top only for the probe's measurement: ${s.changes}", s.visitsTo(top) == 1 && s.trace.count { it.second == top } * 150 <= 5_000)
        assertEquals("the band's gain is the locked step", s.gain, s.ag.bandTenth)
        assertTrue(s.notes.any { it.second.startsWith("übersteuert") })
    }

    /** The blocker goes off after 5 min: the lock expires, the check finds the step clean, the gain goes back up. */
    @Test
    fun lockExpiresAndTheGainRecovers() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 328)
        val gone = 300_000L
        s.blocker = { t -> if (t < gone) -20.0 else null }
        s.run(3_600_000)
        s.report("lockExpiresAndTheGainRecovers")
        val back = s.reached(445, gone)
        assertTrue("back after ${back?.let { (it - gone) / 1000 }} s: ${s.changes}", back != null && back - gone <= AutoGain.LOCK_MS + 120_000)
        assertEquals("${s.changes}", top, s.gain)
        assertEquals(Int.MAX_VALUE, s.ag.lockTenth)
        // and quiet from then on
        assertTrue("${s.changes}", s.changesIn(back!! + 60_000, s.t) == 0)
    }

    /** A blocker that stays for two hours: rechecks at 10, 30, 70 min (the lock doubles), no hunting between two steps. */
    @Test
    fun permanentBlockerDoesNotHunt() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 328)
        s.blocker = { -20.0 }
        s.run(7_200_000)
        s.report("permanentBlockerDoesNotHunt")
        val rechecks = s.notes.filter { it.second.startsWith("Sperre abgelaufen") }.map { it.first }
        assertEquals("rechecks at ${rechecks.map { it / 60_000 }} min", 3, rechecks.size)
        assertTrue("$rechecks", rechecks.zipWithNext().all { (a, b) -> b - a >= 2 * AutoGain.LOCK_MS - 30_000 })
        assertTrue("changes ${s.changes.size}: ${s.changes}", s.changes.size <= 20)
        // the overloaded steps only for the checks' measurements
        val over = s.trace.count { s.products(it.second, -20.0) > -81.0 + measured.getValue(it.second) + 3 }
        assertTrue("overloaded ${over * 150 / 1000} s", over * 150 <= 60_000)
        assertTrue(s.ag.lockTenth <= 386)
    }

    /** A rise whose level answers with much more than the gain (products) is checked at once, and locked. */
    @Test
    fun riseThatAnswersWithProductsIsChecked() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 328)
        s.noise = { -72.0 }
        s.blocker = { -15.0 }
        assertTrue("measurable at the start", s.read(328)[1] > AutoGain.ADC_FLOOR_DBFS + AutoGain.JUDGE_EXCESS_DB)
        s.run(60_000)
        s.report("riseThatAnswersWithProductsIsChecked")
        assertTrue("locked at ${s.ag.lockTenth}: ${s.changes}", s.ag.lockTenth <= 338)
        assertTrue("products at most a little over the noise: ${s.changes}", s.products(s.gain, -15.0) < -72.0 + measured.getValue(s.gain) + 3)
    }

    /** The same rise with a clean signal: the level follows the gain, nothing is checked, nothing locked. */
    @Test
    fun strongButCleanSignalIsNotChecked() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 328)
        s.noise = { -72.0 }
        s.carrier = { -70.0 }
        s.run(600_000)
        s.report("strongButCleanSignalIsNotChecked")
        assertEquals(Int.MAX_VALUE, s.ag.lockTenth)
        assertFalse("${s.notes}", s.notes.any { it.second.startsWith("Prüfung") || it.second.startsWith("Probe") })
        assertTrue("level in the window: ${s.read(s.gain).toList()}", s.read(s.gain)[1] in AutoGain.DIGITAL_VOICE.lowDbfs - 1..AutoGain.DIGITAL_VOICE.highDbfs)
    }

    /** At the top a strong clean carrier reads over the window: the probe's check finds it clean, then the gain comes down to the window. */
    @Test
    fun strongCleanCarrierAtTheTopIsNotAnOverload() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 0)
        s.carrier = { t -> if (t < 1_000) null else -63.0 }  // keys up while the probe measures at the top: -18.5 dBFS there
        s.run(120_000)
        s.report("strongCleanCarrierAtTheTopIsNotAnOverload")
        assertEquals("${s.changes} ${s.notes}", Int.MAX_VALUE, s.ag.lockTenth)
        assertTrue("level ${s.read(s.gain).toList()} at ${s.gain}", s.read(s.gain)[1] <= AutoGain.DIGITAL_VOICE.highDbfs && s.read(s.gain)[0] <= AutoGain.DIGITAL_VOICE.clipUpMax)
    }

    /** A strong clean carrier that comes and goes (20 s on, 40 s off) on a quiet channel: no lock, no hunting. */
    @Test
    fun carrierThatComesAndGoes() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 328)
        s.carrier = { t -> if (t % 60_000 in 30_000 until 50_000) -60.0 else null }
        s.run(3_600_000)
        s.report("carrierThatComesAndGoes")
        assertEquals("${s.notes}", Int.MAX_VALUE, s.ag.lockTenth)
        assertFalse("${s.notes}", s.notes.any { it.second.startsWith("übersteuert") })
        assertTrue("changes ${s.changes.size}", s.changesIn(600_000, 3_600_000) <= 2 * 50)
        // the probe happens once
        assertEquals(1, s.notes.count { it.second.startsWith("Probe: höchste") })
    }

    /** Clipping at the top: the probe ends under it within seconds, the prompt rule and the memory take over. */
    @Test
    fun clippingAtTheTop() {
        val s = Stick(AutoGain.DIGITAL_VOICE, 0)
        s.carrier = { t -> if (t < 2_000) -95.0 else -48.0 }  // -3.5 dBFS at the top
        s.run(120_000)
        s.report("clippingAtTheTop")
        val clipped = s.trace.count { s.read(it.second, it.first)[0] > AutoGain.DIGITAL_VOICE.clipDown }
        assertTrue("clipped ${clipped * 150} ms: ${s.changes}", clipped * 150 <= 5_000)
        assertTrue("${s.read(s.gain).toList()}", s.read(s.gain)[1] <= AutoGain.DIGITAL_VOICE.highDbfs)
    }
}
