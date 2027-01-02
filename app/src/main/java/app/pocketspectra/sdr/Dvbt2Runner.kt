// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One data stream of a DVB-T2 signal ("physical layer pipe"), with its own modulation and code rate. */
data class Dvbt2Plp(
    val id: Int,
    /** 0: common to several others, 1 and 2: data */
    val type: Int = 1,
    /** "256QAM", as the engine names it */
    val modulation: String = "",
    val rate: String = "",
    /** carries a transport stream */
    val ts: Boolean = true,
    val rotated: Boolean = false,
) {
    val mode: String get() = "$modulation $rate"
}

/** State of the DVB-T2 receiver (DvbT2Rx::state). */
data class Dvbt2Stats(
    /** 0 searching, 1 signal found, 2 its parameters read, 3 television stream without errors */
    val stage: Int = 0,
    /** 1024 to 32768 */
    val fft: Int = 0,
    /** guard interval, "19/256" */
    val guard: String = "",
    /** pilot pattern, 1 to 8 */
    val pilots: Int = 0,
    val extended: Boolean = false,
    val lite: Boolean = false,
    /** two transmitters with different signals on one channel: recognised, not received */
    val miso: Boolean = false,
    val cell: Int = 0,
    val network: Int = 0,
    val system: Int = 0,
    val snrDb: Float = 0f,
    val offsetHz: Int = 0,
    val clockPpm: Float = 0f,
    val echoUs: Float = 0f,
    val iterations: Float = 0f,
    val blocks: Long = 0,
    val bad: Long = 0,
    val packets: Long = 0,
    /** times the phone was too slow */
    val dropped: Long = 0,
    val bitrate: Int = 0,
    /** the one received, -1: none yet */
    val plp: Int = -1,
    val plps: List<Dvbt2Plp> = emptyList(),
) {
    val locked: Boolean get() = stage == 3
    /** "256QAM 2/3" */
    val mode: String get() = plps.firstOrNull { it.id == plp }?.mode.orEmpty()
    /** the streams that can be chosen */
    val choices: List<Dvbt2Plp> get() = plps.filter { it.ts && it.type != 0 }
    val name: String get() = if (lite) "T2-Lite" else "DVB-T2"
}

/** The receiver's setting: [freq] is the middle of the channel, [plp] the number of the stream wanted (-1: the first). */
data class Dvbt2Settings(val freq: Long = 474_000_000, val widthHz: Int = 8_000_000, val plp: Int = -1) {
    /** Input rate, as with DVB-T: room beside the channel so that a strong neighbour does not fold into it. */
    val inputRate: Int get() = DvbtSettings(freq, widthHz).inputRate

    /** Number of the UHF channel, null: not on one */
    val channel: Int? get() = DvbtSettings(freq, widthHz).channel

    companion object {
        /** the standard's; an RTL stick receives the last one */
        val WIDTHS = listOf(8_000_000, 7_000_000, 6_000_000, 5_000_000, 1_700_000)
    }
}

/** Polls the DVB-T2 receiver of the engine (mode DVBT2); picture and sound: [TsRunner]. */
class Dvbt2Runner(private val scope: CoroutineScope) {
    private val _stats = MutableStateFlow(Dvbt2Stats())
    val stats: StateFlow<Dvbt2Stats> = _stats
    private var job: Job? = null

    /** [keepStreams]: the same signal, another of its streams: the list stays until it is read again. */
    fun start(keepStreams: Boolean = false) {
        stop()
        _stats.value = Dvbt2Stats(plps = if (keepStreams) _stats.value.plps else emptyList())
        job = scope.launch {
            while (isActive) {
                pollRound("DVBT2") { handle(String(Engine.dvbt2Poll(), Charsets.ISO_8859_1)) }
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
        val plps = f[21].split(';').mapNotNull { p ->
            val q = p.split(':')
            if (q.size < 6) null else Dvbt2Plp(q[0].toIntOrNull() ?: return@mapNotNull null, q[1].toIntOrNull() ?: 1, q[2].replace("-", ""), q[3], q[4] == "1", q[5] == "1")
        }
        _stats.value = Dvbt2Stats(
            stage = i(0), fft = i(1), guard = f[2], pilots = i(3), extended = i(4) != 0, lite = i(5) != 0, miso = i(6) != 0, cell = i(7), network = i(8), system = i(9),
            snrDb = x(10), offsetHz = x(11).toInt(), clockPpm = x(12), echoUs = x(13), iterations = x(14), blocks = l(15), bad = l(16), packets = l(17), dropped = l(18),
            bitrate = x(19).toInt(), plp = f[20].toIntOrNull() ?: -1, plps = plps.ifEmpty { if (i(0) < 2) _stats.value.plps else plps },
        )
    }
}
