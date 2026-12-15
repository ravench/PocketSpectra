// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.i18n.tr
import app.pocketspectra.data.Demod

/**
 * The app's own gain control with "Automatisch", one profile per kind of signal. The tuner's AGC is made
 * for continuous signals: a strong station nearby or the gaps between ADS-B bursts make it pick a
 * gain that buries weak signals. Here the gain is fixed and moved in tuner steps from what the
 * stick delivers (clipped samples, input level), measured before any software processing.
 *
 * Tracking is slow on purpose: it must not follow the envelope of AM or speech, and must not turn
 * the gain up in the pauses of intermittent transmissions (PMR, packets), or the next transmission
 * starts overloaded and the noise pumps. So:
 * - **Acquisition** ([acquire]) only after an event that makes the old gain meaningless (another
 *   function, band, sample rate, stick): a short measurement, then a jump of several steps
 *   computed from the level, repeated until the level is inside the window (at most
 *   [ACQUIRE_ROUNDS] rounds, about one to three seconds). Its result is the band's own gain.
 * - **The memory of strong signals.** Every reading over the window (or clipping) is a sighting of
 *   a strong signal; its level referred to the antenna (reading minus gain) is kept as the highest
 *   step at which it fits under [FIT_DBFS] (the lowest step if it fits nowhere). A clipped reading
 *   only gives a lower bound of the level; sustained clipping adds that it fits at most one step
 *   lower; the bound tightens as the gain comes down. Each transmission (sightings less than
 *   [PRESENT_MS] apart) is kept on its own, at most [MEMORY_MS] after its last sighting: the memory
 *   follows the loudest over of the last 10 minutes, not the loudest ever, so a station whose
 *   overs vary does not ratchet the gain down. Up to [MEMORY_SIGNALS] are kept (a newer one on
 *   the same step replaces an older one; beyond that the weakest goes). While the traffic goes on
 *   (a reading at most [RENEW_DB] weaker than a kept transmission) it is kept the full time; after
 *   the traffic ends for a lifetime that depends on what protecting against it costs against the
 *   band's own gain ([lifetimeMs]): [MEMORY_MS] up to [COST_FULL_TENTH], falling smoothly to the
 *   profile's hold at [COST_HOLD_TENTH] and for a signal that fits on no step. So a one-off burst
 *   that would cost a lot is forgotten after about the hold, and a much weaker station does not
 *   keep it. While a transmission is kept the gain stays at or under its step; when the gain is
 *   above it, the next slow decision takes it there.
 * - **Down, promptly** only on sustained clipping: each of [CLIP_PARTS] consecutive parts of
 *   [CLIP_PART_MS] clips; then straight to the step where the signal fits. A loud syllable or a
 *   single burst lands in one or two parts, not in all.
 * - **Down, slowly** when the level lies above the window in [LOUD_WINDOWS] windows of
 *   [Profile.intervalMs] in a row, or clipping over one exceeds [Profile.clipDown]. The level is
 *   the median of the 150 ms readings: the level between bursts, not raised by them or by AM
 *   peaks; an over that fills one window does not count. Such a step is a transmission's, kept in
 *   the memory like a clipped one (it fits there), and the band's own gain stays: a strong but
 *   clean over does not lower what the weak stations between the overs are received with. Only
 *   when even the quieter readings of a whole hold ([bandLoud]) lie over the window at the band's
 *   own gain is it the band itself (more noise, a continuous station), and its gain comes down.
 * - **Back up to the band's own gain**, in one step, never above a remembered transmission's step,
 *   and only as far as every reading of the last [Profile.holdMs] would stay at or under the
 *   window's upper edge there ([reach]), where the slow decision leaves it, so a rise is never
 *   taken back by the "too loud" rule: no reading of the hold may have clipped, and the traffic
 *   that goes on (also one too weak to count as a sighting at the low gain) is among the readings
 *   checked.
 * - **Beyond the band's own gain, slowly and held**: one step per [Profile.settleMs] +
 *   [Profile.intervalMs], only when the hold is over for it and the band itself is quiet: no
 *   reading of the last [Profile.holdMs] clipped or would lie over the window one step up, and the
 *   band's own level, the quieter readings of the hold ([quietDbfs]), would stay under the
 *   window's lower edge there. Traffic inside the window does not count against it: a weak
 *   repeater every half minute does not hold the gain down for good. The lower edge for the band
 *   is the hysteresis: a step up never lands where the window takes it back. After each
 *   acquisition, if the band turns out quieter than it was measured (an over during the
 *   measurement), one jump up by measurement instead of single steps, under the same conditions
 *   and only as far as [reach]; if the traffic of the hold kept it under what it measured, once
 *   more a hold later ([CORRECTION_TRIES]).
 *
 * Every path that raises the gain waits for the hold (without a clipped reading on the way back,
 * without a reading that would leave the window); none takes the gain where a reading of the hold
 * would lie over the window, so none can pump at the rate of traffic. The exceptions are
 * acquisition (on events) and the one correction of a blind 20 dB step down made where clipping
 * compressed the level: the first clean reading of the same transmission measures the signal,
 * and the gain goes to where it fits if that is higher. A blind step happens only when an over
 * clips near full scale, which the memory prevents for every later over of the same station.
 *
 * What is stored for the next start is the band's own gain ([bandTenth]): acquisition and the way
 * up move it, transmissions do not, so a session with strong traffic does not hand a low gain to
 * the next one.
 *
 * **Real gain per step.** Every rule that reasons in dB (the jumps of acquisition, "to the
 * window's middle", where a strong signal fits, the hold's levels referred to the antenna, the
 * cost of a remembered signal, the overload check) uses what the steps really give ([scale],
 * measured for the R820T), and the control moves only on steps that add gain ([GainScale.ladder]).
 *
 * **The ADC's floor.** The engine reads each sample as (v - 127.5) / 127.5, so its level cannot go
 * under [ADC_FLOOR_DBFS]; a reading within [FLOOR_EXCESS_DB] of it says nothing about the antenna
 * (on a quiet channel at 240 kS/s the level sits there up to 25-36 dB on a stick). From it the
 * gain climbs by the level only as far as a signal of the hold that was measured allows ([reach]);
 * beyond that **one probe to the top step** per acquisition, once the hold allows the top: if the
 * level stays at the floor even there, the gain does not matter and it goes back where it started
 * (at most the profile's start); if it lifts, the top is checked for overload as below and the
 * gain settles from the top's reading. No blind single steps up from the floor.
 *
 * **Overload is judged by one step down.** At the step under test, then one step at least
 * [CHECK_DROP_TENTH] (real) lower, both measured after the settle time and only from steady
 * readings ([overloadAnswer]). An overloaded front end answers by more than the step: third-order
 * products fall 3 dB per dB, so the level falls by more than the step plus [OVER_EXCESS_DB], or
 * clipping goes away. A clean signal falls by the step, noise on a quiet channel by less (part of
 * it arises behind the gain; measured 0.6-0.8 dB per nominal dB), which is why "falls by less than
 * the step" is not taken as compression. A check runs after the probe and after a rise whose level
 * answered with more than the step plus [OVER_EXCESS_DB] (a rise from the floor cannot be judged;
 * the probe covers it); after a check that locked nothing, the next waits a hold.
 *
 * **A confirmed overload locks the gain** at the lower step ([lockTenth]), and the check goes on one
 * step further down while the answer stays overloaded (at most [CHECK_RUN] steps). The lock
 * expires after [LOCK_MS]: then the step that overloaded is checked once more; overloaded again,
 * it is locked twice as long (up to [LOCK_MAX_MS]); clean, the gain stays there and the lock time
 * starts again at [LOCK_MS]. A new acquisition forgets the lock (another band).
 *
 * A pure state machine: one [step] per reading, no clock and no engine; the caller sets the gain.
 * [adcFloorDbfs]: the lowest level the source can read (the engine's [ADC_FLOOR_DBFS]; a test
 * whose model has another floor passes it).
 */
