// SPDX-License-Identifier: GPL-3.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.i18n.tr
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the BPSK telemetry decoder listens for: the downlink [freq] and its symbol rate [baud]. */
data class SatTlmSettings(val freq: Long = 145_935_000, val baud: Int = 1200) {
    companion object {
        val BAUDS = listOf(1200, 2400, 4800, 9600)
    }
}

/** A satellite's BPSK downlink offered on the screen. */
data class SatTlmPreset(val name: String, val freq: Long, val baud: Int)

/** Downlinks of the SatNOGS DB (CC BY-SA 4.0) that its network received in December 2026. */
val SAT_TLM_PRESETS = listOf(
    SatTlmPreset("FUNcube-1 (AO-73)", 145_935_000, 1200),
    SatTlmPreset("JY1SAT (JO-97)", 145_840_000, 1200),
    SatTlmPreset("TEVEL2", 436_400_000, 9600),
    SatTlmPreset("ITASAT-1", 145_860_000, 1200),
    SatTlmPreset("JINJUSAT-1B", 435_185_000, 9600),
    SatTlmPreset("CRIMSON-1", 437_117_500, 2400),
)

/** One value of a satellite's telemetry, as shown. */
data class TlmValue(val label: String, val value: String)

/**
 * A 256 byte frame of the FUNcube family: one byte with the satellite and the kind of frame (a second one
 * for the later satellites), 55 bytes measured now, 200 bytes of payload. The layouts and the conversions
 * are those of AMSAT-UK (FUNcube-1 downlink data and telemetry equations) and of gr-satellites
 * (telemetry/funcube.py, D. Estevez EA4GPZ, GPL-3.0-or-later).
 */
