// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

enum class DvbsPhase { SEARCH, FOUND, LOCKED }

/** State of the DVB-S/S2 receiver (DvbsRx::state). Offsets are measured from the stick's centre. */
data class DvbsStats(
    val phase: DvbsPhase = DvbsPhase.SEARCH,
    /** 0: not known yet, 1: DVB-S, 2: DVB-S2 */
    val standard: Int = 0,
    /** "8PSK 3/4" */
    val mode: String = "",
    val shortFrames: Boolean = false,
    val pilots: Boolean = false,
    val inverted: Boolean = false,
    /** percent, 0: not known yet */
    val rolloff: Int = 0,
    val symbolRate: Int = 0,
    val offsetHz: Int = 0,
    val clockPpm: Float = 0f,
    val merDb: Float = 0f,
    /** how much of the MER the mode does not need */
    val marginDb: Float = 0f,
    val ber: Float = 0f,
    val iterations: Float = 0f,
    val frames: Long = 0,
    val badFrames: Long = 0,
    val corrected: Long = 0,
    val packets: Long = 0,
    /** symbols the phone was too slow for */
    val dropped: Long = 0,
    /** 0: not known yet, 1: transport stream, 2: other data (no television) */
    val kind: Int = 0,
    val inputStream: Int = -1,
    val bitrate: Int = 0,
) {
    val locked: Boolean get() = phase == DvbsPhase.LOCKED
}

/**
 * The receiver's setting. [freq] is the frequency on the air, [loHz] the oscillator of a converter (LNB)
 * in front of the stick (0: none), [symbolRate] 0: found by the app, [rangeHz] how far around the
 * frequency a signal is looked for.
 */
data class DvbsSettings(val freq: Long = QO100_BEACON, val loHz: Long = 9_750_000_000, val symbolRate: Int = 0, val rangeHz: Int = 250_000) {
    /** what the stick is tuned to */
    val ifHz: Long get() = abs(freq - loHz)
    /** oscillator above the signal: the band is mirrored */
    val mirrored: Boolean get() = loHz > freq

    /**
     * The input rate. The signal takes 1.2 to 1.35 times its symbol rate, automatic up to 60 % of the
     * input. Below 6 MS/s a HackRF's samples are filtered down (hackrf_util.h), 84 % of the band is
     * flat; from there on nearly all of it. An RTL stick ends at 2.8 MS/s.
     */
    fun inputRate(wide: Boolean): Int = when {
        !wide -> if (symbolRate <= 1_600_000) 2_400_000 else 2_800_000
        symbolRate == 0 -> 5_000_000
        symbolRate <= 1_500_000 -> 2_400_000
        else -> NARROW_RATES.firstOrNull { 0.84 * it >= 1.35 * symbolRate } ?: WIDE_RATES.firstOrNull { it >= 1.45 * symbolRate } ?: WIDE_RATES.last()
    }

    /** The stick is tuned this far below the signal, where the band has room for it: off the stick's own line in the middle. */
    fun offset(wide: Boolean): Int {
        val rate = inputRate(wide)
        val need = 0.7 * (if (symbolRate > 0) symbolRate.toDouble() else 0.2 * rate)
        return if (2 * need + 50_000 < 0.42 * rate) (need + 50_000).toInt() else 0
    }

    companion object {
        private val NARROW_RATES = listOf(4_000_000, 5_000_000)
        private val WIDE_RATES = listOf(6_000_000, 8_000_000, 10_000_000, 12_500_000, 16_000_000, 20_000_000)

        /** Beacon of the wideband transponder of QO-100 (Es'hail-2) */
        const val QO100_BEACON = 10_491_500_000L
        const val MAX_HZ = 50_000_000_000L
        val LO = listOf(0L, 9_750_000_000, 10_600_000_000, 10_750_000_000)
        val SYMBOL_RATES = listOf(0, 33_000, 66_000, 125_000, 250_000, 333_000, 500_000, 1_000_000, 1_500_000, 2_000_000, 4_000_000)
        val RANGES = listOf(50_000, 100_000, 250_000, 500_000, 1_000_000)
        const val MIN_RATE = 20_000
        const val MAX_RATE = 13_000_000
    }
}

/** Polls the DVB-S/S2 receiver of the engine (mode DVBS); picture and sound: [TsRunner]. */
class DvbsRunner(private val scope: CoroutineScope) {
    private val _stats = MutableStateFlow(DvbsStats())
    val stats: StateFlow<DvbsStats> = _stats
    private val _points = MutableStateFlow(FloatArray(0))
    /** Symbols after the carrier recovery, x and y in turn. */
    val points: StateFlow<FloatArray> = _points
    private var job: Job? = null

    fun start() {
        stop()
        _stats.value = DvbsStats()
        _points.value = FloatArray(0)
        job = scope.launch {
            while (isActive) {
                pollRound("DVBS") {
                    handle(String(Engine.dvbsPoll(), Charsets.ISO_8859_1))
                    if (_points.subscriptionCount.value > 0) _points.value = Engine.dvbsPoints()
                }
                delay(300)
            }
        }
    }

    /** Stops polling; the last state stays on the screen. */
    fun stop() {
        job?.cancel()
        job = null
    }

    internal fun handle(raw: String) {
        val f = raw.split('\u001f')
        if (f.size < 22) return
        fun i(k: Int) = f[k].toIntOrNull() ?: 0
        fun l(k: Int) = f[k].toLongOrNull() ?: 0L
        fun x(k: Int) = f[k].toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
        _stats.value = DvbsStats(
            phase = DvbsPhase.entries.getOrElse(i(0)) { DvbsPhase.SEARCH }, standard = i(1), mode = f[2], shortFrames = f[3] == "1", pilots = f[4] == "1",
            inverted = f[5] == "1", rolloff = i(6), symbolRate = i(7), offsetHz = i(8), clockPpm = x(9), merDb = x(10), marginDb = x(11), ber = x(12), iterations = x(13),
            frames = l(14), badFrames = l(15), corrected = l(16), packets = l(17), dropped = l(18), kind = i(19), inputStream = f[20].toIntOrNull() ?: -1, bitrate = i(21),
        )
    }
}