class AutoGain(val profile: Profile, val scale: GainScale = GainScale.NOMINAL, private val adcFloorDbfs: Double = ADC_FLOOR_DBFS) {
    /**
     * [startTenthDb]: first gain without a stored value. The input level is kept between
     * [lowDbfs] and [highDbfs] (RMS of the samples, full scale = 0 dBFS); [clipDown] is the share
     * of samples at the ADC's ends above which the gain goes down regardless of the level.
     * A step up is taken only if clipping stays under [clipUpMax]. One slow decision per
     * [intervalMs] after [settleMs]; no step up for [holdMs] after the last strong reading;
     * [acquireMs]: length of one acquisition measurement.
     */
    data class Profile(
        val name: String,
        val startTenthDb: Int,
        val lowDbfs: Double,
        val highDbfs: Double,
        val clipDown: Double,
        val clipUpMax: Double,
        val intervalMs: Long,
        val settleMs: Long,
        val holdMs: Long = 60_000,
        val acquireMs: Long = 600,
    )

    companion object {
        /**
         * ADS-B: what the stick delivers is mostly noise with short bursts. As in dump1090-fa's
         * adaptive gain the noise floor is raised to about 30 dB below full scale (its default
         * dynamic range target for RTL-SDR): the stick's own noise then dominates and weak
         * aircraft are not lost behind the ADC, while near ones still have room. Loud bursts that
         * clip push it down.
         */
        val ADSB = Profile("ADS-B", startTenthDb = 400, lowDbfs = -31.0, highDbfs = -26.0, clipDown = 5e-4, clipUpMax = 5e-5, intervalMs = 10_000, settleMs = 2_000)

        /**
         * DAB+: a continuous OFDM block whose peaks lie about 10 dB over its mean. The mean is kept
         * near -20 dBFS: peaks stay under full scale, the signal stays well above the ADC's noise.
         * The block is steady, so 300 ms measure it during acquisition (the channel scan acquires
         * on every channel). A shorter hold: there are no pauses to wait for, only fading.
         */
        val DAB = Profile("DAB+", startTenthDb = 300, lowDbfs = -23.0, highDbfs = -16.0, clipDown = 2e-4, clipUpMax = 2e-5, intervalMs = 4_000, settleMs = 1_500, holdMs = 30_000, acquireMs = 300)

        /**
         * Short packets between silence (433 MHz, AIS, ACARS, APRS, VDL2, pager, sondes): the same
         * problem as ADS-B, the tuner's AGC follows the gaps. The noise floor is held a little
         * lower than for ADS-B, VHF/UHF bands often carry strong broadcast nearby.
         */
        val PACKET = Profile("Pakete", startTenthDb = 330, lowDbfs = -32.0, highDbfs = -25.0, clipDown = 5e-4, clipUpMax = 5e-5, intervalMs = 8_000, settleMs = 1_500)

        /** Continuous digital channels (TETRA, TETRAPOL, P25, an MPT1327 control channel): like DAB+, a little more headroom. */
        val DIGITAL = Profile("Digital", startTenthDb = 330, lowDbfs = -26.0, highDbfs = -18.0, clipDown = 2e-4, clipUpMax = 2e-5, intervalMs = 4_000, settleMs = 1_500)

        /**
         * Digital voice (DMR, dPMR, NXDN, D-Star, YSF, M17): mostly simplex or repeater overs with
         * silence between them, like analog voice. The noise of a silent channel is held as low as
         * there ([ANALOG]'s lower edge), the overs keep DIGITAL's headroom.
         */
        val DIGITAL_VOICE = DIGITAL.copy(lowDbfs = -30.0)

        /**
         * Weather satellites: mostly noise until the pass, then a signal that rises and falls within
         * minutes. Held at the noise floor like ADS-B, with quick steps so a high pass does not clip,
         * and a shorter hold so the gain follows the falling signal at the end of the pass.
         */
        val SAT = Profile("Satellit", startTenthDb = 400, lowDbfs = -31.0, highDbfs = -22.0, clipDown = 2e-4, clipUpMax = 2e-5, intervalMs = 2_500, settleMs = 1_000, holdMs = 20_000)

        /**
         * Analog listening and the audio decoders (SSTV, fax, RTTY, FT8, DCF77): a band full of
         * stations of every strength, where the tuner's AGC turns down for the loudest one. Kept in
         * a wide window so a single strong station does not make the gain jump.
         */
        val ANALOG = Profile("Analog", startTenthDb = 300, lowDbfs = -30.0, highDbfs = -17.0, clipDown = 3e-4, clipUpMax = 3e-5, intervalMs = 5_000, settleMs = 1_500)

        /**
         * FM broadcast (WFM): a band of strong stations next to each other. Measured on the stick
         * (#76): RDS decodes best with the level well under [ANALOG]'s window, at -32 to -28 dBFS
         * (about 76 % good blocks against 70 % at -21 dBFS, where the tuner's AGC sat); more gain
         * only adds the neighbours' intermodulation. Starts lower and keeps the level there.
         */
        val WFM = ANALOG.copy(name = "UKW", startTenthDb = 229, lowDbfs = -34.0, highDbfs = -25.0)

        /** Prompt step down: so many consecutive parts of [CLIP_PART_MS] must each clip more than [Profile.clipDown]. */
        const val CLIP_PARTS = 3
        const val CLIP_PART_MS = 500L

        /**
         * A strong signal "fits" while its 150 ms reading stays under this: for noise-like signals
         * (OFDM, many stations, FM with noise) the share of clipped samples is then under 1e-5, 2 dB
         * away from where clipping starts to count (about -8 dBFS).
         */
        const val FIT_DBFS = -10.0

        /** A strong signal that costs little to protect against is kept this long after it was last seen: longer than the pauses of PMR, air band or a sensor. */
        const val MEMORY_MS = 600_000L

        /** Up to this cost (gain under the band's own, 0.1 dB) a signal is kept for [MEMORY_MS]. */
        const val COST_FULL_TENTH = 200

        /** From this cost on (and for a signal that fits on no step) only for the profile's hold. */
        const val COST_HOLD_TENTH = 400

        /** A reading at most this much weaker than a kept transmission renews it: the overs of a station vary by several dB. */
        const val RENEW_DB = 15.0

        /** A reading at most this much over the quietest one since acquisition is the floor (band noise or the ADC's own), not a signal. */
        const val NEAR_FLOOR_DB = 3.0

        /** The band's own level is taken from the quietest quarter of the hold's readings: traffic on up to three quarters of it does not raise it. */
        const val QUIET_SHARE = 0.25

        /** Transmissions kept at most (the strongest stay). */
        const val MEMORY_SIGNALS = 8

        /** A clipping level at or over this is compressed by the ADC: it says little about the true level. */
        const val COMPRESSED_DBFS = -3.0

        /** Corrections after an acquisition at most: one, and one more if traffic of the hold held the first under what it measured. */
        const val CORRECTION_TRIES = 2

        /** The upward correction after an acquisition: rounds at most. */
        const val CORRECTION_ROUNDS = 2

        /** A strong signal is "there" until this long after its last loud reading: one transmission. */
        const val PRESENT_MS = 1_000L

        /** The slow "too loud" decision needs this many windows in a row over the window (13-24 s). */
        const val LOUD_WINDOWS = 2

        /** Acquisition rounds at most (measure, jump); then tracking takes over from wherever it is. */
        const val ACQUIRE_ROUNDS = 4

        /** Acquisition on heavy clipping, where the compressed level says little: so much lower, then measure again. */
        const val ACQUIRE_CLIP_DROP_TENTH = 200

        /** Acquisition from below puts the level this far above [Profile.lowDbfs], where the slow control would leave it too. */
        const val ACQUIRE_ABOVE_LOW_DB = 1.0

        /**
         * The lowest level the engine can read (-45.12 dBFS): it takes each sample as
         * (v - 127.5) / 127.5 (engine.cpp), so I and Q are at least half a step from zero.
         */
        val ADC_FLOOR_DBFS = 10 * kotlin.math.log10(2 * (0.5 / 127.5) * (0.5 / 127.5))

        /** A reading less than this over [ADC_FLOOR_DBFS] is the floor: it says nothing about the antenna. */
        const val FLOOR_EXCESS_DB = 3.0

        /** A reading at least this over [ADC_FLOOR_DBFS] is measured well enough to judge its answer to a step (the floor taken out costs 1.3 dB there). */
        const val JUDGE_EXCESS_DB = 6.0

        /** Overload: the level answers a step by more than the step plus this (absolute, not a ratio: real steps are 1-4 dB). */
        const val OVER_EXCESS_DB = 3.0

        /** The overload check steps down at least this far (real gain, 0.1 dB): a clean answer is 3 dB, third-order products 9 dB. */
        const val CHECK_DROP_TENTH = 30

        /** One measurement of the overload check, after the profile's settle time. */
        const val CHECK_MS = 1_500L

        /** Readings whose middle half spreads by more than this are not steady: a transmission started or ended, nothing is judged. */
        const val STEADY_DB = 2.0

        /** Steps the check goes down in a row while each answers overloaded. */
        const val CHECK_RUN = 3

        /** A confirmed overload holds the gain this long, then the step that overloaded is checked again. */
        const val LOCK_MS = 600_000L

        /** Overloaded again at each check: the lock doubles up to this. */
        const val LOCK_MAX_MS = 3_600_000L

        /** [levelDbfs] without the ADC's floor [floorDbfs] (powers subtracted); far under the floor for a reading at it. */
        fun antennaDbfs(levelDbfs: Double, floorDbfs: Double = ADC_FLOOR_DBFS): Double {
            val floor = Math.pow(10.0, floorDbfs / 10)
            val p = Math.pow(10.0, levelDbfs / 10) - floor
            return if (p <= floor * 1e-3) floorDbfs - 30 else 10 * kotlin.math.log10(p)
        }

        /**
         * The answer of the level to one step down by [stepDb] (real gain), from [upperDbfs] /
         * [upperClip] at the step under test to [lowerDbfs] / [lowerClip] one step lower: true if
         * the front end is overloaded there (clipping went away, or the level fell by more than the
         * step plus [OVER_EXCESS_DB]: products), false if it answered like a clean signal or noise,
         * null if it cannot tell (the upper level at the floor, or it clips at both steps: the
         * clipping rules take care of that).
         */
        fun overloadAnswer(p: Profile, upperDbfs: Double, upperClip: Double, lowerDbfs: Double, lowerClip: Double, stepDb: Double, floorDbfs: Double = ADC_FLOOR_DBFS): Boolean? {
            if (upperClip > p.clipDown && lowerClip <= p.clipUpMax) return true
            if (upperClip > p.clipDown || upperDbfs < floorDbfs + JUDGE_EXCESS_DB) return null
            return antennaDbfs(upperDbfs, floorDbfs) - antennaDbfs(lowerDbfs, floorDbfs) > stepDb + OVER_EXCESS_DB
        }

        /** [Profile.name] for the screen. */
        fun label(name: String): String = when (name) {
            "Pakete" -> tr("Pakete")
            "Digital" -> tr("Digital")
            "Satellit" -> tr("Satellit")
            "Analog" -> tr("Analog")
            "UKW" -> tr("UKW")
            else -> name
        }

        /** Profile of [f] (the radio by its demodulator [demod]), null where nothing is received. */
        fun profileFor(f: Function, demod: Demod? = null): Profile? = when (f) {
            Function.RADIO -> if (demod == Demod.WFM) WFM else ANALOG
            Function.IDLE -> null
            Function.ADSB -> ADSB
            Function.DAB -> DAB
            Function.ISM, Function.AIS, Function.ACARS, Function.APRS, Function.VDL2, Function.PAGER, Function.SONDE -> PACKET
            Function.TETRA, Function.TETRAPOL, Function.P25, Function.MPT1327 -> DIGITAL
            Function.DIGIVOICE -> DIGITAL_VOICE
            Function.WXSAT, Function.LRPT -> SAT
            Function.SSTV, Function.FAX, Function.RTTY, Function.FT8, Function.DCF77 -> ANALOG
        }

        /** The tuner step nearest to [tenthDb]. */
        fun nearest(gains: List<Int>, tenthDb: Int): Int = gains.minByOrNull { kotlin.math.abs(it - tenthDb) } ?: tenthDb

        /** The highest step at or below [tenthDb], the lowest step if there is none. */
        private fun floorStep(sorted: List<Int>, tenthDb: Int): Int = sorted.lastOrNull { it <= tenthDb } ?: sorted.first()

        /** The next step under [step], the lowest step if there is none. */
        private fun below(sorted: List<Int>, step: Int): Int = sorted.lastOrNull { it < step } ?: sorted.first()

        /** The next step over [step], null if there is none. */
        private fun above(sorted: List<Int>, step: Int): Int? = sorted.firstOrNull { it > step }

        /**
         * One slow decision from a window: down on clipping (one step, two on heavy clipping) or a
         * level over the window (to the window's middle, at least one step), down to [limit] (where the remembered strong signal fits) when above it.
         * Up only when nothing clips. Back to the band's own gain [band] in one step, but not above
         * [reach] (where every reading of the hold stays inside the window); beyond it one step and only when
         * [quiet] (no strong reading during the hold); never above [limit]. dB by the real gain of [scale], on its steps.
         */
        fun decide(p: Profile, clip: Double, levelDbfs: Double, gains: List<Int>, current: Int, quiet: Boolean, limit: Int = Int.MAX_VALUE, band: Int = current, reach: Int = if (quiet) Int.MAX_VALUE else current, scale: GainScale = GainScale.NOMINAL): Int {
            if (gains.isEmpty()) return current
            val sorted = scale.ladder(gains)
            val down = below(sorted, current)
            return when {
                clip > p.clipDown * 10 -> minOf(below(sorted, down), floorStep(sorted, limit))
                clip > p.clipDown -> minOf(down, floorStep(sorted, limit))
                // a level over the window long enough to count is measured well: to the middle
                levelDbfs > p.highDbfs -> minOf(down, scale.atOrBelow(sorted, scale.real(current) + Math.round(((p.lowDbfs + p.highDbfs) / 2 - levelDbfs) * 10).toInt()), floorStep(sorted, limit))
                current > limit -> floorStep(sorted, limit)
                clip > p.clipUpMax -> current
                current < minOf(band, limit) -> maxOf(current, floorStep(sorted, minOf(band, limit, reach)))
                !quiet -> current
                else -> above(sorted, current)?.takeIf { it <= limit } ?: current
            }
        }

        /**
         * One acquisition decision: the gain that puts the level into the window in one jump.
         * Heavy clipping: [ACQUIRE_CLIP_DROP_TENTH] lower (the level is compressed and says
         * little). Light clipping or too loud: to the window's middle, on clipping at least two
         * steps. Too quiet: up to [ACQUIRE_ABOVE_LOW_DB] over the lower edge, but the loudest
         * reading ([peakDbfs]) must stay under the upper edge. Never above the step that does it.
         * dB by the real gain of [scale], on its steps.
         */
        fun acquireStep(p: Profile, clip: Double, levelDbfs: Double, peakDbfs: Double, gains: List<Int>, current: Int, scale: GainScale = GainScale.NOMINAL): Int {
            if (gains.isEmpty()) return current
            val sorted = scale.ladder(gains)
            val mid = (p.lowDbfs + p.highDbfs) / 2
            fun by(db: Double) = scale.atOrBelow(sorted, scale.real(current) + Math.round(db * 10).toInt())
            return when {
                clip > p.clipDown * 10 -> by(-ACQUIRE_CLIP_DROP_TENTH / 10.0)
                clip > p.clipDown -> minOf(by(mid - levelDbfs), below(sorted, below(sorted, current)))
                levelDbfs > p.highDbfs -> by(mid - levelDbfs)
                levelDbfs < p.lowDbfs && clip <= p.clipUpMax -> {
                    val up = minOf(p.lowDbfs + ACQUIRE_ABOVE_LOW_DB - levelDbfs, p.highDbfs - peakDbfs)
                    if (up > 0) maxOf(current, by(up)) else current
                }
                else -> current
            }
        }
    }