class FuncubeFrame(val satellite: String, val kind: String, val values: List<TlmValue>, val message: String?, val sequence: Int?) {
    companion object {
        const val BYTES = 256
        private const val PAYLOAD = 56

        /** Null when [f] is no such frame. */
        fun parse(f: ByteArray): FuncubeFrame? {
            if (f.size != BYTES) return null
            val head = f[0].toInt() and 0xFF
            val sat = head shr 6
            val type = head and 0x3F
            val ext = if (sat == 3) f[1].toInt() and 0xFF else -1
            val name = when {
                sat == 0 -> "FUNcube EM"
                sat == 1 -> "FUNcube-2 (UKube-1)"
                sat == 2 -> "FUNcube-1 (AO-73)"
                ext == 0x08 -> "Nayif-1 (EO-88)"
                ext == 0x10 -> "JY1SAT (JO-97)"
                else -> tr("FUNcube-Satellit {0}", "%02X".format(java.util.Locale.US, ext))
            }
            // frames of a cycle: whole orbit data, then high resolution data and messages by turns
            val high = if (sat == 3) type in 12..16 else type == 12 || type == 16 || type == 20
            val kind = when {
                type < 12 -> tr("Umlaufdaten {0}/12", type + 1)
                high -> tr("Messreihe")
                type < 24 -> tr("Nachricht")
                else -> tr("Rahmen {0}", type)
            }
            val message = if (type in 12..23 && !high) text(f, PAYLOAD) else null
            val b = Bits(f, 8)
            val known = when {
                sat == 0 || sat == 2 -> funcube1(b)
                ext == 0x08 -> { b.skip(8); nayif1(b) }
                // its other fields are not published, and all zero in the frames of December 2026
                ext == 0x10 -> { b.skip(8 + 384); b.take(24).let { listOf(TlmValue(tr("Zähler"), "$it")) to it } }
                else -> emptyList<TlmValue>() to null
            }
            return FuncubeFrame(name, kind, known.first, message, known.second)
        }

        /** Text up to the first zero byte; null when there is none. */
        private fun text(f: ByteArray, from: Int): String? {
            var end = from
            while (end < f.size && f[end].toInt() != 0) end++
            return Ax25Frame.safeText(f.copyOfRange(from, end)).trim().ifEmpty { null }
        }

        private fun num(v: Double, unit: String, digits: Int = 0) = String.format(app.pocketspectra.i18n.I18n.locale, "%.${digits}f %s", v, unit)

        private fun funcube1(b: Bits): Pair<List<TlmValue>, Int?> {
            val out = ArrayList<TlmValue>()
            val solar = IntArray(3) { b.take(16) }
            val current = b.take(16)
            val battery = b.take(16)
            val system = b.take(16)
            val reboots = b.take(16)
            b.skip(16 + 24)                     // software errors, boost converter temperatures
            val batteryTemp = b.take(8).toByte().toInt()
            b.skip(32)                          // latch-ups, reset cause, tracking mode
            out += TlmValue(tr("Akku"), num(battery / 1000.0, "V", 2) + " · " + num(batteryTemp.toDouble(), "°C"))
            out += TlmValue(tr("Solarspannung"), solar.joinToString(" · ") { String.format(app.pocketspectra.i18n.I18n.locale, "%.2f", it / 1000.0) } + " V")
            out += TlmValue(tr("Solarstrom"), "$current mA")
            out += TlmValue(tr("Verbrauch"), "$system mA")
            b.skip(30)                          // sun sensors
            panels(b, out)
            b.skip(30)                          // 3.3 V and 5 V rails
            radio(b, out)
            b.skip(20)                          // antennas
            return out.apply { add(TlmValue(tr("Neustarts"), "$reboots")) } to software(b, out)
        }

        private fun nayif1(b: Bits): Pair<List<TlmValue>, Int?> {
            val out = ArrayList<TlmValue>()
            val solar = IntArray(3) { b.take(14) }
            val battery = b.take(14)
            b.skip(30)                          // current of each panel
            val current = b.take(10)
            val system = b.take(10)
            val reboots = b.take(8)
            b.skip(24)
            val batteryTemp = b.take(8).toByte().toInt()
            b.skip(24)
            out += TlmValue(tr("Akku"), num(battery / 1000.0, "V", 2) + " · " + num(batteryTemp.toDouble(), "°C"))
            out += TlmValue(tr("Solarspannung"), solar.joinToString(" · ") { String.format(app.pocketspectra.i18n.I18n.locale, "%.2f", it / 1000.0) } + " V")
            out += TlmValue(tr("Solarstrom"), "$current mA")
            out += TlmValue(tr("Verbrauch"), "$system mA")
            b.skip(14 + 100)                    // magnetorquers, attitude board
            radio(b, out)
            b.skip(20)
            return out.apply { add(TlmValue(tr("Neustarts"), "$reboots")) } to software(b, out)
        }

        private fun panels(b: Bits, out: MutableList<TlmValue>) {
            val t = listOf(158.239 to 0.2073, 159.227 to 0.2083, 158.656 to 0.2076, 159.045 to 0.2087).map { (a, k) -> (a - k * b.take(10)).roundToInt() }
            out += TlmValue(tr("Außenflächen"), t.joinToString(" · ") + " °C")
        }

        private fun radio(b: Bits, out: MutableList<TlmValue>) {
            b.skip(16)                          // receiver: Doppler and level, no scale known
            out += TlmValue(tr("Sendertemperatur"), num(193.672 - 0.857 * b.take(8), "°C"))
            b.skip(24)
            val back = 5e-3 * b.take(8).toDouble().pow(2.0629)
            val forward = 5e-3 * b.take(8).toDouble().pow(2.0629)
            b.skip(16)
            out += TlmValue(tr("Sendeleistung"), num(forward, "mW") + " · " + tr("Rücklauf {0}", num(back, "mW")))
        }

        /** Frame counter and state; returns the counter. */
        private fun software(b: Bits, out: MutableList<TlmValue>): Int {
            val seq = b.take(24)
            b.skip(12 + 7)                      // DTMF commands, valid flags
            val eclipse = b.take(1) == 1
            val safe = b.take(1) == 1
            out += TlmValue(tr("Zustand"), listOfNotNull(if (eclipse) tr("im Erdschatten") else tr("in der Sonne"), if (safe) tr("Sicherheitsmodus") else null).joinToString(" · "))
            out += TlmValue(tr("Zähler"), "$seq")
            return seq
        }

        /** Bits of [f] from the top one of each byte, starting [pos] bits in. */
        private class Bits(private val f: ByteArray, private var pos: Int) {
            fun take(n: Int): Int {
                var v = 0
                repeat(n) { v = v shl 1 or (f[pos shr 3].toInt() shr (7 - (pos and 7)) and 1); pos++ }
                return v
            }
            fun skip(n: Int) { pos += n }
        }
    }
}

