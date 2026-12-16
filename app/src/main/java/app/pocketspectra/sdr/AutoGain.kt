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
 * A pure state machine: one [step] per reading, no clock and no engine; the caller sets the gain.
 */
class AutoGain(val profile: Profile) {
    /**
     * [startTenthDb]: first gain without a stored value. The input level is kept between
     * [lowDbfs] and [highDbfs] (RMS of the samples, full scale = 0 dBFS); [clipDown] is the share
     * of samples at the ADC's ends above which the gain goes down regardless of the level.
     * A step up is taken only if clipping stays under [clipUpMax]. One slow decision per
     * [intervalMs] after [settleMs]; no step up for [holdMs] after the last strong reading;
     * [acquireMs]: length of one acquisition measurement. [bursts]: after acquisition the gain is
     * tracked for signals that come and go ([BurstGain]) instead of by the window.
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
        val bursts: BurstGain.Rules? = null,
    )

    companion object {
        /**
         * ADS-B: what the stick delivers is mostly noise with short bursts. As in dump1090-fa's
         * adaptive gain the noise floor is raised to about 30 dB below full scale (its default
         * dynamic range target for RTL-SDR): the stick's own noise then dominates and weak
         * aircraft are not lost behind the ADC, while near ones still have room. Loud bursts that
         * clip push it down.
         */
        val ADSB = Profile("ADS-B", startTenthDb = 400, lowDbfs = -31.0, highDbfs = -26.0, clipDown = 5e-4, clipUpMax = 5e-5, intervalMs = 10_000, settleMs = 2_000, bursts = BurstGain.Rules(floorMaxDbfs = -24.0))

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
        val PACKET = Profile("Pakete", startTenthDb = 330, lowDbfs = -32.0, highDbfs = -25.0, clipDown = 5e-4, clipUpMax = 5e-5, intervalMs = 8_000, settleMs = 1_500, bursts = BurstGain.Rules(floorMaxDbfs = -14.0))

        /** Continuous digital channels (TETRA, TETRAPOL, P25, an MPT1327 control channel): like DAB+, a little more headroom. */
        val DIGITAL = Profile("Digital", startTenthDb = 330, lowDbfs = -26.0, highDbfs = -18.0, clipDown = 2e-4, clipUpMax = 2e-5, intervalMs = 4_000, settleMs = 1_500)

        /**
         * Digital voice (DMR, dPMR, NXDN, D-Star, YSF, M17): mostly simplex or repeater overs with
         * silence between them, like analog voice. The noise of a silent channel is held as low as
         * there ([ANALOG]'s lower edge), the overs keep DIGITAL's headroom.
         */
        val DIGITAL_VOICE = DIGITAL.copy(lowDbfs = -30.0, bursts = BurstGain.Rules(floorMaxDbfs = -22.0))