    /** True while the gain for a new situation is being found (quickly); false while tracking (slowly). */
    var acquiring = true
        private set
    private var round = 0
    private var rounds = ACQUIRE_ROUNDS
    private var downOnly = false  // a re-check after a wider front end: may only go down
    private var judge = true      // probe and overload check allowed for this acquisition (not in the DAB+ search)

    private var since = 0L           // last event or gain change
    private var measuring = false    // a reading with samples has come since then (it was dropped)
    private var firstAt = 0L         // its time: the windows start there
    private var clipSum = 0.0        // slow window (acquisition: its measurement)
    private var samples = 0.0
    private val levels = ArrayList<Double>()  // RMS of each reading in the window
    private var peak = -200.0        // loudest reading of the window
    private var partStart = 0L       // prompt step down: the running part and the last finished ones
    private var partClip = 0.0
    private var partPow = 0.0
    private var partN = 0.0
    private val parts = ArrayDeque<DoubleArray>()  // per part: clipped share, mean power
    private var loudWindows = 0      // slow windows in a row whose level lay over the window

    /**
     * The band's own gain: what acquisition found, moved by steps the band itself asked for (not by
     * strong signals); null until the first reading after an acquisition. Not a sign test: E4000,
     * FC0012 and FC0013 have real steps below 0 dB.
     */
    var bandTenth: Int? = null
        private set

