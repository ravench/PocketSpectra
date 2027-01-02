// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.rtty.OliviaDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Number of tones and bandwidth in Hz, written "8/250" as radio amateurs do. */
data class OliviaKind(val tones: Int, val bandwidth: Int) {
    val label: String get() = "$tones/$bandwidth"
}

/** What the Olivia decoder listens for: [freq] is the middle of the signal. */
data class OliviaSettings(val freq: Long = 14_072_900, val kind: OliviaKind = OliviaKind(8, 250), val contestia: Boolean = false)

/** A usual frequency (middle of the signal) and the kind used there. */
data class OliviaBand(val band: String, val freq: Long, val kind: OliviaKind)

object OliviaBands {
    /** The kinds in use; 2000 Hz is wider than what the receiver of the text modes passes. */
    val KINDS = listOf(
        OliviaKind(4, 125), OliviaKind(8, 125), OliviaKind(16, 125),
        OliviaKind(4, 250), OliviaKind(8, 250), OliviaKind(16, 250),
        OliviaKind(4, 500), OliviaKind(8, 500), OliviaKind(16, 500), OliviaKind(32, 500),
        OliviaKind(4, 1000), OliviaKind(8, 1000), OliviaKind(16, 1000), OliviaKind(32, 1000), OliviaKind(64, 1000),
    )

    /** Calling frequencies (8/250) and the usual one for 32/1000 on 20 m, from the table at g7vrd.co.uk/olivia. */
    val HAM = listOf(
        OliviaBand("160 m", 1_826_900, OliviaKind(8, 250)),
        OliviaBand("80 m", 3_572_900, OliviaKind(8, 250)),
        OliviaBand("40 m", 7_072_900, OliviaKind(8, 250)),
        OliviaBand("30 m", 10_142_900, OliviaKind(8, 250)),
        OliviaBand("20 m", 14_072_900, OliviaKind(8, 250)),
        OliviaBand("20 m · 32/1000", 14_106_500, OliviaKind(32, 1000)),
        OliviaBand("17 m", 18_102_900, OliviaKind(8, 250)),
        OliviaBand("15 m", 21_072_900, OliviaKind(8, 250)),
        OliviaBand("12 m", 24_922_900, OliviaKind(8, 250)),
        OliviaBand("10 m", 28_122_900, OliviaKind(8, 250)),
    )

    /** The usual frequency within 1 kHz of this one, or null. */
    fun bandAt(freq: Long): OliviaBand? = HAM.firstOrNull { kotlin.math.abs(freq - it.freq) <= 1_000 }

    /** Kind from its label, or the default one. */
    fun kindOf(label: String?): OliviaKind = KINDS.firstOrNull { it.label == label } ?: OliviaSettings().kind
}

/** Tuning display: spectrum around the signal (dB over its median), offset found, decoder state. */
class OliviaTuning(
    val spectrum: FloatArray = FloatArray(0),
    val offsetHz: Double = 0.0,
    val quality: Float = 0f,
    val open: Boolean = false,
)

/** Olivia and Contestia reception with [OliviaDecoder]. */
class OliviaRunner(scope: CoroutineScope) : TextRunner<OliviaDecoder>(scope) {
    private val _tuning = MutableStateFlow(OliviaTuning())
    val tuning: StateFlow<OliviaTuning> = _tuning

    fun start(s: OliviaSettings) = run { OliviaDecoder(RATE.toDouble()).also { it.set(s) } }

    /** New settings for the running decoder: it searches the signal afresh. */
    fun configure(s: OliviaSettings) = change { it.set(s) }

    private fun OliviaDecoder.set(s: OliviaSettings) = configure(s.kind.tones, s.kind.bandwidth.toDouble(), s.contestia)

    override fun show(d: OliviaDecoder) {
        _tuning.value = OliviaTuning(spectrumOf(d), d.signalHz(), d.quality(), d.open())
    }

    override fun showIdle() {
        _tuning.value = OliviaTuning()
    }
}