/** A telemetry frame heard: of the FUNcube family ([funcube], AO-40 FEC) or AX.25 ([ax25]). */
class SatTlmFrame(val id: Long, val time: Long, val baud: Int, val errors: Int, val data: ByteArray) {
    var funcube: FuncubeFrame? = null
        private set
    var ax25: Ax25Frame? = null
        private set

    val title: String get() = funcube?.satellite ?: ax25?.let { "${it.source} > ${it.dest}" } ?: "FEC"

    /** The bytes as hex digits in groups of four. */
    val hex: String get() = data.toList().chunked(2).joinToString(" ") { p -> p.joinToString("") { "%02X".format(java.util.Locale.US, it) } }

    /** One line for reports and the command line. */
    override fun toString(): String = funcube?.let { f ->
        "${f.satellite} · ${f.kind}" + f.values.joinToString("") { " · ${it.label} ${it.value}" } + (f.message?.let { " · $it" } ?: "")
    } ?: ax25?.let { "${it.source}>${it.dest}: ${it.text}" } ?: hex

    companion object {
        /** A line of the engine: "F errors hex" or "A 0 hex"; null when malformed. */
        fun parse(line: String, baud: Int, time: Long, id: Long): SatTlmFrame? {
            val p = line.trim().split(' ')
            if (p.size != 3 || p[2].length % 2 != 0) return null
            val errors = p[1].toIntOrNull() ?: return null
            val bytes = ByteArray(p[2].length / 2)
            for (i in bytes.indices) bytes[i] = (p[2].substring(2 * i, 2 * i + 2).toIntOrNull(16) ?: return null).toByte()
            val f = SatTlmFrame(id, time, baud, errors, bytes)
            when (p[0]) {
                "F" -> f.funcube = FuncubeFrame.parse(bytes)
                "A" -> f.ax25 = Ax25Frame.parse(bytes, baud, time, id) ?: return null
                else -> return null
            }
            return f
        }
    }
}

/** How the signal looks to the decoder: [quality] 0..1, [offsetHz] from the tuned frequency. */
data class SatTlmState(val quality: Float = 0f, val offsetHz: Int = 0) {
    val signal: Boolean get() = quality > 0.3f
}

/** Collects what the engine's BPSK decoder reads. The frames stay in memory only. */
class SatTlmRunner(private val scope: CoroutineScope) {
    private val _frames = MutableStateFlow<List<SatTlmFrame>>(emptyList())
    /** The frames heard, newest first (at most 300). */
    val frames: StateFlow<List<SatTlmFrame>> = _frames
    private val _state = MutableStateFlow(SatTlmState())
    val state: StateFlow<SatTlmState> = _state
    private var job: Job? = null
    private var baud = 1200
    private var nextId = 0L

    fun start(baud: Int) {
        stop()
        this.baud = baud
        Engine.setBpskDecoder(baud)
        job = scope.launch {
            while (isActive) {
                pollRound("SATTLM") {
                    Engine.bpskPoll().lineSequence().filter { it.isNotBlank() }.forEach { handle(it) }
                    Engine.bpskState().let { if (it.size == 2 && it.all { v -> v.isFinite() }) _state.value = SatTlmState(it[0], it[1].roundToInt()) }
                }
                delay(300)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        if (Engine.loaded) Engine.setBpskDecoder(0)
        _state.value = SatTlmState()
    }

    fun clear() { _frames.value = emptyList() }

    @Synchronized
    internal fun handle(line: String, time: Long = System.currentTimeMillis()) {
        val f = SatTlmFrame.parse(line, baud, time, ++nextId) ?: return
        _frames.value = (listOf(f) + _frames.value).take(300)
    }
}