    /** A remembered transmission: the highest real gain (0.1 dB, a step's) at which it fits, and when it was last seen. */
    private class Signal(var fitTenth: Int, var seen: Long, var renewed: Long)
    private val memory = ArrayList<Signal>()

    /** A reading of the last [Profile.holdMs]: when, at which real gain, its RMS, whether it clipped. */
    private class Reading(val t: Long, val gain: Int, val rms: Double, val clipped: Boolean)
    private val recent = ArrayDeque<Reading>()
    private var heldFrom = 0L         // readings are kept since then (the last acquisition)
    private var floorDbfs = 0.0       // the quietest reading since acquisition

    /** The strongest remembered signal's fit (real gain, 0.1 dB), none = [Int.MAX_VALUE]. */
    val memoryTenth: Int get() = memory.minOfOrNull { it.fitTenth } ?: Int.MAX_VALUE
    private var lastLoud = Long.MIN_VALUE / 2
    private var correctionDue = false  // the one upward correction after an acquisition
    private var correctionAt = 0L      // not before then
    private var corrections = 0        // corrections since the acquisition
    private var upOnly = false         // that correction runs: a short acquisition that may only go up
    private var upTo = Int.MAX_VALUE   // ... and not above this real gain (where every reading of the hold stays in the window)
    private var overshootCheck = false // a blind 20 dB step down: the first clean reading of the same transmission may correct it

    /** The probe and the overload check: what is being measured now. */
    private enum class Check { NONE, PROBE, ABOVE, BELOW }
    private var check = Check.NONE
    private var probed = false         // the one probe of this acquisition is done or running
    private var probeFrom = 0          // where the probe started
    private var checkProbe = false     // the running check follows the probe: a clean answer settles the gain from the top's reading
    private var checkUpper = 0         // the step under test and its reading
    private var checkUpperDbfs = 0.0
    private var checkUpperClip = 0.0
    private var checkUpperPeak = -200.0
    private var checkLower = 0         // one step down
    private var checkRun = 0           // checks in a row that found an overload
    private var aboveTries = 0         // unsteady measurements at the step under test (lock expired)
    private var rechecking = false     // the check after a lock expired
    private var nextCheckAt = 0L       // a check that locked nothing: the next not before then
    private var pendingReturn: Int? = null  // a check broken off by a change of the front end: back there
    private var pendingDown = false    // ... only downwards (the probe's way back)
    private var riseFrom = NO_RISE     // the last rise, its step and level (NaN: not judged), for its answer
    private var riseFromDbfs = Double.NaN

