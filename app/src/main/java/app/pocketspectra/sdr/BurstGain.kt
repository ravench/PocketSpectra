// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

/**
 * Gain tracking for signals that come and go (pagers, packets, digital voice overs, ADS-B), used by
 * [AutoGain] after its acquisition for profiles with [AutoGain.Profile.bursts].
 *
 * Between bursts the stick delivers only noise, so a rule that looks at the level sets the gain
 * for the noise: it climbs in the gaps and the next burst arrives clipped, or a strong burst pulls
 * it down and it stays at the floor. Here the gain is judged by the bursts themselves, step by step,
 * as they were seen at that step:
 * - **Clipping budget.** A step stays while the readings that clip are at most [Rules.clipBudget]
 *   of the readings taken at it (over the last [Rules.observeMs]). A short burst that clips now and
 *   then costs little (a constant-envelope signal still decodes; only that moment is lost), the
 *   noise between bursts stays well above the ADC's own floor. A neighbour that transmits often
 *   breaks the budget and the gain comes down.
 * - **Fast attack.** The budget is judged from [JUDGE_MS] at a step on, so a step just taken that
 *   meets a burst comes down within seconds; down to where the clipped readings (their median)
 *   would fit under [AutoGain.FIT_DBFS], at least one step, at least [COMPRESSED_DROP_TENTH] when
 *   they are compressed near full scale (they say little then).
 * - **No release in the gaps.** A step that broke the budget is barred for [Rules.barMs], twice
 *   as long each time it breaks it again soon after (at most [BAR_MAX_MS]), and the bar is renewed
 *   while the bursts go on (a reading that would lie over [CLIP_ONSET_DBFS] there): the bursts are
 *   remembered per step, by what they did there, not by a table of what a step should give (the
 *   real gain of a tuner step depends on the frequency and the stick). Up only one step at a time,
 *   after [Rules.upAfterMs] at the step without a clipped reading in the last [QUIET_UP_MS], and
 *   only while the band's quiet level (the quietest quarter of the readings) stays under
 *   [Rules.floorMaxDbfs] one step up, so a continuous signal is held below full scale.
 * - **Quick start.** Once after each acquisition that did not start from a stored gain (it keeps
 *   the profile's window), a quiet level
 *   more than [FAR_BELOW_DB] under [Rules.floorMaxDbfs] is taken up in one jump, not above a
 *   barred step and not so far that the loud readings seen at the step would clip; from there on
 *   single steps, so a neighbour that was silent for the first seconds is met one step at a time.
 * - **Too loud band.** If even the quiet level lies over [Rules.floorMaxDbfs] (+ [FLOOR_HYST_DB])
 *   after [LOUD_MS] at a step (a signal that is on most of the time), one step down, that step
 *   barred like one that broke the budget.
 *
 * A pure state machine like [AutoGain]: one [step] per reading, no clock.
 */
class BurstGain(val profile: AutoGain.Profile, val rules: Rules) {
    /**
     * [clipBudget]: share of the readings at a step that may clip; [floorMaxDbfs]: the band's quiet
     * level stays under this; [observeMs]: readings judged; [upAfterMs]: time at a step before the
     * next one up; [barMs]: how long a step that broke the budget is barred at first.
     */
    data class Rules(
        val clipBudget: Double = 0.05,
        val floorMaxDbfs: Double = -20.0,
        val observeMs: Long = 120_000,
        val upAfterMs: Long = 30_000,
        val barMs: Long = 600_000,
    )

    companion object {
        /** A step is judged from this long after it was set: a burst it meets brings it down within seconds. */
        const val JUDGE_MS = 2_000L

        /** The engine is read about this often; a reading stands for at most [MAX_READING_MS]. */
        const val READING_MS = 150L
        const val MAX_READING_MS = 500L

        /** No step up while a reading of the last this long clipped (a burst is on). */
        const val QUIET_UP_MS = 5_000L

        /** A bar is at most this long. */
        const val BAR_MAX_MS = 3_600_000L

        /** Down at least this far (0.1 dB) when the loud readings are compressed near full scale. */
        const val COMPRESSED_DROP_TENTH = 100

        /** A reading this loud (dBFS) would be near clipping: one that would be over it at a barred step keeps that step barred. */
        const val CLIP_ONSET_DBFS = -8.0

        /** A quiet level this far under [Rules.floorMaxDbfs] is taken up in one jump, to [JUMP_UNDER_DB] under it. */
        const val FAR_BELOW_DB = 9.0
        const val JUMP_UNDER_DB = 3.0

        /** The band counts as too loud only after this long at a step (its quiet level spans the gaps between bursts). */
        const val LOUD_MS = 10_000L

        /** The quiet level must lie this far over [Rules.floorMaxDbfs] before the band counts as too loud. */
        const val FLOOR_HYST_DB = 3.0

    }

    private class Seen(val t: Long, val gain: Int, val rms: Double, val clipped: Boolean)
    private val seen = ArrayDeque<Seen>()
    private val barredUntil = HashMap<Int, Long>()
    private val barLength = HashMap<Int, Long>()
    private var since = 0L
    private var jumpDue = true  // the one quick jump after an acquisition

    /** Steps barred at [now] (for the log and the tests). */
    fun barred(now: Long): List<Int> = barredUntil.filterValues { it > now }.keys.sorted()