        /** MPT1327: a control channel is continuous, a traffic or data channel comes and goes: tracked by its bursts. */
        val MPT1327 = DIGITAL.copy(bursts = BurstGain.Rules(floorMaxDbfs = -28.0))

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
            Function.TETRA, Function.TETRAPOL, Function.P25 -> DIGITAL
            Function.MPT1327 -> MPT1327
            Function.DIGIVOICE -> DIGITAL_VOICE
            Function.WXSAT, Function.LRPT -> SAT
            Function.SSTV, Function.FAX, Function.RTTY, Function.FT8, Function.DCF77 -> ANALOG
        }

        /** The tuner step nearest to [tenthDb]. */
        fun nearest(gains: List<Int>, tenthDb: Int): Int = gains.minByOrNull { kotlin.math.abs(it - tenthDb) } ?: tenthDb

        /** The highest step at or below [tenthDb], [Int.MAX_VALUE] staying unlimited. */
        private fun floorStepOrMin(sorted: List<Int>, tenthDb: Int): Int = if (tenthDb == Int.MAX_VALUE) tenthDb else floorStep(sorted, tenthDb)

        /** The highest step at or below [tenthDb], the lowest step if there is none. */
        private fun floorStep(sorted: List<Int>, tenthDb: Int): Int = sorted.lastOrNull { it <= tenthDb } ?: sorted.first()

        /**
         * One slow decision from a window: down on clipping (one step, two on heavy clipping) or a
         * level over the window (to the window's middle, at least one step), down to [limit] (where the remembered strong signal fits) when above it.
         * Up only when nothing clips. Back to the band's own gain [band] in one step, but not above
         * [reach] (where every reading of the hold stays inside the window); beyond it one step and only when
         * [quiet] (no strong reading during the hold); never above [limit].
         */
        fun decide(p: Profile, clip: Double, levelDbfs: Double, gains: List<Int>, current: Int, quiet: Boolean, limit: Int = Int.MAX_VALUE, band: Int = current, reach: Int = if (quiet) Int.MAX_VALUE else current): Int {
            if (gains.isEmpty()) return current
            val sorted = gains.sorted()
            val i = sorted.indexOf(nearest(sorted, current))
            return when {
                clip > p.clipDown * 10 -> minOf(sorted[maxOf(0, i - 2)], floorStep(sorted, limit))
                clip > p.clipDown -> minOf(sorted[maxOf(0, i - 1)], floorStep(sorted, limit))
                // a level over the window long enough to count is measured well: to the middle
                levelDbfs > p.highDbfs -> minOf(sorted[maxOf(0, i - 1)], floorStep(sorted, current + Math.round(((p.lowDbfs + p.highDbfs) / 2 - levelDbfs) * 10).toInt()), floorStep(sorted, limit))
                current > limit -> floorStep(sorted, limit)
                clip > p.clipUpMax -> current
                current < minOf(band, limit) -> maxOf(current, floorStep(sorted, minOf(band, limit, reach)))
                !quiet -> current
                i + 1 < sorted.size && sorted[i + 1] <= limit -> sorted[i + 1]
                else -> current
            }
        }

        /**
         * One acquisition decision: the gain that puts the level into the window in one jump.
         * Heavy clipping: [ACQUIRE_CLIP_DROP_TENTH] lower (the level is compressed and says
         * little). Light clipping or too loud: to the window's middle, on clipping at least two
         * steps. Too quiet: up to [ACQUIRE_ABOVE_LOW_DB] over the lower edge, but the loudest
         * reading ([peakDbfs]) must stay under the upper edge. Never above the step that does it.
         */
        fun acquireStep(p: Profile, clip: Double, levelDbfs: Double, peakDbfs: Double, gains: List<Int>, current: Int): Int {
            if (gains.isEmpty()) return current
            val sorted = gains.sorted()
            val i = sorted.indexOf(nearest(sorted, current))
            val mid = (p.lowDbfs + p.highDbfs) / 2
            fun by(db: Double) = floorStep(sorted, current + Math.round(db * 10).toInt())
            return when {
                clip > p.clipDown * 10 -> floorStep(sorted, current - ACQUIRE_CLIP_DROP_TENTH)
                clip > p.clipDown -> minOf(by(mid - levelDbfs), sorted[maxOf(0, i - 2)])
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

    /** A remembered transmission: the highest step (0.1 dB) at which it fits, and when it was last seen. */
    private class Signal(var fitTenth: Int, var seen: Long, var renewed: Long)
    private val memory = ArrayList<Signal>()

    /** A reading of the last [Profile.holdMs]: when, at which gain, its RMS, whether it clipped. */
    private class Reading(val t: Long, val gain: Int, val rms: Double, val clipped: Boolean)
    private val recent = ArrayDeque<Reading>()
    private var heldFrom = 0L         // readings are kept since then (the last acquisition)
    private var floorDbfs = 0.0       // the quietest reading since acquisition

    /** The strongest remembered signal's step, none = [Int.MAX_VALUE]. */
    val memoryTenth: Int get() = memory.minOfOrNull { it.fitTenth } ?: Int.MAX_VALUE
    private var lastLoud = Long.MIN_VALUE / 2
    private var correctionDue = false  // the one upward correction after an acquisition
    private var correctionAt = 0L      // not before then
    private var corrections = 0        // corrections since the acquisition
    private var upOnly = false         // that correction runs: a short acquisition that may only go up
    private var upTo = Int.MAX_VALUE   // ... and not above this (where every reading of the hold stays in the window)
    private var overshootCheck = false // a blind 20 dB step down: the first clean reading of the same transmission may correct it

    /** Tracking for signals that come and go, for profiles with [Profile.bursts]. */
    private val bursts: BurstGain? = profile.bursts?.let { BurstGain(profile, it) }

    /**
     * The first measurement after the control starts may still be the stick's own AGC (an rtl_tcp
     * server keeps it on until the first manual gain arrives and has more in its queue than the
     * engine can skip): a heavily clipped first measurement is measured once more before it counts.
     */
    private var firstMeasurement = true

    /** Acquiring from a gain stored for bursts: only clipping takes it down. */
    private var storedBursts = false

    /**
     * The old gain says nothing about what comes now (another function, band, sample rate, stick,
     * a channel of the DAB+ scan): find the gain anew, quickly, in at most [maxRounds] rounds.
     * Forgets the strong signal's memory: it belonged to the old situation. [stored]: the gain
     * comes from what was found here before; with [Profile.bursts] it was set for the bursts, which
     * a short measurement cannot judge (between them it is too quiet, during one too loud), so
     * acquisition only takes it down, and only on clipping.
     */
    fun acquire(now: Long, maxRounds: Int = ACQUIRE_ROUNDS, stored: Boolean = false) {
        acquiring = true
        downOnly = stored && bursts != null
        storedBursts = downOnly
        bursts?.reset(now)
        upOnly = false
        upTo = Int.MAX_VALUE
        correctionDue = false
        correctionAt = 0L
        corrections = 0
        overshootCheck = false
        round = 0
        rounds = maxRounds
        bandTenth = null
        forget(now)
        restart(now)
    }

    /**
     * The receiver's front end changed (e.g. the tuner's filter width). Narrower: the level can only
     * fall, the measurement starts again. [widened]: the level may rise, one quick measurement
     * that may only step down. The memory and the band's own gain are kept either way.
     */
    fun frontEndChanged(now: Long, widened: Boolean) {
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
     * How far the gain may go back up towards the band's own gain: the highest gain at which every
     * reading of the last hold would stay at or under the window's upper edge [Profile.highDbfs]
     * (its level referred to the antenna, reading minus gain), where the slow decision leaves it:
     * a rise never lands where the "too loud" rule takes it back. [Int.MIN_VALUE] if a reading of
     * the hold clipped (its level is unknown). Readings within [NEAR_FLOOR_DB] of the quietest one
     * since acquisition are the floor (at a low gain the ADC's own), which says nothing about the
     * antenna.
     */
    private fun reach(): Int {
        if (recent.any { it.clipped }) return Int.MIN_VALUE
        val quiet = floorDbfs + NEAR_FLOOR_DB
        return recent.filter { it.rms > quiet }.maxOfOrNull { it.rms - it.gain / 10.0 }
            ?.let { Math.floor((profile.highDbfs - it) * 10).toInt() } ?: Int.MAX_VALUE
    }

    /**
     * The band's own level at [gainTenth] (dBFS): the readings of the hold referred to the antenna,
     * the quietest [QUIET_SHARE] of them, so traffic that fills less than the rest of the hold
     * does not raise it. Null without readings.
     */
    private fun quietDbfs(gainTenth: Int): Double? {
        if (recent.isEmpty()) return null
        val v = recent.map { it.rms - it.gain / 10.0 }.sorted()
        return v[((v.size - 1) * QUIET_SHARE).toInt()] + gainTenth / 10.0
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
        return v.rms - v.gain / 10.0 + band / 10.0 > profile.highDbfs
    }

    /**
     * How long a signal that fits at [fitTenth] is kept after its last sighting: [MEMORY_MS] while
     * protecting against it costs at most [COST_FULL_TENTH] under the band's own gain, then falling
     * smoothly (geometrically) to the profile's hold at [COST_HOLD_TENTH]; the hold for a signal
     * that fits on no step. Never shorter than the hold.
     */
    fun lifetimeMs(fitTenth: Int, sorted: List<Int>): Long {
        val hold = profile.holdMs
        if (fitTenth < sorted.first()) return hold
        val cost = (bandTenth ?: return MEMORY_MS) - floorStep(sorted, fitTenth)
        if (cost <= COST_FULL_TENTH) return MEMORY_MS
        if (cost >= COST_HOLD_TENTH) return hold
        val x = (cost - COST_FULL_TENTH).toDouble() / (COST_HOLD_TENTH - COST_FULL_TENTH)
        return maxOf(hold, (MEMORY_MS * Math.pow(hold.toDouble() / MEMORY_MS, x)).toLong())
    }

    /** The step the remembered signals limit the gain to (the lowest step for one that fits nowhere), [Int.MAX_VALUE] if none. */
    private fun limit(sorted: List<Int>): Int = memoryTenth.let { if (it == Int.MAX_VALUE) it else floorStep(sorted, it) }

    /** A strong signal seen at [current]: remember where it fits. */
    private fun sight(clip: Double, rms: Double, current: Int, sorted: List<Int>, now: Long) {
        val clipped = clip > profile.clipDown
        if (!clipped && rms <= profile.highDbfs) return
        lastLoud = now
        remember(current + Math.round((FIT_DBFS - rms) * 10).toInt(), now, sorted)
    }

    /**
     * A strong signal fits at most at [fitTenth] (seen at [now]), kept as the step at or under it.
     * Within one transmission (one seen less than [PRESENT_MS] ago) it is that transmission, its
     * estimate refined (a clipped reading's bound tightens as the gain comes down); else a new one.
     * Each transmission keeps its own fit: a later, weaker over does not inherit an earlier extreme.
     */
    private fun remember(fitTenth: Int, now: Long, sorted: List<Int>) {
        val fit = if (fitTenth < sorted.first()) fitTenth else floorStep(sorted, fitTenth)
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

    /**
     * One reading of the engine ([clipped share, RMS dBFS, samples]) at [now], with the tuner at
     * [current] (one of [gains]): the gain to set now, or null to stay.
     */
    fun step(level: DoubleArray, now: Long, gains: List<Int>, current: Int): Int? {
        if (gains.isEmpty() || level.size < 3 || level[2] <= 0) return null
        if (!measuring) {  // may still hold samples from before the change
            measuring = true
            firstAt = now
            partStart = now
            return null
        }
        val p = profile
        val sorted = gains.sorted()
        val i = sorted.indexOf(nearest(sorted, current))
        val band = bandTenth ?: current
        bandTenth = band
        val clip = level[0]
        val rms = level[1]
        val n = level[2]
        recent.addLast(Reading(now, current, rms, clip > p.clipUpMax))
        floorDbfs = minOf(floorDbfs, rms)
        while (now - recent.first().t >= p.holdMs) recent.removeFirst()
        // a reading at most RENEW_DB weaker than a kept transmission: that traffic goes on
        val heard = rms - current / 10.0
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
            if (firstMeasurement) {
                firstMeasurement = false
                if (clipSum / samples > p.clipDown * 10) {
                    restart(now)
                    return null
                }
            }
            var g = acquireStep(p, clipSum / samples, level(), peak, sorted, current)
            if (downOnly) g = minOf(g, current)
            // a gain stored for bursts: a level over the window may be one of them, only clipping counts
            if (storedBursts && clipSum / samples <= p.clipDown) g = current
            if (upOnly) {
                val free = maxOf(current, minOf(g, limit(sorted)))
                g = maxOf(current, minOf(free, floorStepOrMin(sorted, upTo)))
                // held under what it measured by traffic of the hold: once more when that has left the hold
                if (g < free && corrections < CORRECTION_TRIES) { correctionDue = true; correctionAt = now + p.holdMs }
            }
            round++
            if (g == current || round >= rounds) {
                acquiring = false
                if (!downOnly && !upOnly && bursts == null) correctionDue = true
                bursts?.changed(now, jump = !storedBursts)
                bandTenth = if (downOnly) minOf(band, g) else if (upOnly) maxOf(band, g) else g
                downOnly = false
                upOnly = false
                storedBursts = false
            }
            restart(now)
            return g.takeIf { it != current }
        }

        if (bursts != null) {
            // what the bursts allowed is the band's own gain: stored for the next start
            val g = bursts.step(clip, rms, now, sorted, current)
            bandTenth = g ?: current
            if (g != null) restart(now)
            return g?.takeIf { it != current }
        }

        sight(clip, rms, current, sorted, now)
        val limit = limit(sorted)
        if (overshootCheck) {
            // after a blind step: the first reading of the same transmission that does not clip
            // measures it; if it fits higher, go there once (never above the band's own gain)
            if (now - lastLoud >= PRESENT_MS) overshootCheck = false
            else if (clip <= p.clipDown && rms > p.highDbfs) {
                overshootCheck = false
                val fit = minOf(limit, floorStep(sorted, band))
                if (fit > current) {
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
                remember(if (i == 0) current - 1 else sorted[i - 1], now, sorted)
                var g = minOf(sorted[maxOf(0, i - 1)], floorStep(sorted, memoryTenth))
                val partsDbfs = 10 * Math.log10(parts.sumOf { it[1] } / CLIP_PARTS + 1e-12)
                if (partsDbfs >= COMPRESSED_DBFS) {
                    g = minOf(g, floorStep(sorted, current - ACQUIRE_CLIP_DROP_TENTH))
                    overshootCheck = true
                }
                restart(now)
                return g.takeIf { it != current }
            }
        }

        if (now - since < p.settleMs + p.intervalMs || samples <= 0) return null
        val clipped = clipSum / samples
        // too loud by level only for LOUD_WINDOWS windows in a row: an over of a few seconds that
        // fills one window is not the band's level (it would pump down and up again)
        loudWindows = if (level() > p.highDbfs) loudWindows + 1 else 0
        val lvl = if (loudWindows >= LOUD_WINDOWS) level() else minOf(level(), p.highDbfs)
        if (loudWindows >= LOUD_WINDOWS) loudWindows = 0
        // the hold is over for a step up when no reading of it clipped or would lie over the window
        // one step higher; traffic inside the window does not count against it
        val reach = reach()
        val next = if (i + 1 < sorted.size) sorted[i + 1] else current
        val held = reach >= next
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
        // beyond the band's own gain the band itself (its quieter readings, not the traffic) must
        // also stay under the window's lower edge one step up
        val quiet = held && (quietDbfs(next)?.let { it < p.lowDbfs } ?: true)
        val g = decide(p, clipped, lvl, sorted, current, quiet = quiet, limit = limit, band = band, reach = reach)
        // the band's own gain moves with what the band asks for, not with a strong signal: down
        // only when the band stayed over the window for a whole hold, between the overs too
        if (g < current && clipped <= p.clipDown && lvl > p.highDbfs) {
            // too loud by level: the band itself when it stayed so for a whole hold, else a
            // transmission, kept as one that fits here (while its traffic goes on and its lifetime
            // after that), so its next over is not let back up to the edge of the window
            if (bandLoud(now, band)) bandTenth = g else remember(g, now, sorted)
        }
        if (g > band) bandTenth = g
        if (g < current && clipped > p.clipDown) remember(g, now, sorted)  // it clipped here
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