    /** The gain may not go over this while a confirmed overload is locked ([Int.MAX_VALUE]: no lock). */
    var lockTenth = Int.MAX_VALUE
        private set
    private var lockedFrom = 0         // the step that overloaded
    private var lockUntil = 0L
    private var lockMs = LOCK_MS

    /** Why the last change of [step] was made, for the log (null: an ordinary decision). */
    var note: String? = null
        private set

    private fun real(step: Int) = scale.real(step)

    /**
     * The old gain says nothing about what comes now (another function, band, sample rate, stick,
     * a channel of the DAB+ scan): find the gain anew, quickly, in at most [maxRounds] rounds.
     * Forgets the strong signal's memory and a lock: they belonged to the old situation. [judge]
     * false (the DAB+ search): no probe and no overload check, the decoder must not see the gain
     * move while it looks for an ensemble.
     */
    fun acquire(now: Long, maxRounds: Int = ACQUIRE_ROUNDS, judge: Boolean = true) {
        acquiring = true
        downOnly = false
        upOnly = false
        upTo = Int.MAX_VALUE
        correctionDue = false
        correctionAt = 0L
        corrections = 0
        overshootCheck = false
        round = 0
        rounds = maxRounds
        bandTenth = null
        this.judge = judge
        check = Check.NONE
        probed = false
        checkProbe = false
        checkRun = 0
        rechecking = false
        nextCheckAt = 0L
        pendingReturn = null
        pendingDown = false
        riseFrom = NO_RISE
        lockTenth = Int.MAX_VALUE
        lockMs = LOCK_MS
        forget(now)
        restart(now)
    }

    /**
     * The receiver's front end changed (e.g. the tuner's filter width). Narrower: the level can only
     * fall, the measurement starts again. [widened]: the level may rise, one quick measurement
     * that may only step down. The memory, the band's own gain and a lock are kept; a check that
     * runs is broken off (its two readings would not compare), the gain goes back to the step
     * under test (the probe: where it started).
     */
    fun frontEndChanged(now: Long, widened: Boolean) {
        // back up to the step under test only where the level cannot have risen; the probe always back down
        pendingReturn = when (check) {
            Check.BELOW -> if (widened) null else checkUpper
            Check.PROBE -> probeFrom.also { probed = false; pendingDown = true }
            else -> null
        }
        check = Check.NONE
        rechecking = false
        checkProbe = false
        riseFrom = NO_RISE
        if (widened && !acquiring) {
            acquiring = true
            downOnly = true
            round = 0
            rounds = 1
        }
        restart(now)
    }

    /** Measures anew in the same situation (a small retune, a gain change): the windows start again. */
    fun restart(now: Long) {
        since = now
        measuring = false
        clipSum = 0.0; samples = 0.0; peak = -200.0
        levels.clear()
        partClip = 0.0; partPow = 0.0; partN = 0.0
        parts.clear()
    }

    private fun forget(now: Long) {
        memory.clear()
        recent.clear()
        heldFrom = now
        floorDbfs = 0.0
        lastLoud = Long.MIN_VALUE / 2
    }

    /**
     * How far the gain may go back up towards the band's own gain: the highest real gain at which
     * every reading of the last hold would stay at or under the window's upper edge
     * [Profile.highDbfs] (its level referred to the antenna, reading minus real gain), where the
     * slow decision leaves it: a rise never lands where the "too loud" rule takes it back.
     * [Int.MIN_VALUE] if a reading of the hold clipped (its level is unknown). Readings within
     * [NEAR_FLOOR_DB] of the quietest one since acquisition are the floor (at a low gain the ADC's
     * own), which says nothing about the antenna.
     */
    private fun reach(): Int {
        if (recent.any { it.clipped }) return Int.MIN_VALUE
        val quiet = floorDbfs + NEAR_FLOOR_DB
        return recent.filter { it.rms > quiet }.maxOfOrNull { it.rms - it.gain / 10.0 }
            ?.let { Math.floor((profile.highDbfs - it) * 10).toInt() } ?: Int.MAX_VALUE
    }

    /** A real gain bound (0.1 dB) as the highest step under it; [Int.MIN_VALUE] and [Int.MAX_VALUE] stay. */
    private fun stepUnder(sorted: List<Int>, realTenth: Int): Int =
        if (realTenth == Int.MIN_VALUE || realTenth == Int.MAX_VALUE) realTenth else scale.atOrBelow(sorted, realTenth)

    /**
     * The band's own level at [gainTenth] (dBFS): the readings of the hold referred to the antenna,
     * the quietest [QUIET_SHARE] of them, so traffic that fills less than the rest of the hold
     * does not raise it. Null without readings.
     */
    private fun quietDbfs(gainTenth: Int): Double? {
        if (recent.isEmpty()) return null
        val v = recent.map { it.rms - it.gain / 10.0 }.sorted()
        return v[((v.size - 1) * QUIET_SHARE).toInt()] + real(gainTenth) / 10.0
    }

    /**
     * The band itself is too loud at its own gain [band]: the hold is full (a whole one since the
     * acquisition) and even its quieter readings ([quietDbfs]) lie over the window there, so it is
     * not a transmission with pauses but the band (more noise, a continuous station). Readings at
     * the floor (at a low gain the ADC's own) say nothing about the antenna.
     */
    private fun bandLoud(now: Long, band: Int): Boolean {
        if (now - heldFrom < profile.holdMs || recent.isEmpty()) return false
        val v = recent.sortedBy { it.rms - it.gain / 10.0 }[((recent.size - 1) * QUIET_SHARE).toInt()]
        if (v.rms <= floorDbfs + NEAR_FLOOR_DB) return false
        return v.rms - v.gain / 10.0 + real(band) / 10.0 > profile.highDbfs
    }

    /**
     * How long a signal that fits at [fitTenth] (real gain) is kept after its last sighting:
     * [MEMORY_MS] while protecting against it costs at most [COST_FULL_TENTH] under the band's own
     * gain, then falling smoothly (geometrically) to the profile's hold at [COST_HOLD_TENTH]; the
     * hold for a signal that fits on no step. Never shorter than the hold.
     */
    fun lifetimeMs(fitTenth: Int, sorted: List<Int>): Long {
        val hold = profile.holdMs
        if (fitTenth < real(sorted.first())) return hold
        val cost = real(bandTenth ?: return MEMORY_MS) - real(scale.atOrBelow(sorted, fitTenth))
        if (cost <= COST_FULL_TENTH) return MEMORY_MS
        if (cost >= COST_HOLD_TENTH) return hold
        val x = (cost - COST_FULL_TENTH).toDouble() / (COST_HOLD_TENTH - COST_FULL_TENTH)
        return maxOf(hold, (MEMORY_MS * Math.pow(hold.toDouble() / MEMORY_MS, x)).toLong())
    }

