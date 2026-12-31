// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.Demod
import kotlin.math.abs

/*
 * «Frei», the channel search without a raster (SCANNER.md step 5): instead of measuring raster
 * positions in the display spectrum, the range is swept in gap-free stick windows
 * ([planSearchWindows]), each looked at once with the searches' spectrum, and every signal of the
 * mode's width ([findSignals]) becomes a candidate at its own centre. The candidates go through the
 * same listen / check / skip code of [Scanner] as the raster channels.
 */

/**
 * What «Frei» searches: [fromHz]..[toHz] for signals [profile] calls candidates (its raster is not
 * used), listened to with [bandwidth]. [ppm]: the stick's correction (its own lines, [stickLines]).
 * [look] retunes nothing: the scanner has moved the stick to the centre it is given; it returns the
 * searches' spectrum (mean, max in dB, DC in the middle) over the dwell, or null if the window
 * could not be measured.
 */
class FreeRange(
    val fromHz: Long,
    val toHz: Long,
    val profile: SearchProfile,
    val bandwidth: Int,
    val ppm: Int = 0,
    val look: suspend (centerHz: Long, dwellMs: Int) -> Pair<FloatArray, FloatArray>?,
)

/**
 * Two candidates of «Frei» within this are the same signal for the skip rule, a lock-out and
 * the listened-to channel: a steady signal's centre moves by a few hundred Hz from look to look.
 */
const val FREE_SAME_HZ = 1_000L

/**
 * A candidate this close to a hit already in the list is that hit: it is checked under the hit's
 * frequency, so the list keeps one line per signal ([CARRIER_MERGE_HZ]: findSignals never reports
 * two signals closer than that).
 */
const val FREE_KNOWN_HZ = CARRIER_MERGE_HZ

/**
 * The candidates of one window of «Frei», in the order they are checked: the signals [profile]
 * calls candidates whose centre ([centerHz] + offset) lies in [fromHz]..[toHz] (with
 * [rangeToleranceHz] at the ends), one per [CARRIER_MERGE_HZ] (the stronger), as channels at their
 * measured centre to 100 Hz. A candidate within [FREE_KNOWN_HZ] of one of [known] (frequencies of
 * the hits so far) takes that frequency and goes first, being the likely one; the others follow,
 * strongest first. Each with its level over the noise floor (dB).
 */
internal fun freeCandidates(
    signals: List<FoundSignal>,
    centerHz: Long,
    profile: SearchProfile,
    fromHz: Long,
    toHz: Long,
    bandwidth: Int,
    known: List<Long> = emptyList(),
): List<Pair<ScanChannel, Float>> {
    val free = profile.copy(rasterHz = 0)
    // (the profile's raster only sets how far past the ends a centre may lie: half a channel)
    val all = windowCandidates(signals, centerHz, profile, fromHz, toHz).map { c ->
        val hit = known.filter { abs(it - c.hz) <= FREE_KNOWN_HZ }.minByOrNull { abs(it - c.hz) }
        Triple(hit != null, ScanChannel(hit ?: free.name(c.hz.toDouble()), Demod.NFM, bandwidth), c.levelDb)
    }
    // windowCandidates gives them strongest first; a stable sort keeps that inside both groups
    return all.sortedBy { !it.first }.map { it.second to it.third }.distinctBy { it.first.freq }
}

/** The key under which «Frei» remembers [freq] in [keys] (skips, lock-outs): one within [FREE_SAME_HZ], else [freq] itself. */
internal fun freeKey(keys: Collection<Long>, freq: Long): Long =
    keys.filter { abs(it - freq) <= FREE_SAME_HZ }.minByOrNull { abs(it - freq) } ?: freq

/** The decoder of [mode] for [Engine.voiceOffsetHz]. */
internal fun voiceDecoder(mode: VoiceMode): Int = when (mode) {
    VoiceMode.DMR -> 0
    VoiceMode.DPMR -> 1
    VoiceMode.NXDN48, VoiceMode.NXDN96 -> 2
    VoiceMode.DSTAR -> 3
    VoiceMode.YSF -> 4
    VoiceMode.M17 -> 5
    VoiceMode.P25 -> 6
    VoiceMode.TETRA -> 7
}

/**
 * How far beside a channel of «Frei» the signal is, from the decoder's frequency error at its
 * last sync ([offsetHz]), to 10 Hz; 0 when larger than [CARRIER_CORRECT_MAX_HZ] (the check found
 * something else) or not a number.
 */
internal fun freeOffsetHz(offsetHz: Float): Int =
    if (!offsetHz.isFinite() || abs(offsetHz) > CARRIER_CORRECT_MAX_HZ) 0 else Math.round(offsetHz / 10f) * 10
