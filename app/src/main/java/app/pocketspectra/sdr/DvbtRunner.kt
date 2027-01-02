// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** State of the DVB-T receiver (DvbtRx::state). */
data class DvbtStats(
    /** 0 searching, 1 signal found, 2 its parameters read, 3 television stream without errors */
    val stage: Int = 0,
    /** 2048 or 8192 */
    val fft: Int = 0,
    /** guard interval, one in … */
    val guard: Int = 0,
    val bits: Int = 0,
    /** 0: none, else alpha of a signal with two streams */
    val hierarchy: Int = 0,
    val rateHigh: Int = 0,
    val rateLow: Int = 0,
    /** of the transmitter, -1: not sent */
    val cell: Int = -1,
    val snrDb: Float = 0f,
    val offsetHz: Int = 0,
    val clockPpm: Float = 0f,
    val echoUs: Float = 0f,
    val packets: Long = 0,
    val bad: Long = 0,
    val corrected: Long = 0,
    /** symbols the phone was too slow for */
    val dropped: Long = 0,
) {
    val locked: Boolean get() = stage == 3
    /** "64QAM 2/3" */
    val mode: String get() = when (bits) { 2 -> "QPSK "; 4 -> "16QAM "; 6 -> "64QAM "; else -> "" } + if (hierarchy > 0) "${RATES.getOrElse(rateHigh) { "?" }} + ${RATES.getOrElse(rateLow) { "?" }}" else RATES.getOrElse(rateHigh) { "?" }

    companion object { private val RATES = listOf("1/2", "2/3", "3/4", "5/6", "7/8") }
}

/** The receiver's setting: [freq] is the middle of the channel, [low] the second stream of a signal that carries two. */
data class DvbtSettings(val freq: Long = 474_000_000, val widthHz: Int = 8_000_000, val low: Boolean = false) {
    /** Input rate: at least 8/7 of the channel's width, with room beside it so that a strong neighbour does not fold into it. */
    val inputRate: Int get() = when {
        widthHz <= STICK_WIDTH -> 2_400_000
        widthHz <= 5_000_000 -> 7_000_000
        widthHz <= 6_000_000 -> 8_000_000
        widthHz <= 7_000_000 -> 9_000_000
        else -> 10_000_000
    }

    /** Narrow channels are received this far above the stick's centre, off its own line there. */
    val offset: Int get() = if (widthHz <= 500_000) widthHz / 2 + 62_500 else 0

    /** Number of the UHF channel, null: not on one */
    val channel: Int? get() = if (widthHz == 8_000_000 && freq in 474_000_000L..858_000_000L && (freq - 474_000_000L) % 8_000_000L == 0L) 21 + ((freq - 474_000_000L) / 8_000_000L).toInt() else null

    companion object {
        /** the widest an RTL stick receives */
        const val STICK_WIDTH = 2_000_000
        val WIDTHS = listOf(8_000_000, 7_000_000, 6_000_000, 5_000_000, 2_000_000, 1_000_000, 500_000, 333_000, 250_000, 150_000)
        fun channelHz(c: Int): Long = 474_000_000L + (c - 21) * 8_000_000L
    }
}

/** Polls the DVB-T receiver of the engine (mode DVBT); picture and sound: [TsRunner]. */
class DvbtRunner(private val scope: CoroutineScope) {
    private val _stats = MutableStateFlow(DvbtStats())
    val stats: StateFlow<DvbtStats> = _stats
    private var job: Job? = null

    fun start() {
        stop()
        _stats.value = DvbtStats()
        job = scope.launch {
            while (isActive) {
                pollRound("DVBT") { handle(String(Engine.dvbtPoll(), Charsets.ISO_8859_1)) }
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
        if (f.size < 16) return
        fun i(k: Int) = f[k].toIntOrNull() ?: 0
        fun l(k: Int) = f[k].toLongOrNull() ?: 0L
        fun x(k: Int) = f[k].toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
        _stats.value = DvbtStats(
            stage = i(0), fft = i(1), guard = i(2), bits = i(3), hierarchy = i(4), rateHigh = i(5), rateLow = i(6), cell = f[7].toIntOrNull() ?: -1,
            snrDb = x(8), offsetHz = x(9).toInt(), clockPpm = x(10), echoUs = x(11), packets = l(12), bad = l(13), corrected = l(14), dropped = l(15),
        )
    }
}
