// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.rtty.DominoDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the DominoEX and Thor decoder listens for: [freq] is the middle of the signal, [mode] kind and speed. */
data class DominoSettings(val freq: Long = 14_073_500, val mode: DominoDecoder.Mode = DominoDecoder.Mode.DOMINO_11)

/** A usual frequency (middle of the signal). */
data class DominoBand(val band: String, val freq: Long)

object DominoBands {
    /**
     * The middle of the usual stretches (3 kHz) for DominoEX and Thor, from the table at
     * www.qsl.net/ew2ww/infoham/digi_en.html (IARU Region 1).
     * On 20 m and 15 m FT8 fills the stretch from its first kHz on, so there the free kHz below is taken.
     */
    val HAM = listOf(
        DominoBand("160 m", 1_841_500),
        DominoBand("80 m", 3_584_500),
        DominoBand("40 m", 7_044_500),
        DominoBand("30 m", 10_143_500),
        DominoBand("20 m", 14_073_500),
        DominoBand("17 m", 18_101_500),
        DominoBand("15 m", 21_073_500),
        DominoBand("12 m", 24_923_500),
        DominoBand("10 m", 28_124_500),
    )

    /** The band whose usual stretch holds this frequency, or null. */
    fun bandAt(freq: Long): DominoBand? = HAM.firstOrNull { kotlin.math.abs(freq - it.freq) <= 1_500 }

    fun name(f: DominoDecoder.Family): String = when (f) {
        DominoDecoder.Family.DOMINO -> "DominoEX"
        DominoDecoder.Family.DOMINO_FEC -> "DominoEX FEC"
        DominoDecoder.Family.THOR -> "Thor"
    }

    /** The speeds of a kind. */
    fun speeds(f: DominoDecoder.Family): List<DominoDecoder.Mode> = DominoDecoder.Mode.entries.filter { it.family == f }

    /** The speed of [m] in another kind; where there is none, the usual one. */
    fun inFamily(f: DominoDecoder.Family, m: DominoDecoder.Mode): DominoDecoder.Mode =
        speeds(f).let { all -> all.firstOrNull { it.speed == m.speed } ?: all.first { it.speed == "11" } }

    /** Mode from its stored name, or the default one. */
    fun modeOf(name: String?): DominoDecoder.Mode = DominoDecoder.Mode.entries.firstOrNull { it.name == name } ?: DominoSettings().mode
}

/** Tuning display: spectrum around the signal (dB over its median), offset found, decoder state, text of the second alphabet. */
class DominoTuning(
    val spectrum: FloatArray = FloatArray(0),
    val offsetHz: Double = 0.0,
    val quality: Float = 0f,
    val open: Boolean = false,
    val second: String = "",
)

/** DominoEX and Thor reception with [DominoDecoder]. */
class DominoRunner(scope: CoroutineScope) : TextRunner<DominoDecoder>(scope) {
    private val _tuning = MutableStateFlow(DominoTuning())
    val tuning: StateFlow<DominoTuning> = _tuning

    fun start(s: DominoSettings) = run { DominoDecoder(RATE.toDouble()).also { it.configure(s.mode) } }

    /** New settings for the running decoder: it searches the signal afresh. */
    fun configure(s: DominoSettings) = change { it.configure(s.mode) }

    override fun show(d: DominoDecoder) {
        _tuning.value = DominoTuning(spectrumOf(d), d.signalHz(), d.quality(), d.open(), d.second())
    }

    override fun showIdle() {
        _tuning.value = DominoTuning()
    }
}