    /** The step the remembered signals and a lock limit the gain to (the lowest step for a signal that fits nowhere), [Int.MAX_VALUE] if none. */
    private fun limit(sorted: List<Int>): Int = minOf(memoryTenth.let { if (it == Int.MAX_VALUE) it else scale.atOrBelow(sorted, it) }, lockTenth)

    /** A strong signal seen at [current]: remember where it fits. */
    private fun sight(clip: Double, rms: Double, current: Int, sorted: List<Int>, now: Long) {
        val clipped = clip > profile.clipDown
        if (!clipped && rms <= profile.highDbfs) return
        lastLoud = now
        remember(real(current) + Math.round((FIT_DBFS - rms) * 10).toInt(), now, sorted)
    }

    /**
     * A strong signal fits at most at the real gain [fitTenth] (seen at [now]), kept as the real
     * gain of the step at or under it. Within one transmission (one seen less than [PRESENT_MS]
     * ago) it is that transmission, its estimate refined (a clipped reading's bound tightens as the
     * gain comes down); else a new one. Each transmission keeps its own fit: a later, weaker over
     * does not inherit an earlier extreme.
     */
    private fun remember(fitTenth: Int, now: Long, sorted: List<Int>) {
        val fit = if (fitTenth < real(sorted.first())) fitTenth else real(scale.atOrBelow(sorted, fitTenth))
        val same = memory.filter { now - it.seen < PRESENT_MS }.maxByOrNull { it.seen }
        if (same != null) {
            same.fitTenth = minOf(same.fitTenth, fit)
            same.seen = now
        } else {
            memory += Signal(fit, now, now)
        }
        // a newer transmission on the same step makes an older one redundant
        memory.removeAll(memory.filter { r -> memory.any { q -> q.fitTenth == r.fitTenth && q.seen > r.seen } })
        if (memory.size > MEMORY_SIGNALS) memory.remove(memory.maxBy { it.fitTenth })
    }

    /** The level is at the ADC's floor: nothing to measure the antenna by. */
    private fun atFloor(levelDbfs: Double, clip: Double) = levelDbfs < adcFloorDbfs + FLOOR_EXCESS_DB && clip <= profile.clipUpMax

    /** The level lies far enough over the ADC's floor to judge its answer to a step. */
    private fun measurable(levelDbfs: Double) = levelDbfs >= adcFloorDbfs + JUDGE_EXCESS_DB

    /** The readings of the window are steady: their middle half within [STEADY_DB] (all of them with fewer than four). */
    private fun steady(): Boolean {
        if (levels.size < 2) return false
        val v = levels.sorted()
        val spread = if (v.size < 4) v.last() - v.first() else v[(v.size * 3) / 4] - v[v.size / 4]
        return spread <= STEADY_DB
    }

    /** Notes a rise from [from] whose level was [levelDbfs] (judged only from a steady, measurable, unclipped window). */
    private fun noteRise(from: Int, levelDbfs: Double, clip: Double) {
        riseFrom = from
        riseFromDbfs = if (steady() && measurable(levelDbfs) && clip <= profile.clipUpMax) levelDbfs else Double.NaN
    }

    /**
     * The answer to the last rise, now at [current] with [levelDbfs]: true if the level rose by more
     * than the real gain plus [OVER_EXCESS_DB] (products, 3 dB per dB), from steady, measurable,
     * unclipped windows at both ends. Forgets the rise either way.
     */
    private fun roseTooMuch(current: Int, levelDbfs: Double, clip: Double): Boolean {
        val from = riseFrom
        val fromDbfs = riseFromDbfs
        riseFrom = NO_RISE
        if (from == NO_RISE || current <= from || fromDbfs.isNaN()) return false
        if (!steady() || !measurable(levelDbfs) || clip > profile.clipUpMax) return false
        return antennaDbfs(levelDbfs, adcFloorDbfs) - antennaDbfs(fromDbfs, adcFloorDbfs) > (real(current) - real(from)) / 10.0 + OVER_EXCESS_DB
    }

    /** [g] with [why] for the log, null if it is [current]. */
    private fun say(g: Int, current: Int, why: String): Int? {
        note = why
        return g.takeIf { it != current }
    }

    /**
     * Probes the top step (at most [limit], where a remembered signal fits) once: at the floor
     * nothing tells whether more gain helps. Already at the top: the gain does not matter at the
     * floor, back to the profile's start at most (headroom for what comes). Not while a reading of
     * the hold would lie over the window at the top ([reach]): null then, it waits.
     */
    private fun probe(sorted: List<Int>, current: Int, limit: Int): Int? {
        if (current >= sorted.last()) {
            probed = true
            val g = minOf(current, floorStep(sorted, profile.startTenthDb))
            bandTenth = g
            return say(g, current, "Probe: am Boden")
        }
        val top = probeTop(sorted, limit) ?: return null
        if (top <= current) return null
        probed = true
        probeFrom = current
        check = Check.PROBE
        riseFrom = NO_RISE
        return say(top, current, "Probe: höchste Stufe")
    }

    /** Where the probe would go: the top step under [limit], null while a reading of the hold would lie over the window there. */
    private fun probeTop(sorted: List<Int>, limit: Int): Int? = floorStep(sorted, limit).takeIf { reach() >= real(it) }

    /**
     * How far a climb from the floor may go: where a signal of the hold that was measured (over the
     * floor) would reach the window's upper edge; [current] if there is none (only the probe goes
     * further) or one clipped.
     */
    private fun floorReach(sorted: List<Int>, current: Int): Int =
        reach().let { if (it == Int.MIN_VALUE || it == Int.MAX_VALUE) current else maxOf(current, scale.atOrBelow(sorted, it)) }

    /** Starts the step down of the check at [current] (its reading [levelDbfs], [clip], [pk]); null where no step is low enough. */
    private fun stepDown(sorted: List<Int>, current: Int, levelDbfs: Double, clip: Double, pk: Double): Int? {
        val lower = scale.atOrBelow(sorted, real(current) - CHECK_DROP_TENTH)
        if (lower >= current) return null
        check = Check.BELOW
        checkUpper = current
        checkLower = lower
        checkUpperDbfs = levelDbfs
        checkUpperClip = clip
        checkUpperPeak = pk
        return say(lower, current, "Prüfung: eine Stufe tiefer")
    }

    /** Where the probe settles from the top's reading: as acquisition would from there, never higher. */
    private fun settleFromTop(sorted: List<Int>, top: Int, levelDbfs: Double, clip: Double, pk: Double): Int =
        minOf(top, acquireStep(profile, clip, antennaDbfs(levelDbfs, adcFloorDbfs), pk, sorted, top, scale))

