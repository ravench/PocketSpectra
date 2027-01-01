// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.Demod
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
 * The gain control as a state machine against a simulated stick: noise and signals at the antenna,
 * the tuner's gain, and what the engine measures from it every 150 ms (RMS in dBFS, share of
 * clipped samples for noise-like signals, RMS compressed under full scale when it clips).
 */
class AutoGainTest {
    /** HackRF: LNA, VGA and the amplifier at the antenna as one table, 0 to 116 dB in 2 dB steps (59 steps). */
    private val hackrf = (0..116 step 2).map { it * 10 }

    /** R820T/R828D (librtlsdr). */
    private val gains = listOf(0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328, 338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496)

    /** E4000 without its negative step: steps of up to 8 dB. */
    private val e4000 = listOf(15, 40, 65, 90, 115, 140, 165, 190, 215, 240, 290, 340, 420)

    /** Tables with steps below 0 dB (librtlsdr: e4k_gains, fc0012_gains, fc0013_gains). */
    private val e4000Full = listOf(-10) + e4000
    private val fc0012 = listOf(-99, -40, 71, 179, 192)
    private val fc0013 = listOf(-99, -73, -65, -63, -60, -58, -54, 58, 61, 63, 65, 67, 68, 70, 71, 179, 181, 182, 184, 186, 188, 191, 197)

