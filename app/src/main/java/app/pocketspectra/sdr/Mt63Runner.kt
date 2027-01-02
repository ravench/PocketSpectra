// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.rtty.Mt63Decoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the MT63 decoder listens for: [freq] is the middle of the signal, [bandwidth] 500, 1000 or 2000 Hz. */
data class Mt63Settings(val freq: Long = 14_110_000, val bandwidth: Int = 1000, val longInterleave: Boolean = true)

/** A usual frequency (middle of the signal). */
data class Mt63Band(val band: String, val freq: Long)

object Mt63Bands {
    val BANDWIDTHS = listOf(500, 1000, 2000)

    /**
     * Where MT63 is met: 1 kHz above the usual dial frequencies, the middle of a signal 1000 Hz wide. On 30 m the
     * middle of the stretch in www.qsl.net/ew2ww/infoham/digi_en.html, as FT8 fills the older frequency.
     */
    val HAM = listOf(
        Mt63Band("80 m", 3_591_000),
        Mt63Band("40 m", 7_038_000),
        Mt63Band("30 m", 10_143_500),
        Mt63Band("20 m", 14_110_000),
    )

    /** The usual frequency within 1 kHz of this one, or null. */
    fun bandAt(freq: Long): Mt63Band? = HAM.firstOrNull { kotlin.math.abs(freq - it.freq) <= 1_000 }

    /** The receiver runs in USB this far below the middle of the signal, so that all of 2000 Hz fits. */
    const val AUDIO_CENTER = Mt63Decoder.AUDIO_CENTER.toLong()

    /** Filter of the receiver: 100-2800 Hz, 2000 Hz with room for the search. */
    const val FILTER = 2_700

    fun dialHz(center: Long): Long = center - AUDIO_CENTER
}

/** Tuning display: spectrum around the signal (dB over the noise), offset found, decoder state. */
class Mt63Tuning(
    val spectrum: FloatArray = FloatArray(0),
    val offsetHz: Double = 0.0,
    val quality: Float = 0f,
    val open: Boolean = false,
)

/** MT63 reception with [Mt63Decoder]. */
class Mt63Runner(scope: CoroutineScope) : TextRunner<Mt63Decoder>(scope) {
    private val _tuning = MutableStateFlow(Mt63Tuning())
    val tuning: StateFlow<Mt63Tuning> = _tuning

    fun start(s: Mt63Settings) = run { Mt63Decoder(RATE.toDouble()).also { it.configure(s.bandwidth, s.longInterleave) } }

    /** New settings for the running decoder: it searches the signal afresh. */
    fun configure(s: Mt63Settings) = change { it.configure(s.bandwidth, s.longInterleave) }

    override fun show(d: Mt63Decoder) {
        _tuning.value = Mt63Tuning(spectrumOf(d), d.signalHz(), d.quality(), d.open())
    }

    override fun showIdle() {
        _tuning.value = Mt63Tuning()
    }
}