    /** One finished measurement of the probe or the check, at [current]. */
    private fun checkStep(now: Long, sorted: List<Int>, current: Int): Int? {
        val p = profile
        val lvl = level()
        val clip = clipSum / samples
        val pk = peak
        val steady = steady()
        val phase = check
        check = Check.NONE
        restart(now)
        when (phase) {
            Check.PROBE -> {
                if (atFloor(lvl, clip)) {
                    // even the top lifts nothing over the floor: the gain does not matter for what is received here
                    val g = minOf(probeFrom, floorStep(sorted, p.startTenthDb))
                    bandTenth = g
                    return say(g, current, "Probe: hebt nichts")
                }
                checkProbe = true
                checkRun = 0
                if (steady && measurable(lvl) && clip <= p.clipDown) stepDown(sorted, current, lvl, clip, pk)?.let { return it }
                // lifted, but nothing to judge an overload by: settles from the top's reading
                checkProbe = false
                val g = settleFromTop(sorted, current, lvl, clip, pk)
                bandTenth = g
                return say(g, current, "Probe: hebt")
            }
            Check.ABOVE -> {
                if (steady && measurable(lvl)) stepDown(sorted, current, lvl, clip, pk)?.let { return it }
                if (!steady && ++aboveTries < CHECK_RUN) { check = Check.ABOVE; return null }
                // nothing to judge: stays without a lock
                rechecking = false
                nextCheckAt = now + p.holdMs
                return null
            }
            Check.BELOW -> {
                val answer = if (steady) overloadAnswer(p, checkUpperDbfs, checkUpperClip, lvl, clip, (real(checkUpper) - real(checkLower)) / 10.0, adcFloorDbfs) else null
                if (answer == true) {
                    // overloaded: held at the lower step, and one step further down while the answer stays so
                    lockTenth = checkLower
                    lockedFrom = checkUpper
                    lockUntil = now + lockMs
                    bandTenth = if (checkProbe) checkLower else minOf(bandTenth ?: checkLower, checkLower)
                    rechecking = false
                    val locked = "übersteuert: gehalten ${lockMs / 60_000} min"
                    note = locked
                    if (++checkRun < CHECK_RUN && measurable(lvl) && clip <= p.clipDown) stepDown(sorted, current, lvl, clip, pk)?.let { note = "$locked, Prüfung eine Stufe tiefer"; return it }
                    checkProbe = false
                    nextCheckAt = now + p.holdMs
                    return null
                }
                // clean, or it cannot tell: back to the step under test
                if (answer == false && rechecking) lockMs = LOCK_MS
                rechecking = false
                nextCheckAt = now + p.holdMs
                var g = minOf(checkUpper, limit(sorted))
                if (checkProbe) g = minOf(g, settleFromTop(sorted, checkUpper, checkUpperDbfs, checkUpperClip, checkUpperPeak))
                checkProbe = false
                bandTenth = maxOf(bandTenth ?: g, g)
                return say(g, current, if (answer == false) "Prüfung: sauber" else "Prüfung: unklar")
            }
            Check.NONE -> return null
        }
    }