    /** Complementary error function (Abramowitz/Stegun 7.1.26, error under 1.5e-7). */
    private fun erfc(x: Double): Double {
        val t = 1 / (1 + 0.3275911 * x)
        val y = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))))
        return y * exp(-x * x)
    }

    /**
     * What the engine measures with the tuner at [gainTenth]: band noise [noiseDb] and a signal
     * [signalDb] (null: none) at the antenna, the ADC's own floor at [floorDbfs]. Gaussian I and Q
     * (power split evenly): a sample clips beyond full scale on its axis. [outsideDb]: a signal
     * outside the tuner filter. It never reaches the ADC itself; what the reading gets is the
     * third-order product the stages before the filter make of it ([product]).
     */
    private fun reading(gainTenth: Int, noiseDb: Double, signalDb: Double? = null, extraClip: Double = 0.0, floorDbfs: Double = -55.0, outsideDb: Double? = null): DoubleArray {
        val g = gainTenth / 10.0
        var pow = 10.0.pow((noiseDb + g) / 10) + 10.0.pow(floorDbfs / 10)
        if (signalDb != null) pow += 10.0.pow((signalDb + g) / 10)
        if (outsideDb != null) pow += 10.0.pow(product(outsideDb, g) / 10)
        val clip = minOf(0.5, erfc(1 / sqrt(pow)) + extraClip)
        return doubleArrayOf(clip, minOf(10 * log10(pow), -1.0), 360_000.0)
    }

    /**
     * The 8-bit ADC's floor: with nothing at the input the samples alternate between the two codes
     * around the middle, half a step of 127.5 each, 20 log10(0.5 / 127.5) dBFS. Recordings of a quiet
     * channel at 240 kS/s sit there (#54); the other tests keep the -55 dBFS they were written with.
     */
    private val quantFloor = 20 * log10(0.5 / 127.5)

    /**
     * Level (dBFS) of the third-order product in the channel from a signal [outsideDb] outside the
     * tuner filter at [gainDb]: 3 dB per dB of the signal after the gain, as strong as that signal
     * where it would reach [INTERCEPT_DBFS] (the usual intercept model; the stage's real intercept
     * differs per tuner and gain split, the slope does not).
     */
    private fun product(outsideDb: Double, gainDb: Double) = 3 * (outsideDb + gainDb) - 2 * INTERCEPT_DBFS

    /** The control and the gain it set, one reading every 150 ms. */
    private class Sim(profile: AutoGain.Profile, val gains: List<Int>, var gain: Int) {
        val ag = AutoGain(profile).also { it.acquire(0) }
        var t = 0L
        val changes = mutableListOf<Pair<Long, Int>>()
        var maxGain = gain
        var lastClip = -1L  // last reading that clipped more than the profile allows
        val trace = mutableListOf<Triple<Long, Int, Boolean>>()  // time, gain, clipped
        var stored: Int? = null  // what Radio would store: the band's own gain once measured, not while acquiring
        var storedAt = -1L

        fun run(ms: Long, level: (t: Long, gain: Int) -> DoubleArray) {
            val end = t + ms
            while (t < end) {
                t += 150
                val r = level(t, gain)
                if (r[0] > ag.profile.clipDown) lastClip = t
                trace += Triple(t, gain, r[0] > ag.profile.clipDown)
                ag.step(r, t, gains, gain)?.let { gain = it; changes += t to it; maxGain = maxOf(maxGain, it) }
                if (!ag.acquiring && ag.bandMeasured && ag.bandTenth != stored) { stored = ag.bandTenth; storedAt = t }
            }
        }

        /** Runs until acquisition ends; its duration. */
        fun acquire(rounds: Int = AutoGain.ACQUIRE_ROUNDS, level: (t: Long, gain: Int) -> DoubleArray): Long {
            ag.acquire(t, rounds)
            val t0 = t
            while (ag.acquiring && t - t0 < 10_000) run(150, level)
            return t - t0
        }

        fun changesAfter(t0: Long) = changes.count { it.first > t0 }

        /** Share of the readings after [t0] with the gain at least [db] under [ref]. */
        fun shareUnder(t0: Long, ref: Int, db: Int = 20): Double =
            trace.filter { it.first > t0 }.let { r -> r.count { it.second <= ref - db * 10 }.toDouble() / r.size }

        /** Overs (start, end) whose first 300 ms clipped. */
        fun clippedStarts(overs: List<LongRange>): Int =
            overs.count { o -> trace.any { it.first in o.first..(o.first + 300) && it.third } }
    }

    private companion object {
        /** Third-order intercept of the stages before the tuner filter, as a level after the gain (dBFS). */
        const val INTERCEPT_DBFS = 0.0
    }

    private fun inWindow(p: AutoGain.Profile, r: DoubleArray) = r[1] in p.lowDbfs..p.highDbfs && r[0] <= p.clipDown

    @Test
    fun everyReceivingFunctionHasAProfile() {
        assertEquals(AutoGain.ADSB, AutoGain.profileFor(Function.ADSB))
        assertEquals(AutoGain.DAB, AutoGain.profileFor(Function.DAB))
        assertEquals(AutoGain.PACKET, AutoGain.profileFor(Function.ISM))
        assertEquals(AutoGain.PACKET, AutoGain.profileFor(Function.AIS))
        assertEquals(AutoGain.DIGITAL, AutoGain.profileFor(Function.TETRA))
        assertEquals(AutoGain.DIGITAL_VOICE, AutoGain.profileFor(Function.DIGIVOICE))
        assertEquals(AutoGain.SAT, AutoGain.profileFor(Function.LRPT))
        assertEquals(AutoGain.ANALOG, AutoGain.profileFor(Function.RADIO))
        assertEquals(AutoGain.ANALOG, AutoGain.profileFor(Function.RADIO, Demod.NFM))
        assertEquals(AutoGain.WFM, AutoGain.profileFor(Function.RADIO, Demod.WFM))
        // FM broadcast is held lower than the other analog modes (#76: RDS decodes best there)
        assert(AutoGain.WFM.highDbfs < AutoGain.ANALOG.highDbfs && AutoGain.WFM.startTenthDb < AutoGain.ANALOG.startTenthDb)
        assertEquals(AutoGain.ANALOG, AutoGain.profileFor(Function.FT8))
        assertNull(AutoGain.profileFor(Function.IDLE))
        for (f in Function.entries) if (f != Function.IDLE) {
            for (p in listOfNotNull(AutoGain.profileFor(f), AutoGain.profileFor(f, Demod.WFM))) {
            assert(p.lowDbfs < p.highDbfs && p.clipUpMax < p.clipDown) { f }
            // a step up waits longer than the pauses of PMR and packets, and longer than a slow decision
            assert(p.holdMs >= 20_000 && p.holdMs > p.settleMs + p.intervalMs) { f }
            // one acquisition round is short against the slow interval
            assert(p.acquireMs * 4 <= p.intervalMs) { f }
            }
        }
    }

    @Test
    fun slowDecision() {
        val p = AutoGain.ADSB
        assertEquals(386, AutoGain.decide(p, 1e-3, -35.0, gains, 402, quiet = true))   // clipping: down
        assertEquals(372, AutoGain.decide(p, 1e-2, -35.0, gains, 402, quiet = true))   // heavy: two steps
        assertEquals(421, AutoGain.decide(p, 0.0, -40.0, gains, 402, quiet = true))    // quiet and low: up
        assertEquals(402, AutoGain.decide(p, 0.0, -40.0, gains, 402, quiet = false))   // a strong moment in the hold: stay
        assertEquals(402, AutoGain.decide(p, 0.0, -40.0, gains, 402, quiet = true, limit = 402))   // the remembered signal fits up to here: stay
        assertEquals(372, AutoGain.decide(p, 0.0, -28.0, gains, 402, quiet = false, limit = 372))  // ... and only up to here: down to it
        assertEquals(402, AutoGain.decide(p, 0.0, -50.0, gains, 229, quiet = true, band = 402))    // back to the band's own gain at once
        assertEquals(372, AutoGain.decide(p, 0.0, -50.0, gains, 229, quiet = true, limit = 380, band = 402))  // but not above the memory
        assertEquals(297, AutoGain.decide(p, 0.0, -20.0, gains, 402, quiet = false))   // too loud: to the window's middle
        assertEquals(402, AutoGain.decide(p, 1e-4, -40.0, gains, 402, quiet = true))   // some clipping: no step up
        assertEquals(496, AutoGain.decide(p, 0.0, -60.0, gains, 496, quiet = true))    // at the top
        assertEquals(0, AutoGain.decide(p, 0.5, -1.0, gains, 0, quiet = true))         // at the bottom
    }

    @Test
    fun acquisitionDecision() {
        val p = AutoGain.DAB  // window -23..-16, middle -19.5
        assertEquals(280, AutoGain.acquireStep(p, 0.0, -20.0, -19.5, gains, 280))       // inside: stay
        assertEquals(207, AutoGain.acquireStep(p, 0.0, -14.0, -13.5, gains, 280))       // 5.5 dB too loud: to the middle
        assertEquals(445, AutoGain.acquireStep(p, 0.0, -40.0, -39.5, gains, 280))       // 18 dB too quiet: to -22 at most
        assertEquals(77, AutoGain.acquireStep(p, 0.01, -2.0, -1.0, gains, 280))         // heavy clipping: 20 dB down
        assertEquals(229, AutoGain.acquireStep(p, 5e-4, -18.0, -17.0, gains, 280))      // light clipping: two steps at least
        assertEquals(328, AutoGain.acquireStep(p, 0.0, -30.0, -21.0, gains, 280))       // the loudest moment limits the way up
        assertEquals(280, AutoGain.acquireStep(p, 0.0, -30.0, -15.0, gains, 280))       // a burst over the window: no step up
    }

    /** The engine reading that may hold samples from before a change is dropped; nothing is decided before the window is full. */
    @Test
    fun waitsForAFullWindow() {
        val ag = AutoGain(AutoGain.ANALOG)
        ag.acquire(0)
        assertNull(ag.step(doubleArrayOf(0.0, -60.0, 0.0), 150, gains, 300))     // no samples yet (engine skips the old ones)
        assertNull(ag.step(doubleArrayOf(0.4, -1.0, 1e5), 300, gains, 300))      // first one with samples: dropped
        for (t in 450L..750L step 150) assertNull(ag.step(doubleArrayOf(0.0, -45.0, 1e5), t, gains, 300))
        assertEquals(445, ag.step(doubleArrayOf(0.0, -45.0, 1e5), 900, gains, 300))  // 600 ms measured: up by 14.5 dB at once
        assertTrue(ag.acquiring)  // and measures again
    }

    /** Acquisition: from a weak band (high gain) to a strong one, and back. Bounded and quick. */
    @Test
    fun bandChangeIsFoundWithinSeconds() {
        val p = AutoGain.ANALOG
        // weak to strong: the gain came from a quiet band (49.6 dB), a station clips the ADC hard
        val s = Sim(p, gains, 496)
        val strong = { _: Long, g: Int -> reading(g, -80.0, -50.0) }
        val ms = s.acquire(level = strong)
        assertTrue("weak -> strong took $ms ms", ms <= 3_000)
        assertTrue("level after acquisition: ${reading(s.gain, -80.0, -50.0).toList()}", inWindow(p, reading(s.gain, -80.0, -50.0)))
        // strong to weak: from there to a band with only noise
        val weak = { _: Long, g: Int -> reading(g, -80.0) }
        val ms2 = s.acquire(level = weak)
        assertTrue("strong -> weak took $ms2 ms", ms2 <= 3_000)
        assertTrue("gain after acquisition ${s.gain}", s.gain >= 445)
        // and it stays: tracking makes no big move afterwards
        val before = s.gain
        s.run(60_000, weak)
        assertTrue(kotlin.math.abs(s.gain - before) <= 20)
    }

    /** Already right: one measurement, no change. */
    @Test
    fun acquisitionLeavesARightGain() {
        val s = Sim(AutoGain.DIGITAL, gains, 280)
        val ms = s.acquire { _, g -> reading(g, -90.0, -50.0) }  // -22 dBFS: inside -26..-18
        assertTrue(ms <= 1_000)
        assertEquals(0, s.changes.size)
    }

    /** A strong carrier appears while tracking: down within seconds, not one step per interval, and it stays down. */
    @Test
    fun strongCarrierAppearing() {
        val p = AutoGain.ANALOG
        val s = Sim(p, gains, 496)
        s.run(30_000) { _, g -> reading(g, -80.0) }
        val t0 = s.t
        s.run(60_000) { _, g -> reading(g, -80.0, -48.0) }
        assertTrue("still clipping ${s.lastClip - t0} ms after the carrier came", s.lastClip - t0 <= 4_000)
        val down = s.gain
        assertTrue(s.changes.filter { it.first > t0 }.zipWithNext().all { (a, b) -> b.second <= a.second })  // never up meanwhile
        assertTrue(inWindow(p, reading(down, -80.0, -48.0)))
    }

    /** Sustained light clipping: one step down within 2.5 s (the slow decision would need 6.5 s). */
    @Test
    fun sustainedClippingStepsDownPromptly() {
        val p = AutoGain.ANALOG
        val s = Sim(p, gains, 280)
        s.run(20_000) { _, g -> reading(g, -90.0, -50.0) }
        val t0 = s.t
        val g0 = s.gain
        s.run(10_000) { _, g -> reading(g, -90.0, -50.0, extraClip = if (g >= g0) 1e-3 else 0.0) }
        val first = s.changes.first { it.first > t0 }
        assertTrue("first step after ${first.first - t0} ms", first.first - t0 <= 2_500)
        assertTrue(first.second < g0)
    }

    /**
     * AM with deep modulation: syllables raise the block power by up to 3 dB over the carrier,
     * pauses between words drop the modulation, a loud word touches full scale now and then. The
     * gain must not follow any of it.
     */
    @Test
    fun amEnvelopeIsNotFollowed() {
        val p = AutoGain.ANALOG
        val s = Sim(p, gains, 328)
        fun am(t: Long, g: Int): DoubleArray {
            val word = (t / 1_200) % 3 != 2L                         // words of 2.4 s, then 1.2 s pause
            val syllable = word && (t / 150) % 2 == 0L               // about three syllables a second
            val m = if (syllable) 1.0 else if (word) 0.4 else 0.0     // modulation depth
            val carrier = -52.0 + 10 * log10(1 + m * m / 2) + (if (syllable && (t / 1_650) % 2 == 0L) 1.2 else 0.0)
            val loud = syllable && t % 1_950 < 150                   // one block every ~2 s touches full scale
            return reading(g, -95.0, carrier, extraClip = if (loud) 2e-3 else 0.0)
        }
        s.run(3_000) { t, g -> am(t, g) }
        val g0 = s.gain
        val t0 = s.t
        s.run(600_000) { t, g -> am(t, g) }
        assertEquals("gain moves under AM: ${s.changes.filter { it.first > t0 }}", 0, s.changesAfter(t0))
        assertEquals(g0, s.gain)
    }

    /**
     * AM near full scale while someone talks without a pause: now and then a syllable lifts a
     * reading over [AutoGain.FIT_DBFS] without clipping. A single reading moves nothing at once while
     * the signal is there (the prompt step down needs 1.5 s of clipping); at most one slow step down.
     */
    @Test
    fun amPeaksNearFullScaleWhileTalking() {
        val s = Sim(AutoGain.ANALOG, gains, 328)
        fun am(t: Long, g: Int): DoubleArray {
            val syllable = (t / 150) % 2 == 0L                      // over the window: the signal is there
            val peak = syllable && t % 2_100 < 150                  // about -9 dBFS, clips less than 1e-4
            return reading(g, -95.0, -51.5 + (if (syllable) 1.8 else 0.6) + (if (peak) 8.0 else 0.0))
        }
        s.run(600_000) { t, g -> am(t, g) }
        // at most one slow step down (the memory says the peaks come close to full scale), not at the peak itself
        assertTrue("changes ${s.changes}", s.changes.size <= 1 && s.changes.all { it.first >= AutoGain.ANALOG.settleMs + AutoGain.ANALOG.intervalMs && it.second < 328 })
    }

    /**
     * PMR: 2 s transmissions every 20 s from a near handheld, a quiet band between them. In the
     * pauses the gain must not creep up to where the next transmission would start overloaded: a
     * rise only as far as the transmissions stay inside the window, never more often than the
     * correction after the acquisition allows.
     */
    @Test
    fun noCreepInPmrPauses() {
        val p = AutoGain.ANALOG
        val s = Sim(p, gains, 254)
        fun pmr(t: Long, g: Int) = reading(g, -85.0, if (t % 20_000 < 2_000) -40.0 else null)
        s.run(3_000) { t, g -> pmr(t, g) }
        val g0 = s.gain
        val t0 = s.t
        s.run(600_000) { t, g -> pmr(t, g) }
        val ups = s.changes.filter { it.first > t0 && it.second > g0 }
        assertTrue("gain went up from $g0: ${s.changes}", ups.size <= AutoGain.CORRECTION_TRIES && ups.all { reading(it.second, -85.0, -40.0)[1] <= AutoGain.ANALOG.highDbfs })
        assertTrue("transmissions clipped", s.lastClip < 0)
    }

    /** Pauses longer than the hold: up again, slowly, but the gain does not keep moving up and down. */
    @Test
    fun longPausesDoNotPump() {
        val p = AutoGain.PACKET
        val s = Sim(p, gains, 254)
        // own weather sensor: a 0.3 s burst every 90 s that clips above ~45 dB; quiet band
        fun sensor(t: Long, g: Int) = reading(g, -90.0, if (t % 90_000 < 300) -50.0 else null)
        s.run(1_800_000) { t, g -> sensor(t, g) }
        val late = s.changes.filter { it.first > 900_000 }
        assertTrue("still pumping in the second quarter hour: $late", late.size <= 2)
    }

    /**
     * Up only slowly: after a strong signal ends the gain rises during the hold only as far as the
     * signal's readings would stay inside the window, the rest after the hold; beyond that at most
     * one step per settle + interval.
     */
    @Test
    fun upIsSlowAndHeld() {
        val p = AutoGain.ANALOG
        val s = Sim(p, gains, 207)
        s.run(10_000) { _, g -> reading(g, -90.0, -40.0) }
        val end = s.t
        s.run(120_000) { _, g -> reading(g, -90.0) }
        val ups = s.changes.filter { it.first > end }
        assertTrue(ups.isNotEmpty())
        val early = ups.filter { it.first - end < p.holdMs }
        assertTrue("$ups", early.all { reading(it.second, -90.0, -40.0)[1] <= p.highDbfs })
        // the band was acquired during the signal: corrections (at most two jumps within 1.5 s each), then single slow steps
        val late = ups.filter { it.first - end >= p.holdMs }
        val slow = late.dropWhile { it.first - late.first().first <= 1_500 }
        assertTrue("$ups", late.size - slow.size in 1..2 && slow.zipWithNext().all { (a, b) -> b.first - a.first >= p.settleMs + p.intervalMs })
    }

    /**
     * A level between two steps: with the E4000's 8 dB step and ADS-B's 5 dB window the noise sits
     * 1 dB under the window at 34 dB and 7 dB over it at 42 dB. The gain must stay, not hunt.
     */
    @Test
    fun noHuntingBetweenTwoSteps() {
        val p = AutoGain.ADSB
        val s = Sim(p, e4000, 340)
        s.run(600_000) { _, g -> reading(g, -66.0) }
        assertEquals("changes: ${s.changes}", 0, s.changes.size)
    }

    /** The level jitters around the window's upper edge: one step down, then rest. */
    @Test
    fun noHuntingAtTheUpperEdge() {
        val p = AutoGain.DIGITAL
        val s = Sim(p, gains, 297)
        s.run(600_000) { t, g -> reading(g, -90.0, -47.8 + if ((t / 150) % 2 == 0L) 0.6 else -0.6) }
        assertTrue("changes: ${s.changes}", s.changes.size <= 1)
    }

    /**
     * DAB+ scan: every channel is acquired on its own in two rounds (as the scan does), from
     * wherever the last one left the gain, in about a second at most.
     */
    @Test
    fun dabScanChannels() {
        val p = AutoGain.DAB
        val s = Sim(p, gains, 166)  // stored low for a strong local ensemble
        val channels = listOf(null, -55.0, null, -85.0, -45.0, null, -70.0, -30.0, null)
        val times = mutableListOf<Long>()
        for (sig in channels) {
            val ms = s.acquire(2) { _, g -> reading(g, -95.0, sig) }
            times += ms
            assertTrue("channel $sig took $ms ms", ms <= 1_200)
            val r = reading(s.gain, -95.0, sig)
            if (sig == null || sig < -80) assertTrue("empty or weak channel: gain ${s.gain}", s.gain >= 480)
            else assertTrue("ensemble $sig: ${r.toList()} at ${s.gain}", r[0] <= p.clipDown && r[1] <= p.highDbfs + 3)
        }
    }

    @Test
    fun stepsInsideTheTable() {
        val s = Sim(AutoGain.ANALOG, gains, 496)
        s.acquire { _, g -> reading(g, -20.0) }   // overloaded even at 0 dB
        assertEquals(0, s.gain)
        assertFalse(s.ag.acquiring)
        s.acquire { _, g -> reading(g, -150.0) }  // nothing at all, ADC floor only
        assertEquals(496, s.gain)
    }

    // --- Sequences of the review of the first version: strong intermittent signals -------------

    /** Overs of [lenMs] separated by the pauses [pauses] (repeated) until [totalMs]; the first starts at [startMs]. */
    private fun overs(startMs: Long, lenMs: Long, pauses: List<Long>, totalMs: Long): List<LongRange> {
        val r = mutableListOf<LongRange>()
        var t = startMs
        var k = 0
        while (t < totalMs) { r += t until t + lenMs; t += lenMs + pauses[k++ % pauses.size] }
        return r
    }

    private fun on(overs: List<LongRange>, t: Long) = overs.any { t in it }

    /** A quiet band (49.6 dB), acquired; the band's own gain. */
    private fun quietBand(p: AutoGain.Profile, noise: Double = -80.0): Sim {
        val s = Sim(p, gains, 300)
        s.acquire { _, g -> reading(g, noise) }
        s.run(10_000) { _, g -> reading(g, noise) }
        return s
    }

    /**
     * A handheld beside the stick for 5 s, once: the gain comes down while it sends and stays down
     * for the hold (protecting against it costs too much to keep it longer), then goes back in one
     * step. The first version kept the gain near the bottom for about 12 minutes.
     */
    @Test
    fun handheldBesideTheStickOnce() {
        val s = quietBand(AutoGain.ANALOG)
        val band = s.gain
        val o = listOf(s.t + 1_000 until s.t + 6_000)
        s.run(900_000) { t, g -> reading(g, -80.0, if (on(o, t)) -10.0 else null) }
        val back = s.trace.first { it.first > o[0].last && it.second >= band }.first - o[0].last
        // forgotten after the hold (protecting against it would cost 49.6 dB), then back in one step
        assertTrue("back at the band's gain $back ms after the handheld", back in AutoGain.ANALOG.holdMs..AutoGain.ANALOG.holdMs + 8_000)
        assertTrue("changes ${s.changes}", s.changes.size <= 6)
    }

    /** One's own handheld beside the stick, 5 s every 2 minutes for an hour: about a minute down after each over, not the whole hour. */
    @Test
    fun ownHandheldEveryTwoMinutes() {
        val s = quietBand(AutoGain.ANALOG)
        val band = s.gain
        val t0 = s.t
        val o = overs(t0 + 1_000, 5_000, listOf(115_000), t0 + 3_600_000)
        s.run(3_600_000) { t, g -> reading(g, -80.0, if (on(o, t)) -10.0 else null) }
        val under = s.shareUnder(t0, band)
        assertTrue("share of the hour 20 dB or more under the band's gain: $under", under <= 0.6)
        assertTrue("changes ${s.changesAfter(t0)}", s.changesAfter(t0) <= 4 * 30)  // about 2-3 per over: down, back
    }

    /** A signal that clips even at the lowest step does not pin the gain there. */
    @Test
    fun unfixableSignalDoesNotPin() {
        val s = quietBand(AutoGain.ANALOG)
        val band = s.gain
        val o = listOf(s.t + 1_000 until s.t + 15_000)
        s.run(120_000) { t, g -> reading(g, -80.0, if (on(o, t)) 5.0 else null) }
        val back = s.trace.first { it.first > o[0].last && it.second >= band }.first - o[0].last
        assertTrue("back $back ms after", back in AutoGain.ANALOG.holdMs..AutoGain.ANALOG.holdMs + 8_000)
    }

    /**
     * PMR at -45 dB (fits at 33.8 dB, the band wants 49.6), 3 s overs, pauses from 5 s to 5
     * minutes, an hour each: after the first over no over starts overloaded, few gain changes,
     * no time 20 dB under the band's gain.
     */
    @Test
    fun pmrOversWithPausesUpToFiveMinutes() {
        for (pause in listOf(5_000L, 30_000L, 61_000L, 120_000L, 300_000L)) {
            val s = quietBand(AutoGain.ANALOG)
            val band = s.gain
            val t0 = s.t
            val o = overs(t0 + 1_000, 3_000, listOf(pause), t0 + 3_600_000)
            s.run(3_600_000) { t, g -> reading(g, -80.0, if (on(o, t)) -45.0 else null) }
            assertEquals("pause $pause: overs starting clipped after the first", 0, s.clippedStarts(o.drop(1)))
            assertTrue("pause $pause: changes ${s.changes.filter { it.first > t0 }}", s.changesAfter(t0) <= 6)
            assertTrue("pause $pause: time 20 dB under where it fits", s.shareUnder(t0, 338) == 0.0)
            // where the station fits, not lower (a blind 20 dB step during the first over is corrected in it)
            if (pause >= 30_000) assertTrue("pause $pause: gains ${s.trace.filter { it.first > t0 + 20_000 }.map { it.second }.toSet()}", s.trace.filter { it.first > t0 + 20_000 }.all { it.second == 338 })
        }
    }

    /** A strong neighbour (-40 dB) at irregular pauses of 50-70 s: the same. */
    @Test
    fun strongNeighbourAtIrregularPauses() {
        val rnd = java.util.Random(7)
        val pauses = List(80) { 50_000L + rnd.nextInt(20_001) }
        val s = quietBand(AutoGain.ANALOG)
        val t0 = s.t
        val o = overs(t0 + 1_000, 4_000, pauses, t0 + 3_600_000)
        s.run(3_600_000) { t, g -> reading(g, -80.0, if (on(o, t)) -40.0 else null) }
        assertEquals(0, s.clippedStarts(o.drop(1)))
        assertTrue("changes ${s.changesAfter(t0)}", s.changesAfter(t0) <= 6)
    }

    /**
     * A one-off 3 s burst at -40 dB (fits at 29.7 dB): the gain lands where it fits, not lower,
     * and stays there while the memory lasts (10 minutes after it), then rises again.
     */
    @Test
    fun oneOffBurst() {
        val s = quietBand(AutoGain.ANALOG)
        val band = s.gain
        val o = listOf(s.t + 1_000 until s.t + 4_000)
        s.run(1_200_000) { t, g -> reading(g, -80.0, if (on(o, t)) -40.0 else null) }
        val after = s.trace.filter { it.first > o[0].last }
        assertTrue("lowest ${after.minOf { it.second }}", after.minOf { it.second } >= 280)  // not under where it fits
        val backAt = after.first { it.second >= band }.first - o[0].last
        assertTrue("back at the band's gain after $backAt ms", backAt in AutoGain.MEMORY_MS..AutoGain.MEMORY_MS + 240_000)
    }

    /** A weather satellite rising out of the noise to near full scale and setting again, then nothing. */
    @Test
    fun satellitePass() {
        val p = AutoGain.SAT
        val s = quietBand(p, noise = -82.0)
        val band = s.gain
        val t0 = s.t
        val pass = 720_000L
        fun sat(t: Long): Double? = (t - t0).let { if (it in 0..pass) -95.0 + 47 * kotlin.math.sin(Math.PI * it / pass) else null }
        s.run(pass + 900_000) { t, g -> reading(g, -82.0, sat(t)) }
        val clipped = s.trace.count { it.third } * 150
        assertTrue("clipped $clipped ms", clipped <= 6_000)
        assertTrue("gain ${s.gain} after the pass", s.gain >= band - 20)
    }

    /** A short-wave station fading by 20 dB with a period of 40 s, for an hour: the gain stays. */
    @Test
    fun shortWaveFading() {
        val s = Sim(AutoGain.ANALOG, gains, 300)
        fun hf(t: Long, g: Int) = reading(g, -85.0, -70.0 + 10 * kotlin.math.sin(2 * Math.PI * t / 40_000))
        s.acquire { t, g -> hf(t, g) }
        val t0 = s.t
        s.run(3_600_000) { t, g -> hf(t, g) }
        assertTrue("changes ${s.changes.filter { it.first > t0 }}", s.changesAfter(t0) <= 3)
        assertTrue(s.trace.none { it.first > t0 && it.third })
    }

    /** Four hours of PMR traffic: overs of 2-8 s from two stations, pauses of 5 s to 7 minutes. */
    @Test
    fun hoursOfTraffic() {
        val rnd = java.util.Random(11)
        val s = quietBand(AutoGain.ANALOG)
        val band = s.gain
        val t0 = s.t
        val o = mutableListOf<Pair<LongRange, Double>>()
        var t = t0 + 1_000
        while (t < t0 + 14_400_000) {
            val len = 2_000L + rnd.nextInt(6_001)
            o += (t until t + len) to if (rnd.nextBoolean()) -45.0 else -60.0
            t += len + 5_000 + rnd.nextInt(415_001)
        }
        s.run(14_400_000) { tt, g -> reading(g, -80.0, o.firstOrNull { tt in it.first }?.second) }
        // an over of the strong station more than the memory's time after its last one may clip at its start
        val strong = o.filter { it.second == -45.0 }.map { it.first }
        val expected = strong.drop(1).filterIndexed { k, ov -> ov.first - strong[k].last > AutoGain.MEMORY_MS }
        val starts = s.clippedStarts(strong.drop(1) - expected.toSet())
        assertEquals("overs starting clipped within the memory's time", 0, starts)
        assertTrue("changes ${s.changesAfter(t0)}", s.changesAfter(t0) <= 30)
        // a heavy step down (20 dB) can land a few dB under where the station fits (28.0 instead of
        // 33.8; the table step under 29.6 is 28.0, 21.6 dB under the band) until the next pause longer than the hold
        assertTrue("share 20 dB under ${s.shareUnder(t0, band)}", s.shareUnder(t0, band) <= 0.06)
        assertTrue("share 22 dB under ${s.shareUnder(t0, band, 22)}", s.shareUnder(t0, band, 22) == 0.0)
    }

    /** A narrower front end keeps what is known; a wider one may step down at once, never up. */
    @Test
    fun frontEndChanges() {
        val s = quietBand(AutoGain.ANALOG)
        val o = listOf(s.t + 1_000 until s.t + 4_000)
        s.run(10_000) { t, g -> reading(g, -80.0, if (on(o, t)) -45.0 else null) }
        val mem = s.ag.memoryTenth
        val g0 = s.gain
        s.ag.frontEndChanged(s.t, widened = false)
        s.run(30_000) { _, g -> reading(g, -80.0) }
        assertEquals(mem, s.ag.memoryTenth)
        assertEquals(g0, s.gain)  // no rise while the memory lasts
        s.ag.frontEndChanged(s.t, widened = true)
        assertTrue(s.ag.acquiring)
        s.run(1_000) { _, g -> reading(g, -80.0, -40.0) }  // the wider filter lets a strong neighbour in
        assertTrue("gain ${s.gain}", s.gain < g0)
        assertFalse(s.ag.acquiring)
        assertEquals(mem, s.ag.memoryTenth)
    }

    // --- Second review: strong stations with short gaps, no path up at traffic rate ------------

    /** Overs of random length [minMs]..[maxMs] with gaps [gapMs] until [totalMs]. */
    private fun traffic(rnd: java.util.Random, startMs: Long, minMs: Long, maxMs: Long, gapMs: Long, totalMs: Long): List<LongRange> {
        val r = mutableListOf<LongRange>()
        var t = startMs
        while (t < totalMs) { val len = minMs + rnd.nextInt((maxMs - minMs + 1).toInt()); r += t until t + len; t += len + gapMs }
        return r
    }

    /**
     * No rise at the rate of the traffic: at most [maxRises] while it goes on; one in a gap only a
     * hold after the last clipped reading (inside an over: the correction of a blind step down),
     * and never one that lets the next over start clipped, unless that over is [beyond] what the
     * traffic before it showed.
     */
    private fun Sim.noRiseIntoTraffic(o: List<LongRange>, maxRises: Int = 2, beyond: (Int) -> Boolean = { false }): Boolean {
        val rises = changes.zipWithNext().filter { (a, b) -> b.first in o.first().first..o.last().last && b.second > a.second }.map { it.second }
        val held = rises.filter { r -> o.none { r.first in it } }.all { r -> trace.lastOrNull { it.first < r.first && it.third }.let { c -> c == null || r.first - c.first >= ag.profile.holdMs } }
        val nextClean = rises.all { r -> o.indexOfFirst { it.first > r.first }.let { n -> n < 0 || clippedStarts(listOf(o[n])) == 0 || beyond(n) } }
        return rises.size <= maxRises && held && nextClean
    }

    /**
     * Stations from -10 dB (a handheld beside the stick) to -45 dB, overs of 3-20 s, gaps of 1.5 s
     * to 40 s, an hour each: from the third over on none starts clipped (the second only if the
     * first was too short to find where the station fits), few changes, the gain never rises while
     * the traffic goes on.
     */
    @Test
    fun strongStationsWithShortGaps() {
        for (level in listOf(-10.0, -20.0, -30.0, -38.0, -45.0)) for (gap in listOf(1_500L, 3_000L, 10_000L, 40_000L)) {
            val s = quietBand(AutoGain.ANALOG)
            val t0 = s.t
            val o = traffic(java.util.Random(level.toLong() * 7 + gap), t0 + 1_000, 3_000, 20_000, gap, t0 + 3_600_000)
            s.run(3_600_000) { t, g -> reading(g, -80.0, if (on(o, t)) level else null) }
            val what = "station $level dB, gaps ${gap / 1000.0} s"
            // a first over shorter than the steps down to where it fits leaves only a bound: the
            // second may still start clipped; from the third on none
            assertTrue("$what: overs starting clipped after the first: ${s.clippedStarts(o.drop(1))}", s.clippedStarts(o.drop(1)) <= 1)
            assertEquals("$what: overs starting clipped after the second", 0, s.clippedStarts(o.drop(2)))
            assertTrue("$what: changes ${s.changes.filter { it.first > t0 }}", s.changesAfter(t0) <= 9)
            assertTrue("$what: rise during the traffic ${s.changes}", s.noRiseIntoTraffic(o))
            // with gaps of a few seconds the station is there most of the time: the band's level. A
            // rise after the hold keeps it inside the window, so the slow "too loud" decision does
            // not take the gain straight down again (a blind step's correction inside an over may
            // be undone: the over then is the band's level)
            val undone = s.changes.windowed(3).filter { (a, b, c) -> b.second > a.second && !on(o, b.first) && c.second < a.second && c.first - b.first < 60_000 }
            if (gap <= 3_000) assertTrue("$what: rise undone ${undone.map { it.map { c -> c.second } }}", undone.isEmpty())
        }
    }

    /** SSB-like speech: 0.6 s of talk, 1.2 s gaps, for an hour. */
    @Test
    fun ssbSpeech() {
        for (level in listOf(-20.0, -30.0, -40.0)) {
            val s = quietBand(AutoGain.ANALOG)
            val t0 = s.t
            val o = overs(t0 + 1_000, 600, listOf(1_200L), t0 + 3_600_000)
            s.run(3_600_000) { t, g -> reading(g, -80.0, if (on(o, t)) level else null) }
            assertTrue("$level dB: changes ${s.changes.filter { it.first > t0 }}", s.changesAfter(t0) <= 9)
            assertTrue("$level dB: rise during the speech", s.noRiseIntoTraffic(o))
            val clipped = s.trace.count { it.first > t0 + 60_000 && it.third }
            assertEquals("$level dB: readings clipped after the first minute", 0, clipped)
        }
    }

    /** Two stations, -38 and -46 dB, taking turns every minute (5 s overs). */
    @Test
    fun twoStationsTakingTurns() {
        val s = quietBand(AutoGain.ANALOG)
        val t0 = s.t
        val o = overs(t0 + 1_000, 5_000, listOf(55_000L), t0 + 3_600_000)
        s.run(3_600_000) { t, g -> reading(g, -80.0, o.indexOfFirst { t in it }.let { k -> if (k < 0) null else if (k % 2 == 0) -38.0 else -46.0 }) }
        assertTrue("changes ${s.changes.filter { it.first > t0 }}", s.changesAfter(t0) <= 9)
        assertEquals(0, s.clippedStarts(o.drop(1)))
    }

    /** A station whose overs vary by +-3 dB (6 s overs every 40 s): its class does not flip from over to over. */
    @Test
    fun stationVaryingByThreeDb() {
        for (level in listOf(-33.0, -35.0, -37.0)) {
            val rnd = java.util.Random(level.toLong())
            val s = quietBand(AutoGain.ANALOG)
            val t0 = s.t
            val o = overs(t0 + 1_000, 6_000, listOf(34_000L), t0 + 3_600_000)
            val lv = o.map { level - 3 + 6 * rnd.nextDouble() }
            s.run(3_600_000) { t, g -> reading(g, -80.0, o.indexOfFirst { t in it }.let { k -> if (k < 0) null else lv[k] }) }
            assertTrue("$level dB: changes ${s.changes.filter { it.first > t0 }}", s.changesAfter(t0) <= 9)
            assertTrue("$level dB: rise during the traffic ${s.changes}", s.noRiseIntoTraffic(o, maxRises = 3))
            assertTrue("$level dB: overs starting clipped ${s.clippedStarts(o)}", s.clippedStarts(o.drop(1)) <= 3)
        }
    }

    /**
     * A weaker station does not keep a stronger one's memory alive: one burst at -40 dB (fits at
     * 29.7), then a station at -45 dB (fits at 33.8) every 90 s. Once the burst is forgotten
     * (10 minutes), the gain goes up to where the station fits.
     */
    @Test
    fun weakerStationDoesNotKeepAStrongerOne() {
        val s = quietBand(AutoGain.ANALOG)
        val t0 = s.t
        val burst = listOf(t0 + 1_000 until t0 + 4_000)
        val o = overs(t0 + 30_000, 3_000, listOf(87_000L), t0 + 3_600_000)
        s.run(3_600_000) { t, g -> reading(g, -80.0, if (on(burst, t)) -40.0 else if (on(o, t)) -45.0 else null) }
        val late = s.trace.filter { it.first > t0 + AutoGain.MEMORY_MS + 240_000 }
        assertTrue("gain after the burst is forgotten: ${late.minOf { it.second }}..${late.maxOf { it.second }}", late.all { it.second == 338 })
        assertEquals(0, s.clippedStarts(o))
    }

    /** A station fading from -42 to -72 dB in 10 minutes: the gain follows it up, it is not held where the strongest over fitted for 10 minutes. */
    @Test
    fun fadingStationIsFollowed() {
        val s = quietBand(AutoGain.ANALOG)
        val band = s.gain
        val t0 = s.t
        val o = overs(t0 + 1_000, 3_000, listOf(27_000L), t0 + 1_800_000)
        s.run(1_800_000) { t, g -> reading(g, -80.0, if (on(o, t)) -42.0 - 30.0 * minOf(1.0, (t - t0) / 600_000.0) else null) }
        // the station is weak from about 10 min on: back at the band's gain within the memory's time after that
        val back = s.trace.first { it.first > t0 && it.second >= band }.first - t0
        assertTrue("back at the band's gain after ${back / 1000} s", back <= 600_000 + AutoGain.MEMORY_MS)
        assertTrue(s.trace.filter { it.first > t0 + 1_500_000 }.all { it.second >= band - 20 })
    }

    /**
     * Acquisition during an over: the band's gain is corrected at once as far as the over's
     * readings stay inside the window, and the rest in one jump after the hold.
     */
    @Test
    fun acquisitionDuringAnOverIsCorrectedOnce() {
        val s = Sim(AutoGain.ANALOG, gains, 300)
        val o = listOf(0L until 3_000L)
        s.acquire { t, g -> reading(g, -80.0, if (on(o, t)) -40.0 else null) }
        val acquired = s.gain
        assertTrue("acquired at $acquired during the over", acquired <= 254)
        s.run(120_000) { t, g -> reading(g, -80.0, if (on(o, t)) -40.0 else null) }
        val ups = s.changes.filter { it.second > acquired }
        val early = ups.filter { it.first < AutoGain.ANALOG.holdMs }
        assertTrue("ups $ups", early.all { reading(it.second, -80.0, -40.0)[1] <= AutoGain.ANALOG.highDbfs })
        // after the hold, at most two jumps a round apart (the ADC's own noise hides how quiet the band is at a low gain)
        val late = ups.filter { it.first >= AutoGain.ANALOG.holdMs }
        val jump = late.dropWhile { it.second < late.last().second - 100 }
        assertTrue("ups $ups", jump.size in 1..2 && late.last().second >= 480 && late.size - jump.size <= 1)
        assertTrue("ups at ${ups.map { it.first }} ms", jump.last().first - jump.first().first <= 1_500 && late.last().first <= AutoGain.ANALOG.holdMs + 20_000)
    }

    /** The memory's lifetime falls smoothly with the cost of protecting against the signal. */
    @Test
    fun lifetimeFollowsTheCost() {
        val s = quietBand(AutoGain.ANALOG)  // band at 49.6 dB
        val sorted = gains.sorted()
        val hold = AutoGain.ANALOG.holdMs
        assertEquals(AutoGain.MEMORY_MS, s.ag.lifetimeMs(445, sorted))  // 5 dB under the band
        assertEquals(AutoGain.MEMORY_MS, s.ag.lifetimeMs(297, sorted))  // 19.9 dB
        val l = listOf(280, 254, 207, 166, 125, 87).map { s.ag.lifetimeMs(it, sorted) }
        assertTrue("$l", l.zipWithNext().all { (a, b) -> b <= a } && l.first() < AutoGain.MEMORY_MS && l.first() > AutoGain.MEMORY_MS / 2)
        assertEquals(hold, s.ag.lifetimeMs(77, sorted))    // 41.9 dB
        assertEquals(hold, s.ag.lifetimeMs(-5, sorted))    // fits on no step
        // smooth: from step to step it falls by the geometric factor of the step's dB, a tenth per 20 dB
        for ((a, b) in sorted.zipWithNext()) {
            val la = s.ag.lifetimeMs(a, sorted).toDouble()
            val lb = s.ag.lifetimeMs(b, sorted).toDouble()
            if (la > hold && lb < AutoGain.MEMORY_MS) assertEquals("$a..$b", Math.pow(0.1, (b - a) / 200.0), la / lb, 0.01)
        }
    }

    /**
     * Bursts too short for the prompt step down (1.2 s every 4 s at -40 dB): the memory learns from
     * each and the gain goes down in the gap before the next one, so only the first few clip.
     */
    @Test
    fun shortBurstsAreLearnedInTheGaps() {
        val s = quietBand(AutoGain.ANALOG)
        val t0 = s.t
        val o = overs(t0 + 1_000, 1_200, listOf(2_800L), t0 + 600_000)
        s.run(600_000) { t, g -> reading(g, -80.0, if (on(o, t)) -40.0 else null) }
        assertEquals("bursts starting clipped after the fourth", 0, s.clippedStarts(o.drop(4)))
        assertTrue("${s.changes}", s.noRiseIntoTraffic(o))
    }

    // --- Third review: the way back up, stations that vary, more than eight transmissions ----

    /** The step at which a signal of [levelDb] at the antenna stays under [lineDbfs] (default [AutoGain.FIT_DBFS]), at most [top]. */
    private fun fitStep(levelDb: Double, top: Int = gains.last(), lineDbfs: Double = AutoGain.FIT_DBFS): Int =
        gains.lastOrNull { it <= minOf(top, Math.round((lineDbfs - levelDb) * 10).toInt()) } ?: gains.first()

    /**
     * One strong burst (-40 dB, fits at 29.7), then steady weak traffic (4 s overs every 30 or 50 s,
     * gaps shorter than the hold) for 2 hours. Once the burst is forgotten (10 minutes), the gain
     * goes back up, in one step, to where the weak station's overs reach the window's upper edge
     * (-17 dBFS, where the slow decision leaves them), at most the band's 49.6: the station's own
     * overs, which reach the window's lower edge at the low gain, do not keep it down. Here every
     * station takes it only that far (32.8 / 37.2 / 42.1 / 44.5). No over of the weak station clips.
     */
    @Test
    fun weakTrafficAfterABurstDoesNotHoldTheGainDown() {
        for (level in listOf(-50.0, -55.0, -60.0, -64.0)) for (period in listOf(30_000L, 50_000L)) {
            val s = quietBand(AutoGain.ANALOG)
            val band = s.gain
            val t0 = s.t
            val burst = listOf(t0 + 1_000 until t0 + 4_000)
            val o = overs(t0 + 20_000, 4_000, listOf(period - 4_000), t0 + 7_200_000)
            s.run(7_200_000) { t, g -> reading(g, -80.0, if (on(burst, t)) -40.0 else if (on(o, t)) level else null) }
            val what = "station $level dB every ${period / 1000} s"
            val target = fitStep(level, band, AutoGain.ANALOG.highDbfs)
            assertTrue("$what: over the window at the band's gain", target < band)
            val back = burst[0].last + AutoGain.MEMORY_MS + AutoGain.ANALOG.holdMs + 15_000
            val after = s.trace.filter { it.first >= back }
            assertTrue("$what: gains after ${(back - t0) / 1000} s: ${after.map { it.second }.toSet()}", after.all { it.second == target })
            assertEquals("$what: overs starting clipped", 0, s.clippedStarts(o))
            assertTrue("$what: changes ${s.changes.filter { it.first > t0 }}", s.changesAfter(t0) <= 2 * 9)
        }
    }

    /**
     * A station whose overs vary by 3 dB (Gaussian, 6 s every 40 s) for 2 hours: the memory follows
     * the loudest over of the last 10 minutes, it does not ratchet down to the loudest ever. At the
     * start of nearly every over the gain is at most one step under where that over fits (a few
     * lie lower: the way back up keeps the overs of the last hold inside the window), few changes,
     * few overs start clipped.
     */
    @Test
    fun varyingStationDoesNotRatchet() {
        for (level in listOf(-33.0, -35.0, -37.0)) {
            val rnd = java.util.Random(level.toLong() * 13)
            val s = quietBand(AutoGain.ANALOG)
            val t0 = s.t
            val o = overs(t0 + 1_000, 6_000, listOf(34_000L), t0 + 7_200_000)
            val lv = o.map { level + 3 * rnd.nextGaussian() }
            s.run(7_200_000) { t, g -> reading(g, -80.0, o.indexOfFirst { t in it }.let { k -> if (k < 0) null else lv[k] }) }
            fun loudest(k: Int) = o.indices.filter { j -> j < k && o[k].first - o[j].last < AutoGain.MEMORY_MS }.maxOfOrNull { lv[it] } ?: -200.0
            val low = o.indices.filter { k -> o[k].first > t0 + AutoGain.MEMORY_MS }.filter { k ->
                val need = fitStep(loudest(k))
                s.trace.first { it.first >= o[k].first }.second < gains[maxOf(0, gains.indexOf(need) - 1)]
            }
            assertTrue("$level dB: overs starting more than a step under where the loudest of the last 10 min fits: $low", low.size <= 3)
            assertTrue("$level dB: changes ${s.changes.filter { it.first > t0 }}", s.changesAfter(t0) <= 2 * 9)
            assertTrue("$level dB: overs starting clipped ${s.clippedStarts(o)}", s.clippedStarts(o) <= 5)
            assertTrue("$level dB: rises ${s.changes}", s.noRiseIntoTraffic(o, maxRises = 2 * 4) { k -> lv[k] > loudest(k) + 2.0 })
        }
    }

    /**
     * Nine transmissions on nine steps, one after another, each stronger than the last, then again
     * every 90 s: more than [AutoGain.MEMORY_SIGNALS]. The weakest is let go, never the strongest,
     * whose next over would start clipped once the gain went back up to the second strongest.
     */
    @Test
    fun moreThanEightTransmissionsKeepTheStrongest() {
        val levels = listOf(-52.4, -50.5, -48.9, -47.5, -46.7, -44.1, -43.1, -40.0, -34.0)
        val s = quietBand(AutoGain.ANALOG)
        val t0 = s.t
        val o = overs(t0 + 1_000, 3_000, listOf(7_000L), t0 + 540_000)
        s.run(540_000) { t, g -> reading(g, -80.0, o.indexOfFirst { t in it }.let { k -> if (k < 0) null else levels[k % levels.size] }) }
        val strongest = o.filterIndexed { k, _ -> k % levels.size == levels.size - 1 }
        assertEquals(fitStep(-34.0), s.ag.memoryTenth)
        assertEquals("overs of the strongest starting clipped after its first", 0, s.clippedStarts(strongest.drop(1)))
    }

    /**
     * The slow "too loud" decision needs two windows in a row. A window that was too loud before a
     * far retune (a new acquisition) is not one of them: an over that fills one window of the new
     * band does not step the gain down.
     */
    @Test
    fun aLoudWindowBeforeARetuneDoesNotCount() {
        val p = AutoGain.ANALOG
        val window = p.settleMs + p.intervalMs + 450
        for (loudBefore in listOf(false, true)) {
            val s = quietBand(p)
            // a transmission 4 dB over the window at this gain, far from clipping
            fun over(g: Int) = reading(g, -80.0, p.highDbfs + 4 - s.gain / 10.0)
            var t0 = s.t
            if (loudBefore) s.run(window) { _, g -> over(g) }
            assertEquals("one loud window alone changes nothing", 0, s.changesAfter(t0))
            s.acquire { _, g -> reading(g, -80.0) }  // the far retune, to an equally quiet band
            t0 = s.t
            s.run(window) { _, g -> over(g) }
            assertEquals("loud before the retune: $loudBefore; changes ${s.changes.filter { it.first > t0 }}", 0, s.changesAfter(t0))
        }
    }

    // --- Fourth review: the way back up stays inside the window; the floor's margin ----------

    /**
     * A station whose overs fill much of the time (10-30 s overs, gaps 10-50 s, -25 and -30 dB),
     * 3 hours: after the first two minutes the gain does not change any more; in particular no rise
     * is taken back by the slow "too loud" decision (the way back up keeps the overs of the hold
     * at the window's upper edge, not at the fit line).
     */
    @Test
    fun longOversDoNotUndoARise() {
        for (level in listOf(-25.0, -30.0)) for (len in listOf(10_000L, 30_000L)) for (gap in listOf(10_000L, 30_000L, 50_000L)) {
            val s = quietBand(AutoGain.ANALOG)
            val t0 = s.t
            val g0 = s.gain
            val o = overs(t0 + 1_000, len, listOf(gap), t0 + 3 * 3_600_000)
            s.run(3 * 3_600_000) { t, g -> reading(g, -80.0, if (on(o, t)) level else null) }
            val what = "station $level dB, overs ${len / 1000} s, gaps ${gap / 1000} s"
            val c = listOf(t0 to g0) + s.changes.filter { it.first > t0 }
            val undone = c.indices.drop(1).filter { k -> c[k].second > c[k - 1].second && !on(o, c[k].first) && c.drop(k + 1).any { it.first - c[k].first < 300_000 && it.second < c[k - 1].second } }
            assertTrue("$what: rises undone ${undone.map { c[it] }}", undone.isEmpty())
            assertTrue("$what: changes after 2 min ${c.filter { it.first > t0 + 120_000 }}", c.none { it.first > t0 + 120_000 })
        }
    }

    /**
     * After a handheld beside the stick (gain at 0 dB) a weak station (-52 dB, 4 s every 20 s)
     * reads about 5 dB over the ADC's floor at that gain. It is a signal, not the floor (the margin
     * is 3 dB): once the handheld is forgotten the gain goes back up only to where its overs stay
     * inside the window (33.8), not to the band's 49.6, where they would clip.
     */
    @Test
    fun aSignalJustOverTheFloorLimitsTheWayUp() {
        val s = quietBand(AutoGain.ANALOG)
        val t0 = s.t
        val handheld = listOf(t0 + 1_000 until t0 + 6_000)
        val o = overs(t0 + 2_000, 4_000, listOf(16_000L), t0 + 600_000)
        s.run(600_000) { t, g -> reading(g, -80.0, if (on(handheld, t)) -10.0 else if (on(o, t)) -52.0 else null) }
        assertEquals("lowest", 0, s.trace.minOf { it.second })
        val r = reading(0, -80.0, -52.0)[1]
        assertTrue("reading at 0 dB $r", r > -55.0 + AutoGain.NEAR_FLOOR_DB)
        val after = s.trace.filter { it.first > handheld[0].last + AutoGain.ANALOG.holdMs + 15_000 }
        // at 0 dB the ADC's floor adds to the station's reading: first a step under its place, then there
        val top = fitStep(-52.0, lineDbfs = AutoGain.ANALOG.highDbfs)
        assertTrue("gains after the handheld ${after.map { it.second }.toSet()}", after.all { it.second in gains[gains.indexOf(top) - 1]..top } && s.gain == top)
        assertEquals("overs starting clipped after the handheld", 0, s.clippedStarts(o.filter { it.first > handheld[0].last }))
    }

    // --- Final check: tables with steps below 0 dB ---------------------------------------------

    /**
     * A band so loud that its own gain is a step below 0 dB: acquired there ([band]), then a strong
     * station for 60 s pushes the gain further down. The station is remembered and forgotten like
     * on any other table: once it is gone the gain goes back to the band's own step (a "not set"
     * that was a negative number made every negative band gain look unset: the memory never expired).
     */
    private fun negativeBand(gains: List<Int>, noise: Double, band: Int, station: Double, under: Int) {
        val s = Sim(AutoGain.ANALOG, gains, gains.last())
        s.acquire { _, g -> reading(g, noise) }
        assertFalse(s.ag.acquiring)
        assertEquals("acquired", band, s.gain)
        assertEquals("the band's own gain", band, s.ag.bandTenth)
        s.run(10_000) { _, g -> reading(g, noise) }
        assertEquals(band, s.gain)
        val t0 = s.t
        s.run(60_000) { _, g -> reading(g, noise, station) }
        assertTrue("down for the station: ${s.gain}", s.gain <= under)
        assertEquals("the band's own gain is kept", band, s.ag.bandTenth)
        val end = s.t
        s.run(2_400_000) { _, g -> reading(g, noise) }
        assertEquals("back at the band's gain after 40 minutes", band, s.gain)
        val back = s.trace.first { it.first > end && it.second == band }.first - end
        assertTrue("back after $back ms", back in AutoGain.MEMORY_MS..AutoGain.MEMORY_MS + 20_000)
        assertEquals("no change in the last half hour", 0, s.changes.count { it.first > end + AutoGain.MEMORY_MS + 30_000 })
        assertTrue(s.changesAfter(t0) <= 6)
    }

    /** FC0013: the band at -5.4 dB, a station that clips there and fits at -9.9 dB (4.5 dB under: kept 10 minutes). */
    @Test
    fun negativeBandGainFc0013() = negativeBand(fc0013, noise = -20.0, band = -54, station = -1.0, under = -99)

    /** FC0012: the band at -4.0 dB, a station that clips there and fits at -9.9 dB (5.9 dB under: kept 10 minutes). */
    @Test
    fun negativeBandGainFc0012() = negativeBand(fc0012, noise = -20.0, band = -40, station = -2.0, under = -99)

    /**
     * E4000: the band at its -1.0 dB step (the lowest), a station that clips even there; then the
     * band turns quiet. Once the station is forgotten the gain rises from the bottom again.
     */
    @Test
    fun negativeBandGainE4000() {
        val s = Sim(AutoGain.ANALOG, e4000Full, 420)
        s.acquire { _, g -> reading(g, -15.5) }
        assertEquals(-10, s.gain)
        assertEquals(-10, s.ag.bandTenth)
        s.run(60_000) { _, g -> reading(g, -15.5, 2.0) }
        assertEquals(-10, s.gain)
        s.run(2_400_000) { _, g -> reading(g, -80.0) }
        assertTrue("quiet band after the station: ${s.gain}", s.gain >= 290)
    }

    // --- What the model left out (#69): the ADC's floor, signals outside the tuner filter ------

    /** The model's floor case: with nothing at the antenna the reading is the ADC's floor at every step, under every profile's window. */
    @Test
    fun aSilentChannelReadsTheAdcFloorAtEveryGain() {
        for (g in gains) assertEquals("at ${g / 10.0} dB", quantFloor, reading(g, -150.0, floorDbfs = quantFloor)[1], 0.01)
        for (f in Function.entries) AutoGain.profileFor(f)?.let { assertTrue("${it.name}: the floor is under the window", quantFloor < it.lowDbfs) }
    }

    /** Standard normal distribution function. */
    private fun phi(x: Double) = if (x >= 0) 1 - erfc(x / sqrt(2.0)) / 2 else erfc(-x / sqrt(2.0)) / 2

    /**
     * The 8-bit floor as the stick makes it, the other model of [quantFloor]: Gaussian I and Q of
     * total power [inDbfs] before the rounding (0 dB = full scale on one axis, as in [reading]),
     * rounded without dither to the 256 codes around 127.5, the ends clipped; the engine's reading
     * of it (power of I and Q, 20 log10(0.5 / 127.5) + 3 dB with nothing at the input) and the share
     * of samples on the two end codes. Input under about the floor's own level vanishes in the two
     * middle codes: the reading does not move, unlike the additive floor of [reading].
     */
    private fun rounded(inDbfs: Double): DoubleArray {
        val sd = sqrt(10.0.pow(inDbfs / 10) / 2) * 127.5  // per axis, in code steps
        var e = 0.0
        var clip = 0.0
        if (sd < 1e-3) e = 0.25 else for (k in -128..127) {
            val lo = if (k == -128) 0.0 else phi(k / sd)
            val hi = if (k == 127) 1.0 else phi((k + 1) / sd)
            e += (hi - lo) * (k + 0.5).pow(2)
            if (k == -128 || k == 127) clip += hi - lo
        }
        return doubleArrayOf(clip, 10 * log10(2 * e / (127.5 * 127.5)), 360_000.0)
    }

    /** [reading]'s band and signal, through [rounded] instead of an added floor; no band noise by default. */
    private fun roundedReading(gainTenth: Int, signalDb: Double? = null, noiseDb: Double = -200.0): DoubleArray {
        val g = gainTenth / 10.0
        var pow = 10.0.pow((noiseDb + g) / 10)
        if (signalDb != null) pow += 10.0.pow((signalDb + g) / 10)
        return rounded(10 * log10(pow))
    }

    /** The floor of [rounded]: both axes on the two middle codes. */
    private val roundedFloor = 10 * log10(2 * 0.25 / (127.5 * 127.5))

    @Test
    fun theRoundedFloorDoesNotMoveUnderItsOwnLevel() {
        for (g in gains) assertEquals(roundedFloor, roundedReading(g)[1], 0.001)
        // input 10 dB under the floor's level reads the floor, at the floor's level it lifts it by
        // about 1 dB, 10 dB over it reads it
        assertEquals(roundedFloor, rounded(roundedFloor - 10)[1], 0.05)
        assertTrue(rounded(roundedFloor)[1] - roundedFloor in 0.5..2.0)
        assertEquals(roundedFloor + 10, rounded(roundedFloor + 10)[1], 0.5)
        // further under every window than the largest step of a tuner table (FC0013's 11.2 dB): a
        // reading at the floor is never taken for a band just under the window (AutoGain.belongs)
        val step = listOf(gains, e4000Full, fc0012, fc0013, hackrf).maxOf { t -> t.sorted().zipWithNext { a, b -> b - a }.max() } / 10.0
        assertEquals(11.2, step, 1e-9)
        for (f in Function.entries) AutoGain.profileFor(f)?.let { assertTrue("${it.name}: the floor is under the window", maxOf(roundedFloor, quantFloor) < it.lowDbfs - step) }
    }

    /** A channel's floor in both models, (gain, signal at the antenna or null) to a reading; nothing else at the antenna, also not at the HackRF's 116 dB. */
    private val floors: List<Pair<String, (Int, Double?) -> DoubleArray>> = listOf(
        "additive" to { g, sig -> reading(g, -200.0, sig, floorDbfs = quantFloor) },
        "rounded" to { g, sig -> roundedReading(g, sig) },
    )

    private val tables = listOf("R820T" to gains, "E4000" to e4000Full, "HackRF" to hackrf)

    /**
     * The tables of these tests are the drivers' (the app takes them from the native code): the
     * arrays of librtlsdr's rtlsdr_get_tuner_gains and the HackRF's loop in hackrf_util.h.
     */
    @Test
    fun theTablesAreTheDrivers() {
        val c = java.io.File("../third_party/rtl-sdr/src/librtlsdr.c").readText()
        fun array(name: String) = Regex("""const int $name\[\] = \{([^}]*)\}""").find(c)!!.groupValues[1].split(",").map { it.trim().toInt() }
        assertEquals(gains, array("r82xx_gains"))
        assertEquals(e4000Full, array("e4k_gains"))
        assertEquals(fc0012, array("fc0012_gains"))
        assertEquals(fc0013, array("fc0013_gains"))
        val h = java.io.File("src/main/cpp/hackrf_util.h").readText()
        val loop = Regex("""for \(int db = (\d+); db <= (\d+); db \+= (\d+)\) r\.push_back\(db \* 10\)""").find(h)!!.groupValues.drop(1).map { it.toInt() }
        assertEquals(hackrf, (loop[0]..loop[1] step loop[2]).map { it * 10 })
    }

    private val allProfiles = listOf(AutoGain.ADSB, AutoGain.DAB, AutoGain.PACKET, AutoGain.DIGITAL, AutoGain.DIGITAL_VOICE, AutoGain.SAT, AutoGain.ANALOG, AutoGain.WFM)

    /**
     * #54 point 1: a channel at the ADC's floor. The reading never rises, so the control climbs to
     * the top step, as it always did, and stays: the right gain for a weak signal under the floor,
     * which only more gain lifts over the ADC's steps. But that gain was never measured (the level
     * never reached the window): nothing is stored, at no time of the hour, so the next start and
     * the other channels under the same key do not begin there. Every profile, the R820T, E4000 and
     * HackRF tables, both floor models.
     */
    @Test
    fun silentChannelClimbsButStoresNothing() {
        for ((tn, table) in tables) for ((fn, level) in floors) for (p in allProfiles) {
            val s = Sim(p, table, AutoGain.nearest(table, p.startTenthDb))
            s.acquire { _, g -> level(g, null) }
            s.run(3_600_000) { _, g -> level(g, null) }
            assertEquals("$tn, $fn, ${p.name}: gain", table.last(), s.gain)
            assertEquals("$tn, $fn, ${p.name}: the band's own gain", table.last(), s.ag.bandTenth)
            assertNull("$tn, $fn, ${p.name}: stored ${s.stored} at ${s.storedAt} ms", s.stored)
        }
    }

    /**
     * The boundary: a signal 1 dB under the floor's level on the top step (the rounded floor hides
     * it there: the reading moves by under 1 dB) is still received on the top step, not stored. One
     * that lifts the reading into the window there is stored, where its level is.
     */
    @Test
    fun signalAtTheFloorIsReceivedOnTheTopStepAndOnlyAMeasuredOneIsStored() {
        val p = AutoGain.DIGITAL_VOICE
        for ((tn, table) in tables) for ((fn, level) in floors) {
            val top = table.last()
            val floor = if (fn == "rounded") roundedFloor else quantFloor
            val under = floor - 1.0 - top / 10.0
            val s = Sim(p, table, AutoGain.nearest(table, p.startTenthDb))
            s.acquire { _, g -> level(g, under) }
            s.run(600_000) { _, g -> level(g, under) }
            assertEquals("$tn, $fn: floor - 1 dB on the top step", top, s.gain)
            assertNull("$tn, $fn: floor - 1 dB: stored ${s.stored}", s.stored)
            // -24 dBFS on the top step, inside the window there
            val inside = -24.0 - top / 10.0
            val t = Sim(p, table, AutoGain.nearest(table, p.startTenthDb))
            t.acquire { _, g -> level(g, inside) }
            t.run(600_000) { _, g -> level(g, inside) }
            val r = level(t.gain, inside)
            assertTrue("$tn, $fn: ${r.toList()} at ${t.gain / 10.0} dB", r[1] in p.lowDbfs - 3..p.highDbfs && r[0] <= p.clipDown)
            assertEquals("$tn, $fn: stored where the signal is", t.gain, t.stored)
        }
    }

    /**
     * A gain measured on a real signal stays stored when the channel goes quiet: the climb to the
     * top step that follows is not measured, so what Radio stores remains the station's gain.
     * When the station returns, it is received inside the window again.
     */
    @Test
    fun storedGainOfARealSignalIsKeptWhenTheChannelGoesQuiet() {
        val p = AutoGain.DIGITAL_VOICE
        for ((tn, table) in tables) for ((fn, level) in floors) {
            val station = -24.0 - 30.0  // -24 dBFS at 30 dB
            var on = true
            val s = Sim(p, table, AutoGain.nearest(table, p.startTenthDb))
            val lvl = { _: Long, g: Int -> level(g, if (on) station else null) }
            s.acquire(level = lvl)
            s.run(120_000, lvl)
            val band = s.stored
            assertTrue("$tn, $fn: stored $band, gain ${s.gain}", band != null && band == s.gain)
            on = false
            s.run(3_600_000, lvl)
            assertEquals("$tn, $fn: climbed on the floor", table.last(), s.gain)
            assertEquals("$tn, $fn: still the station's gain", band, s.stored)
            on = true
            s.run(60_000, lvl)
            val r = level(s.gain, station)
            assertTrue("$tn, $fn: station back: ${r.toList()} at ${s.gain / 10.0} dB", r[1] in p.lowDbfs - 3..p.highDbfs && r[0] <= p.clipDown)
        }
    }

    /**
     * What the top step costs when a strong signal arrives after a quiet hour there, as the stored
     * top step did in #54: a station that clips is under the clipping within 2 s (the prompt step
     * down after 1.5 s of clipping, then where it fits); one that does not clip but lies over the
     * window is at or under the window's top after that, the settle and two slow windows plus 3 s
     * (14 s for digital voice, 21 s for packets); nothing on the way is stored on the top step. A signal that overloads the stick outside what the reading sees
     * (#54 point 2) is not part of this. A station that stays is held under the top step as a
     * transmission, so nothing is stored until the next acquisition measures it.
     */
    @Test
    fun strongSignalAfterAQuietHourOnTheTopStepStepsDown() {
        for ((tn, table) in tables) for ((fn, level) in floors) for (p in listOf(AutoGain.DIGITAL_VOICE, AutoGain.ANALOG, AutoGain.WFM, AutoGain.DAB, AutoGain.PACKET)) for (atTop in listOf(-1.0, -3.0, -6.0, -10.0, -14.0)) {
            val top = table.last()
            var sig: Double? = null
            val lvl = { _: Long, g: Int -> level(g, sig) }
            val s = Sim(p, table, AutoGain.nearest(table, p.startTenthDb))
            s.acquire(level = lvl)
            s.run(3_600_000, lvl)
            assertEquals(top, s.gain)
            sig = atTop - top / 10.0
            val t0 = s.t
            s.run(60_000, lvl)
            val after = s.trace.filter { it.first > t0 }
            val clipsUntil = after.lastOrNull { it.third }?.first?.minus(t0) ?: 0L
            val overUntil = after.lastOrNull { level(it.second, sig)[1] > p.highDbfs }?.first?.minus(t0) ?: 0L
            val name = "$tn, $fn, ${p.name}, $atTop dBFS on the top step"
            assertTrue("$name: clips until $clipsUntil ms", clipsUntil <= 2_000)
            val loud = AutoGain.CLIP_PARTS * AutoGain.CLIP_PART_MS + p.settleMs + AutoGain.LOUD_WINDOWS * p.intervalMs + 3_000
            assertTrue("$name: over the window until $overUntil ms, allowed $loud", overUntil <= loud)
            assertNull("$name: stored ${s.stored} at ${s.storedAt} ms", s.stored)
            // held under the top step as a transmission, the band's own gain stays the unmeasured top
            // step; the next acquisition (a start, a retune) measures the station and stores its gain
            s.acquire(level = lvl)
            s.run(60_000, lvl)
            val r = level(s.gain, sig)
            assertTrue("$name: ${r.toList()} at ${s.gain / 10.0} dB", r[1] in p.lowDbfs - 3..p.highDbfs && r[0] <= p.clipDown)
            assertEquals("$name: stored", s.gain, s.stored)
            assertTrue("$name: stored the top step", s.gain < top)
        }
    }

    /**
     * A level that does not follow the gain on a quiet channel: the DC offset of a zero-IF tuner
     * (the E4000's, about two codes: -36 dBFS) or a spur of the stick itself, -38 to -32 dBFS
     * at every gain. On the top step it is not taken for a band just under the window (at most
     * [AutoGain.TOP_UNDER_DB] under it there): the top step is never stored. Lower in a table with
     * a large step it may be (the E4000's 34 dB, 8 dB under its top), as any band resting there.
     */
    @Test
    fun anOffsetThatDoesNotFollowTheGainNeverStoresTheTopStep() {
        for ((tn, table) in tables) for (p in listOf(AutoGain.DIGITAL_VOICE, AutoGain.PACKET, AutoGain.ANALOG)) for (offset in listOf(-38.0, -36.0, -34.0, -32.0)) {
            val lvl = { _: Long, _: Int -> doubleArrayOf(0.0, offset, 360_000.0) }
            val s = Sim(p, table, AutoGain.nearest(table, p.startTenthDb))
            s.acquire(level = lvl)
            s.run(3_600_000, lvl)
            if (offset < p.lowDbfs - AutoGain.TOP_UNDER_DB) assertTrue("$tn, ${p.name}, $offset dBFS: stored ${s.stored}", s.stored != table.last())
        }
    }

    /**
     * Intermittent overs on a quiet channel, 3 to 9 s every 2 to 5 minutes, loud on the top step
     * (-16 to -11 dBFS: over the window, under the clipping). Too short to step down (that takes two
     * slow windows), so the gain stays on the top step; a window that holds an over's start or end
     * has a median inside the window, but its quietest reading lies on the floor: the top step is
     * never stored. A station that then stays on is stored where it lies in the window once an
     * acquisition (the next start, a retune) measures it.
     */
    @Test
    fun intermittentOversOnAQuietChannelDoNotStoreTheTopStep() {
        val lens = listOf(3_000L, 5_000L, 7_000L, 9_000L, 4_000L)
        val gaps = listOf(120_000L, 180_000L, 240_000L, 300_000L, 150_000L, 270_000L)
        val starts = mutableListOf<LongRange>()
        var t = 30_000L
        var k = 0
        while (t < 3_600_000) { starts += t until t + lens[k % lens.size]; t += gaps[k % gaps.size]; k++ }
        for ((tn, table) in tables) for ((fn, level) in floors) for (p in listOf(AutoGain.DIGITAL_VOICE, AutoGain.PACKET, AutoGain.ANALOG)) for (atTop in listOf(-16.0, -14.0, -11.0)) {
            val station = atTop - table.last() / 10.0
            var always = false
            val lvl = { now: Long, g: Int -> level(g, if (always || starts.any { now in it }) station else null) }
            val s = Sim(p, table, AutoGain.nearest(table, p.startTenthDb))
            s.acquire(level = lvl)
            s.run(3_600_000, lvl)
            val name = "$tn, $fn, ${p.name}, overs at $atTop dBFS on the top step"
            assertNull("$name: stored ${s.stored} at ${s.storedAt} ms", s.stored)
            always = true
            s.run(120_000, lvl)
            assertNull("$name, then on: stored ${s.stored}", s.stored)
            s.acquire(level = lvl)
            s.run(60_000, lvl)
            val r = level(s.gain, station)
            assertTrue("$name, then on: ${r.toList()} at ${s.gain / 10.0} dB", r[1] in p.lowDbfs - 3..p.highDbfs && r[0] <= p.clipDown)
            assertEquals("$name, then on: stored", s.gain, s.stored)
        }
    }

    /** An hour of a quiet band (-80 dB) with a signal [outsideDb] outside the tuner filter (null: none). */
    private fun hourWithOutside(p: AutoGain.Profile, outsideDb: Double?): Sim {
        val s = Sim(p, gains, AutoGain.nearest(gains, p.startTenthDb))
        s.acquire { _, g -> reading(g, -80.0, outsideDb = outsideDb) }
        s.run(3_600_000) { _, g -> reading(g, -80.0, outsideDb = outsideDb) }
        return s
    }

    /** A signal outside the filter whose product stays under the band's noise at every step changes nothing. */
    @Test
    fun weakSignalOutsideTheFilterChangesNothing() {
        assertTrue(product(-70.0, gains.last() / 10.0) < -80.0 + gains.last() / 10.0 - 20)
        for (p in listOf(AutoGain.ANALOG, AutoGain.WFM, AutoGain.DIGITAL_VOICE, AutoGain.PACKET))
            assertEquals(p.name, hourWithOutside(p, null).changes, hourWithOutside(p, -70.0).changes)
    }

    /**
     * A strong one: the control still cannot tell its product from the band. It ends lower than
     * without it, where the product, not the band's noise, fills the reading (here more than 20 dB
     * over the noise). But it ends there settled: the reading does not clip and is not over the
     * window, and that gain is the band's own (what is stored for the next start).
     */
    @Test
    fun strongSignalOutsideTheFilterIsTakenForTheBand() {
        for (p in listOf(AutoGain.ANALOG, AutoGain.DIGITAL_VOICE)) {
            val s = hourWithOutside(p, -35.0)
            assertTrue("${p.name}: ${s.gain} against ${hourWithOutside(p, null).gain} without", s.gain < hourWithOutside(p, null).gain)
            val over = product(-35.0, s.gain / 10.0) - (-80.0 + s.gain / 10.0)
            assertTrue("${p.name}: product $over dB over the noise at ${s.gain / 10.0} dB", over > 20)
            val r = reading(s.gain, -80.0, outsideDb = -35.0)
            assertTrue("${p.name}: ${r.toList()} at ${s.gain / 10.0} dB", r[0] <= p.clipUpMax && r[1] <= p.highDbfs)
            assertEquals("${p.name}: the band's own gain", s.gain, s.ag.bandTenth)
        }
    }

    /**
     * What a control that meets such a product must do: settle. It measures on its own steps how
     * far the reading moves per dB ([AutoGain.slope], 3 dB here) and sizes its jumps by that, and
     * a step up that clips at once is taken back and not taken again for ten minutes. Before, a
     * step computed for 1 dB per dB landed 3 dB per dB away, under the window, and the way back up
     * landed in clipping again: up to 24 changes an hour, with clipped readings each time.
     */
    @Test
    fun strongSignalOutsideTheFilterDoesNotMakeTheGainHunt() {
        for (p in listOf(AutoGain.ANALOG, AutoGain.WFM, AutoGain.DIGITAL_VOICE, AutoGain.PACKET)) for (out in listOf(-45.0, -35.0, -25.0)) {
            val s = hourWithOutside(p, out)
            assertTrue("${p.name}, $out dB: ${s.changesAfter(600_000)} changes after the first ten minutes", s.changesAfter(600_000) <= 2)
            assertEquals("${p.name}, $out dB: clipped readings after the first ten minutes", 0, s.trace.count { it.first > 600_000 && it.third })
        }
    }

    /**
     * The slope behind it: measured on the control's own steps, about 3 dB per dB against such a
     * product, exactly 1 for the band alone (its reading never moves more than the gain).
     */
    @Test
    fun theSlopeIsMeasuredOnTheControlsOwnSteps() {
        for (p in listOf(AutoGain.ANALOG, AutoGain.WFM, AutoGain.DIGITAL_VOICE, AutoGain.PACKET)) {
            assertTrue("${p.name}: ${hourWithOutside(p, -35.0).ag.slope}", hourWithOutside(p, -35.0).ag.slope >= 2.0)
            assertEquals(p.name, 1.0, hourWithOutside(p, null).ag.slope, 0.0)
        }
    }

    /**
     * A restart (a small retune, a change of the tuner filter, a scan hopping across the band)
     * forgets the measured slope: the signal whose product it was measured on may lie elsewhere
     * now. Holding still does not: settled under such a product the control has nothing to
     * measure it on, and a slope gone back to 1 by time made it hunt again (10 changes after the
     * first ten minutes in the cases above, when it fell back after one hold).
     */
    @Test
    fun aRestartForgetsTheSlope() {
        for (p in listOf(AutoGain.ANALOG, AutoGain.DIGITAL_VOICE)) {
            val s = hourWithOutside(p, -35.0)
            assertTrue("${p.name}: ${s.ag.slope} after the hour", s.ag.slope >= 2.0)
            s.ag.restart(s.t)
            assertEquals(p.name, 1.0, s.ag.slope, 0.0)
        }
    }

    /**
     * The signal outside the filter comes up after the band was acquired quiet (the band's own
     * gain near the top): the first step down is blind, the way back up meets the product. Within
     * the first ten minutes the control settles; after that at most one change, nothing clips.
     * Before, up to 22 changes and 65 clipped readings in the 50 minutes after.
     */
    @Test
    fun strongSignalOutsideTheFilterComingUpLaterDoesNotMakeTheGainHunt() {
        for (p in listOf(AutoGain.ANALOG, AutoGain.WFM, AutoGain.DIGITAL_VOICE, AutoGain.DAB)) for (out in listOf(-45.0, -40.0)) {
            val s = Sim(p, gains, AutoGain.nearest(gains, p.startTenthDb))
            s.acquire { _, g -> reading(g, -80.0) }
            s.run(120_000) { _, g -> reading(g, -80.0) }
            val t0 = s.t + 600_000
            s.run(3_600_000) { _, g -> reading(g, -80.0, outsideDb = out) }
            assertTrue("${p.name}, $out dB: ${s.changesAfter(t0)} changes after ten minutes", s.changesAfter(t0) <= 1)
            assertEquals("${p.name}, $out dB: clipped readings after ten minutes", 0, s.trace.count { it.first > t0 && it.third })
        }
    }

    /**
     * Clipping that follows the gain where the slope cannot show it: here the reading moves 1 dB
     * per dB, but from 25.4 dB on it clips (standing in for what overloads the stick without
     * reaching the reading's level). Its step is far under the band's own gain, so the memory of
     * strong signals keeps it only for the hold. The step up that clips at once is the bound: the
     * tries under it halve the distance to the highest step that does not clip, then the clipping
     * step is tried again only once every ten minutes. Before, the gain went back up to the
     * band's gain after every hold: 60 changes and 715 clipped readings in 50 minutes.
     */
    @Test
    fun aStepUpThatClipsAtOnceIsNotTakenAgainForTenMinutes() {
        for (p in listOf(AutoGain.ANALOG, AutoGain.DAB)) {
            val lv = { _: Long, g: Int -> reading(g, -80.0, extraClip = if (g >= 254) 1e-3 else 0.0) }
            val s = Sim(p, gains, AutoGain.nearest(gains, p.startTenthDb))
            s.acquire(level = lv)
            s.run(3_600_000, lv)
            val t0 = 900_000L
            val ups = s.changes.filter { it.first > t0 && it.second >= 254 }
            assertTrue("${p.name}: ${s.changes.filter { it.first > t0 }}", ups.zipWithNext().all { (a, b) -> b.first - a.first >= AutoGain.MEMORY_MS })
            assertTrue("${p.name}: ${s.changesAfter(t0)} changes", s.changesAfter(t0) <= 2 * ups.size)
            assertTrue("${p.name}: clipped readings", s.trace.count { it.first > t0 && it.third } <= 15 * ups.size)
            assertEquals("${p.name}: it settles on the highest step that does not clip", 229, s.gain)
        }
    }

    /**
     * Readings that jitter (the product by up to 9 dB): the slope is then measured seldom or not
     * at all, the bound and the way back from an acquisition's jump that clipped carry it. After
     * the first ten minutes nothing clips. Before, 6 of these 16 runs clipped again and again.
     */
    @Test
    fun jitteringReadingsOfAProductDoNotClipAgain() {
        for (p in listOf(AutoGain.ANALOG, AutoGain.WFM, AutoGain.DIGITAL_VOICE, AutoGain.PACKET)) for (out in listOf(-45.0, -25.0)) for (j in listOf(10, 30)) {
            val rnd = java.util.Random(7)
            val lv = { _: Long, g: Int -> reading(g + rnd.nextInt(2 * j + 1) - j, -80.0, outsideDb = out) }
            val s = Sim(p, gains, AutoGain.nearest(gains, p.startTenthDb))
            s.acquire(level = lv)
            s.run(3_600_000, lv)
            assertEquals("${p.name}, $out dB, ±${j / 10} dB: clipped readings after ten minutes", 0, s.trace.count { it.first > 600_000 && it.third })
        }
    }
}