    /** When the bar on [step] ends, null if it never had one (for the tests). */
    internal fun barEnd(step: Int): Long? = barredUntil[step]

    /** Forgets everything: another band or function. */
    fun reset(now: Long) {
        seen.clear()
        barredUntil.clear()
        barLength.clear()
        since = now
        jumpDue = true
    }

    /**
     * The gain was set from outside (acquisition): the readings at it start now. [jump]: the quick
     * jump may follow (not after a start from a stored gain: that one was set for the bursts).
     */
    fun changed(now: Long, jump: Boolean = true) {
        since = now
        jumpDue = jump
    }

    private fun bar(step: Int, now: Long) {
        val until = barredUntil[step]
        val len = barLength[step]
        // broken again while barred or within one bar length after it ended: twice as long
        val next = if (until != null && len != null && now < until + len) minOf(BAR_MAX_MS, len * 2) else rules.barMs
        barLength[step] = next
        barredUntil[step] = now + next
    }

    private fun isBarred(step: Int, now: Long) = (barredUntil[step] ?: Long.MIN_VALUE) > now

    /**
     * One reading ([clip] share, [rms] dBFS) at [now] with the tuner at [current] (one of the
     * [sorted] steps): the gain to set, or null to stay.
     */
    fun step(clip: Double, rms: Double, now: Long, sorted: List<Int>, current: Int): Int? {
        val clipped = clip > profile.clipDown
        seen.addLast(Seen(now, current, rms, clipped))
        while (now - seen.first().t > rules.observeMs) seen.removeFirst()
        // the bursts that barred a step go on: a reading that would clip there keeps it barred
        for (e in barredUntil.entries) if (e.value > now && e.key > current && (clipped || rms + (e.key - current) / 10.0 >= CLIP_ONSET_DBFS))
            e.setValue(maxOf(e.value, now + (barLength[e.key] ?: rules.barMs)))
        if (now - since < JUDGE_MS) return null
        val at = seen.filter { it.t >= since && it.gain == current }
        if (at.isEmpty()) return null
        val i = sorted.indexOf(AutoGain.nearest(sorted, current))
        // clipped time at this step in the last observeMs (each reading stands for the time since the one before)
        var clippedMs = 0L
        var prev = Long.MIN_VALUE
        for (r in seen) {
            if (r.clipped && r.t >= since && r.gain == current) clippedMs += if (prev == Long.MIN_VALUE) READING_MS else minOf(r.t - prev, MAX_READING_MS)
            prev = r.t
        }
        val budgetMs = (rules.clipBudget * rules.observeMs).toLong()
        val levels = at.map { it.rms }.sortedDescending()
        val quiet = levels[((levels.size - 1) * 0.75).toInt()]

        if (clippedMs > budgetMs && i > 0) {
            // the bursts break the budget here: down to where they would fit (their clipped readings
            // only say how loud they are at least: at least one step; where they are compressed
            // near full scale at least COMPRESSED_DROP_TENTH), judged again there; this step barred
            val loud = at.filter { it.clipped }.map { it.rms }.sorted().let { it[it.size / 2] }
            var fit = current + Math.round((AutoGain.FIT_DBFS - loud) * 10).toInt()
            if (loud >= AutoGain.COMPRESSED_DBFS) fit = minOf(fit, current - COMPRESSED_DROP_TENTH)
            val g = minOf(sorted[i - 1], sorted.lastOrNull { it <= fit } ?: sorted.first())
            for (s in sorted) if (s in (g + 1)..current) bar(s, now)
            since = now
            return g
        }
        if (quiet > rules.floorMaxDbfs + FLOOR_HYST_DB && i > 0 && now - since >= LOUD_MS) {
            // the band itself is too loud here (a signal on most of the time): barred as well, so
            // the way up does not take it back half a minute later
            bar(current, now)
            since = now
            return sorted[i - 1]
        }
        val lastClip = at.lastOrNull { it.clipped }?.t
        val calm = lastClip == null || now - lastClip >= QUIET_UP_MS
        if (jumpDue && quiet < rules.floorMaxDbfs - FAR_BELOW_DB && calm && clippedMs <= budgetMs / 2 && now - since >= QUIET_UP_MS) {
            // far under the ceiling (after acquisition, or the bursts that held it are gone): up in
            // one jump to a little under it, not above a barred step
            // and the loud readings seen here (all but the budget's share of them) stay under clipping
            val loud = levels[(levels.size * rules.clipBudget).toInt()]
            val target = current + Math.round(minOf(rules.floorMaxDbfs - JUMP_UNDER_DB - quiet, CLIP_ONSET_DBFS - loud) * 10).toInt()
            val bar = sorted.firstOrNull { it > current && isBarred(it, now) } ?: Int.MAX_VALUE
            val g = sorted.lastOrNull { it <= target && it < bar } ?: current
            jumpDue = false
            if (g > current) {
                since = now
                return g
            }
        }
        if (i + 1 < sorted.size && now - since >= rules.upAfterMs && clippedMs <= budgetMs / 2) {
            val next = sorted[i + 1]
            val room = quiet + (next - current) / 10.0 <= rules.floorMaxDbfs
            if (!isBarred(next, now) && calm && room) {
                since = now
                return next
            }
        }
        return null
    }
}