    /**
     * One reading of the engine ([clipped share, RMS dBFS, samples]) at [now], with the tuner at
     * [current] (one of [gains]): the gain to set now, or null to stay.
     */
    fun step(level: DoubleArray, now: Long, gains: List<Int>, current: Int): Int? {
        note = null
        if (gains.isEmpty() || level.size < 3 || level[2] <= 0) return null
        if (!measuring) {  // may still hold samples from before the change
            measuring = true
            firstAt = now
            partStart = now
            return null
        }
        val p = profile
        val sorted = scale.ladder(gains)
        val band = bandTenth ?: current
        bandTenth = band
        val clip = level[0]
        val rms = level[1]
        val n = level[2]
        recent.addLast(Reading(now, real(current), rms, clip > p.clipUpMax))
        floorDbfs = minOf(floorDbfs, rms)
        while (now - recent.first().t >= p.holdMs) recent.removeFirst()
        // a reading at most RENEW_DB weaker than a kept transmission: that traffic goes on
        val heard = rms - real(current) / 10.0
        for (r in memory) if (heard >= FIT_DBFS - r.fitTenth / 10.0 - RENEW_DB) r.renewed = now
        if (memory.isNotEmpty()) memory.removeAll { now - it.seen >= MEMORY_MS || now - it.renewed >= lifetimeMs(it.fitTenth, sorted) }

        if (acquiring || now - since >= p.settleMs) {
            clipSum += clip * n
            samples += n
            levels += rms
            peak = maxOf(peak, rms)
        }
        if (acquiring) {
            if (now - firstAt < p.acquireMs) return null
            val lvl = level()
            val clipped = clipSum / samples
            val floorNow = judge && atFloor(lvl, clipped)
            if (floorNow && lvl < p.lowDbfs && !probed && !downOnly && !upOnly && (current >= sorted.last() || (probeTop(sorted, limit(sorted)) ?: current) > current)) {
                // at the floor the level says nothing: acquisition ends here, one probe tells the rest
                acquiring = false
                correctionDue = true
                bandTenth = current
                restart(now)
                return probe(sorted, current, limit(sorted))
            }
            if (judge && !downOnly && roseTooMuch(current, lvl, clipped)) {
                // the last jump lifted the level by more than the gain: products, or something
                // that started; one step down tells which
                acquiring = false
                if (!upOnly) correctionDue = true
                bandTenth = if (upOnly) maxOf(band, current) else current
                upOnly = false
                val pk = peak
                restart(now)
                checkProbe = false
                checkRun = 0
                return stepDown(sorted, current, lvl, clipped, pk)
            }
            var g = acquireStep(p, clipped, if (judge) antennaDbfs(lvl, adcFloorDbfs) else lvl, peak, sorted, current, scale)
            if (floorNow) g = minOf(g, floorReach(sorted, current))  // from the floor by the level only as far as a measured signal allows
            if (downOnly) g = minOf(g, current)
            if (upOnly) {
                val free = maxOf(current, minOf(g, limit(sorted)))
                g = maxOf(current, minOf(free, stepUnder(sorted, upTo)))
                // held under what it measured by traffic of the hold: once more when that has left the hold
                if (g < free && corrections < CORRECTION_TRIES) { correctionDue = true; correctionAt = now + p.holdMs }
            }
            if (g > current) noteRise(current, lvl, clipped)
            round++
            if (g == current || round >= rounds) {
                acquiring = false
                if (!downOnly && !upOnly) correctionDue = true
                bandTenth = if (downOnly) minOf(band, g) else if (upOnly) maxOf(band, g) else g
                downOnly = false
                upOnly = false
            }
            restart(now)
            return g.takeIf { it != current }
        }

        sight(clip, rms, current, sorted, now)
        val limit = limit(sorted)
        pendingReturn?.let { r ->
            pendingReturn = null
            val g = if (pendingDown) minOf(r, current) else minOf(r, limit)
            pendingDown = false
            if (g != current) {
                restart(now)
                return say(g, current, "Prüfung abgebrochen")
            }
        }
        if (overshootCheck) {
            // after a blind step: the first reading of the same transmission that does not clip
            // measures it; if it fits higher, go there once (never above the band's own gain)
            if (now - lastLoud >= PRESENT_MS) overshootCheck = false
            else if (clip <= p.clipDown && rms > p.highDbfs) {
                overshootCheck = false
                val fit = minOf(limit, floorStep(sorted, band))
                if (fit > current) {
                    check = Check.NONE
                    riseFrom = NO_RISE
                    restart(now)
                    return fit
                }
            }
        }

        // prompt step down: clipping in each of the last CLIP_PARTS parts, to where the signal fits
        partClip += clip * n
        partPow += Math.pow(10.0, rms / 10) * n
        partN += n
        if (now - partStart >= CLIP_PART_MS) {
            parts.addLast(doubleArrayOf(partClip / partN, partPow / partN))
            if (parts.size > CLIP_PARTS) parts.removeFirst()
            partClip = 0.0; partPow = 0.0; partN = 0.0
            partStart = now
            if (parts.size == CLIP_PARTS && parts.all { it[0] > p.clipDown }) {
                // it clipped here for 1.5 s: it fits at most one step lower (a clipped reading's
                // level is only a lower bound). Where the level is compressed near full scale it
                // says little about how far: at least [ACQUIRE_CLIP_DROP_TENTH] down then, so a very
                // strong signal is measured within seconds
                remember(if (current <= sorted.first()) real(current) - 1 else real(below(sorted, current)), now, sorted)
                var g = minOf(below(sorted, current), limit(sorted))
                val partsDbfs = 10 * Math.log10(parts.sumOf { it[1] } / CLIP_PARTS + 1e-12)
                if (partsDbfs >= COMPRESSED_DBFS) {
                    g = minOf(g, scale.atOrBelow(sorted, real(current) - ACQUIRE_CLIP_DROP_TENTH))
                    overshootCheck = true
                }
                check = Check.NONE
                checkProbe = false
                riseFrom = NO_RISE
                restart(now)
                return g.takeIf { it != current }
            }
        }

        // the probe or the overload check measures: nothing else moves the gain meanwhile
        if (check != Check.NONE) {
            if (now - since < p.settleMs + CHECK_MS || samples <= 0) return null
            return checkStep(now, sorted, current)
        }

        // a lock expires: the step that overloaded is checked once more (twice as long if it still does)
        if (lockTenth != Int.MAX_VALUE && now >= lockUntil) {
            val up = lockedFrom
            lockTenth = Int.MAX_VALUE
            if (judge && current < up && up <= limit(sorted) && recent.none { it.clipped }) {
                lockMs = minOf(lockMs * 2, LOCK_MAX_MS)
                rechecking = true
                aboveTries = 0
                checkProbe = false
                checkRun = 0
                check = Check.ABOVE
                riseFrom = NO_RISE
                restart(now)
                return say(up, current, "Sperre abgelaufen: Prüfung")
            }
        }

        if (now - since < p.settleMs + p.intervalMs || samples <= 0) return null
        val clipped = clipSum / samples
        // the answer to the last rise: more than the gain, one step down tells whether it is an overload
        if (roseTooMuch(current, level(), clipped) && judge && now >= nextCheckAt) {
            checkProbe = false
            checkRun = 0
            val g = stepDown(sorted, current, level(), clipped, peak)
            restart(now)
            if (g != null) return g
            return null
        }
        // too loud by level only for LOUD_WINDOWS windows in a row: an over of a few seconds that
        // fills one window is not the band's level (it would pump down and up again)
        loudWindows = if (level() > p.highDbfs) loudWindows + 1 else 0
        val lvl = if (loudWindows >= LOUD_WINDOWS) level() else minOf(level(), p.highDbfs)
        if (loudWindows >= LOUD_WINDOWS) loudWindows = 0
        // the hold is over for a step up when no reading of it clipped or would lie over the window
        // one step higher; traffic inside the window does not count against it
        val reach = reach()
        val next = above(sorted, current) ?: current
        val held = reach >= real(next)
        if (correctionDue && held && now >= correctionAt) {
            // once after an acquisition: the band is quieter than measured (an over during the
            // measurement): measure it again as acquisition does, upwards only, at most
            // [CORRECTION_ROUNDS] rounds, the loudest reading under the window's top, never where a
            // reading of the hold would lie over the window
            correctionDue = false
            if (lvl < p.lowDbfs && clipped <= p.clipUpMax && current < limit) {
                corrections++
                acquiring = true
                upOnly = true
                upTo = reach
                round = 0
                rounds = CORRECTION_ROUNDS
                restart(now)
                return null
            }
        }
        // at the floor no step up beyond the band's own gain can be judged: once, the probe tells
        val floorNow = atFloor(level(), clipped)
        if (judge && floorNow && held && !probed && current >= minOf(band, limit) && next > current && next <= limit) {
            probe(sorted, current, limit)?.let { restart(now); return it }
        }
        // beyond the band's own gain the band itself (its quieter readings, not the traffic) must
        // also stay under the window's lower edge one step up
        // at the floor single steps only as far as a measured signal of the hold allows ([reach]); past that only the probe
        val quiet = held && (!floorNow || reach != Int.MAX_VALUE) && (quietDbfs(next)?.let { it < p.lowDbfs } ?: true)
        val g = decide(p, clipped, lvl, sorted, current, quiet = quiet, limit = limit, band = band, reach = stepUnder(sorted, reach), scale = scale)
        // the band's own gain moves with what the band asks for, not with a strong signal: down
        // only when the band stayed over the window for a whole hold, between the overs too
        if (g < current && clipped <= p.clipDown && lvl > p.highDbfs) {
            // too loud by level: the band itself when it stayed so for a whole hold, else a
            // transmission, kept as one that fits here (while its traffic goes on and its lifetime
            // after that), so its next over is not let back up to the edge of the window
            if (bandLoud(now, band)) bandTenth = g else remember(real(g), now, sorted)
        }
        if (g > band) bandTenth = g
        if (g < current && clipped > p.clipDown) remember(real(g), now, sorted)  // it clipped here
        if (g > current) noteRise(current, level(), clipped)
        restart(now)
        return g.takeIf { it != current }
    }

    /**
     * The window's level: the median of its readings. A continuous signal gives its level, a band
     * with bursts its level between them: a burst that does not clip does not turn the gain down
     * (clipping does), and AM peaks do not move it.
     */
    private fun level(): Double {
        if (levels.isEmpty()) return -200.0
        val v = levels.sorted()
        return if (v.size % 2 == 1) v[v.size / 2] else (v[v.size / 2 - 1] + v[v.size / 2]) / 2
    }
}

/** No rise waiting for its answer. */
private const val NO_RISE = Int.MIN_VALUE
