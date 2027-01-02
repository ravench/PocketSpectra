// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * FT8 (15 s time slots) and FT4 (7.5 s), both starting at the full minute UTC, WSPR (beacons, 2 minutes from
 * every even one), JS8, whose stations send in slots of 6, 10, 15 or 30 s (most of them 15 s), Q65, whose
 * slots have the length the stations agree on ([Q65Setup]), MSK144 (meteor scatter: stations take turns
 * every 15 s, a message comes whenever a meteor lets one through), and the slow modes for long and medium wave,
 * FST4 (contacts) and FST4W (beacons like WSPR), whose stations agree on one of several slot lengths ([periods], s;
 * [slotMs] is the one offered first). All slots count from midnight UTC. [id] is the engine's number of the mode.
 */
enum class Ft8Mode(val label: String, val slotMs: Long, val id: Int, val periods: List<Int> = emptyList()) {
    FT8("FT8", 15_000, 0),
    FT4("FT4", 7_500, 1),
    WSPR("WSPR", 120_000, 2),
    JS8("JS8", 15_000, 3),
    Q65("Q65", 30_000, 4),
    MSK144("MSK144", 15_000, 5),
    FST4("FST4", 60_000, 6, listOf(15, 30, 60, 120, 300, 900, 1800)),
    FST4W("FST4W", 120_000, 7, listOf(120, 300, 900, 1800));

    /** Length of a slot with the chosen period ([periodS], only for a mode that has several). */
    fun slotMs(periodS: Int): Long = if (periodS in periods) periodS * 1000L else slotMs

    /** Start (UTC ms) of the slot [nowMs] lies in. */
    fun slotStart(nowMs: Long, periodS: Int = 0): Long = nowMs - Math.floorMod(nowMs, slotMs(periodS))

    /** How far the slot of [nowMs] has run, 0..1. */
    fun slotProgress(nowMs: Long, periodS: Int = 0): Float = progress(nowMs, slotMs(periodS))

    companion object {
        /** The same for slots of [slotMs]. */
        fun progress(nowMs: Long, slotMs: Long): Float = Math.floorMod(nowMs, slotMs).toFloat() / slotMs
    }
}

/** Q65: length of the time slots in s and submode A to E, the spacing of the tones: "30A". */
data class Q65Setup(val period: Int = 30, val submode: Char = 'A') {
    val label get() = "$period$submode"
    val slotMs get() = period * 1000L
    /** For Engine.ft8Start. */
    val id get() = Ft8Mode.Q65.id + 16 * (submode - 'A') + 256 * period

    companion object {
        val PERIODS = listOf(15, 30, 60, 120)

        /** The submodes whose 65 tones fit into the audio of an SSB receiver; the ones in use are among them. */
        fun submodes(period: Int): CharRange = 'A'..when (period) { 15 -> 'C'; 30 -> 'D'; else -> 'E' }

        /** Another slot length with the submode kept as far as it goes. */
        fun of(period: Int, submode: Char) = Q65Setup(period, submode.coerceIn('A', submodes(period).last))

        fun parse(s: String): Q65Setup? {
            val period = s.dropLast(1).toIntOrNull()?.takeIf { it in PERIODS } ?: return null
            return if (s.last() in submodes(period)) Q65Setup(period, s.last()) else null
        }
    }
}

/** Dial frequencies (USB) of one amateur band, null: the mode has none there (Q65 and MSK144 only from 6 m up, FST4 and FST4W only up to 160 m). */
data class Ft8Band(
    val name: String, val ft8: Long?, val ft4: Long?, val wspr: Long? = null, val js8: Long? = null,
    val q65: Long? = null, val msk144: Long? = null, val fst4: Long? = null, val fst4w: Long? = null,
) {
    fun freq(mode: Ft8Mode): Long? = when (mode) {
        Ft8Mode.FT8 -> ft8
        Ft8Mode.FT4 -> ft4
        Ft8Mode.WSPR -> wspr
        Ft8Mode.JS8 -> js8
        Ft8Mode.Q65 -> q65
        Ft8Mode.MSK144 -> msk144
        Ft8Mode.FST4 -> fst4
        Ft8Mode.FST4W -> fst4w
    }
}

/**
 * Standard working frequencies 160 m to 6 m and 2 m, for FST4 and FST4W 2200 m to 160 m: the default frequency list of WSJT-X
 * (models/FrequencyList.cpp, FrequencyList_v2_101, entries for all IARU regions; of the two
 * FT8 frequencies on 6 m the general one). WSPR: the same list; its 200 Hz lie 1400 to 1600 Hz above.
 * JS8: the list of JS8Call 2.2.0 (FrequencyList.cpp). Q65: the list of WSJT-X, up to where the usual sticks receive.
 * MSK144: the same list, IARU region 1 (Europe, Africa).
 */
val FT8_BANDS = listOf(
    Ft8Band("2200 m", null, null, fst4 = 136_000, fst4w = 136_000),
    Ft8Band("630 m", null, null, 474_200, fst4 = 474_200, fst4w = 474_200),
    Ft8Band("160 m", 1_840_000, null, 1_836_600, 1_842_000, fst4 = 1_839_000, fst4w = 1_836_800),
    Ft8Band("80 m", 3_573_000, 3_575_000, 3_568_600, 3_578_000),
    Ft8Band("60 m", null, null, 5_364_700),
    Ft8Band("40 m", 7_074_000, 7_047_500, 7_038_600, 7_078_000),
    Ft8Band("30 m", 10_136_000, 10_140_000, 10_138_700, 10_130_000),
    Ft8Band("20 m", 14_074_000, 14_080_000, 14_095_600, 14_078_000),
    Ft8Band("17 m", 18_100_000, 18_104_000, 18_104_600, 18_104_000),
    Ft8Band("15 m", 21_074_000, 21_140_000, 21_094_600, 21_078_000),
    Ft8Band("12 m", 24_915_000, 24_919_000, 24_924_600, 24_922_000),
    Ft8Band("10 m", 28_074_000, 28_180_000, 28_124_600, 28_078_000),
    Ft8Band("6 m", 50_313_000, 50_318_000, 50_293_000, 50_318_000, q65 = 50_275_000, msk144 = 50_380_000),
    Ft8Band("4 m", null, null, msk144 = 70_230_000),
    Ft8Band("2 m", 144_174_000, 144_170_000, 144_489_000, 144_178_000, q65 = 144_116_000, msk144 = 144_360_000),
    Ft8Band("70 cm", null, null, q65 = 432_065_000, msk144 = 432_360_000),
    Ft8Band("23 cm", null, null, q65 = 1_296_065_000),
)

/**
 * One decoded message: [time] is the start of its slot, [freq] the audio frequency above the dial frequency.
 * [slots] (Q65): how many time slots were averaged for it. [ping] (MSK144):
 * [dt] is the time within the slot at which the meteor let the message through.
 */
data class Ft8Message(
    val time: Long,
    val snr: Int,
    val dt: Float,
    val freq: Int,
    val text: String,
    val call: String? = null,   // the sending station, when the message names it
    val grid: String? = null,   // its locator, when the message carries one
    val cq: Boolean = false,
    val distanceKm: Double? = null,
    val bearing: Int? = null,
    val speed: Js8Speed? = null,   // JS8 only
    val done: Boolean = true,      // JS8: the last part of the message is here
    val slots: Int = 1,
    val ping: Boolean = false,
) {
    /** The same for a message of JS8 while it grows. */
    val id: String get() = if (speed == null) toString() else "$speed/$time/$freq"
}

/** A station heard in this session. */
data class Ft8Station(
    val call: String,
    val grid: String? = null,
    val lastHeard: Long = 0,
    val bestSnr: Int = 0,
    val count: Int = 0,
    val distanceKm: Double? = null,
    val bearing: Int? = null,
)

/** Maidenhead locators ("JN48", "JN48PT"). */
object Maidenhead {
    /** Centre of the 4 or 6 character square as latitude and longitude, null if it is no locator. */
    fun toLatLon(grid: String): Pair<Double, Double>? {
        val g = grid.uppercase()
        if (g.length != 4 && g.length != 6) return null
        if (g[0] !in 'A'..'R' || g[1] !in 'A'..'R' || !g[2].isDigit() || !g[3].isDigit()) return null
        var lon = (g[0] - 'A') * 20.0 - 180 + (g[2] - '0') * 2.0
        var lat = (g[1] - 'A') * 10.0 - 90 + (g[3] - '0')
        if (g.length == 6) {
            if (g[4] !in 'A'..'X' || g[5] !in 'A'..'X') return null
            lon += (g[4] - 'A' + 0.5) / 12
            lat += (g[5] - 'A' + 0.5) / 24
        } else {
            lon += 1.0
            lat += 0.5
        }
        return lat to lon
    }
}

/**
 * Who sent a message and from where, for the standard messages: "CQ [DX] CALL GRID",
 * "CALL1 CALL2 GRID" (reply), "CALL1 CALL2 [R]-12 / RRR / RR73 / 73" (report, end). The sender
 * is the second callsign. Free text, telemetry and contest messages stay text only.
 */
object Ft8Parser {
    data class Parsed(val call: String?, val grid: String?, val cq: Boolean)

    // prefix, digit, up to four letters, with an optional prefix or suffix after a stroke
    private val callRe = Regex("""^([A-Z0-9]{1,4}/)?[A-Z0-9]{0,6}[0-9][A-Z]{1,4}(/[A-Z0-9]{1,4})?$""")
    private val gridRe = Regex("""^[A-R]{2}[0-9]{2}$""")

    // MSK144: the short message "<CALL1 CALL2> R+03", and the one of the European VHF contests
    // "<CALL1> <CALL2> R 590003 IO91NP" (report, serial number, locator)
    private val shortRe = Regex("""^<\S+ (\S+)> \S+$""")
    private val contestRe = Regex("""^<\S+> (<\S+>) (?:R )?5\d{5} ([A-R]{2}[0-9]{2}[A-X]{2})$""")

    /** A callsign in full; one known only by its hash comes as "<CALL>", an unknown one as "<...>". */
    private fun call(token: String): String? =
        token.removeSurrounding("<", ">").takeIf { it.length in 3..11 && callRe.matches(it) }

    /** "RR73" has the form of a locator but ends a contact. */
    private fun grid(token: String): String? = token.takeIf { gridRe.matches(it) && it != "RR73" }

    /** A WSPR message: "CALL GRID dBm", "PREFIX/CALL dBm" or "<CALL> GRID6 dBm". */
    fun parseWspr(text: String): Parsed {
        val t = text.split(' ')
        return Parsed(t[0].removeSurrounding("<", ">").takeIf { it != "..." }, t.getOrNull(1)?.takeIf { t.size == 3 && Maidenhead.toLatLon(it) != null }, false)
    }

    /** A beacon of FST4W: "CALL GRID dBm", "PREFIX/CALL dBm" or "<CALL> GRID6"; [Pair.second]: the text with the unit of the power. */
    fun parseBeacon(text: String): Pair<Parsed, String> {
        val t = text.split(' ')
        val grid = t.getOrNull(1)?.takeIf { Maidenhead.toLatLon(it) != null }
        return Parsed(t[0].removeSurrounding("<", ">").takeIf { it != "..." }, grid, false) to if (t.last().toIntOrNull() != null) "$text dBm" else text
    }

    fun parse(text: String): Parsed {
        shortRe.find(text)?.let { return Parsed(call(it.groupValues[1]), null, false) }
        contestRe.find(text)?.let { m -> return call(m.groupValues[1]).let { Parsed(it, m.groupValues[2].takeIf { _ -> it != null }, false) } }
        val t = text.trim().split(' ').filter { it.isNotEmpty() }
        if (t.size !in 2..4) return Parsed(null, null, false)
        val cq = t[0] == "CQ"
        // after CQ an optional word ("DX", "TEST", "POTA", three digits), then the caller
        val at = if (cq && t.size > 2 && call(t[1]) == null) 2 else 1
        val sender = call(t[at]) ?: return Parsed(null, null, cq)
        if (!cq && t[0] != "DE" && t[0] != "QRZ" && t[0] != "<...>" && call(t[0]) == null) return Parsed(null, null, false)
        return Parsed(sender, t.getOrNull(t.size - 1)?.takeIf { t.size > at + 1 }?.let(::grid), cq)
    }
}

/**
 * FT8/FT4/WSPR/JS8/Q65/MSK144/FST4 reception: the native side collects the audio of the USB receiver per time slot
 * and decodes it with ft8_lib or, for the other modes, decoders of its own (Engine.ft8Pump / ft8Decode; MSK144 every 0.3 s).
 * This class runs the pump, turns the decoder's lines into messages and keeps the list of stations heard. [clock] is the
 * phone's UTC time: the slots follow it. [js8Words] gives the word list of JS8 when the first text needs it.
 */
class Ft8Runner(private val scope: CoroutineScope, js8Words: () -> String = { "" }, val clock: () -> Long = System::currentTimeMillis) {
    private val _messages = MutableStateFlow<List<Ft8Message>>(emptyList())
    /** Newest slot first, within a slot by audio frequency. */
    val messages: StateFlow<List<Ft8Message>> = _messages
    private val _stations = MutableStateFlow<List<Ft8Station>>(emptyList())
    /** Last heard first. */
    val stations: StateFlow<List<Ft8Station>> = _stations
    private val _slots = MutableStateFlow(0)
    /** Slots decoded since the start. */
    val slots: StateFlow<Int> = _slots
    private val _paused = MutableStateFlow(false)
    /** The lists stand still (reception goes on, what is decoded meanwhile is dropped). */
    val paused: StateFlow<Boolean> = _paused
    var home: Pair<Double, Double>? = null
        internal set
    /** What is received; [start] sets it. */
    internal var mode = Ft8Mode.FT8
    private val js8 = Js8Messages(Js8Text(Js8Words(js8Words)))
    private var job: Job? = null

    /**
     * Starts collecting slots, of Q65 with [q65]; [home] (the phone's position) gives distance and bearing, [periodS] is the
     * slot length of FST4 and FST4W.
     */
    fun start(mode: Ft8Mode, home: Pair<Double, Double>?, q65: Q65Setup = Q65Setup(), periodS: Int = 0) {
        stop()
        this.home = home
        this.mode = mode
        js8.clear()
        val slotMs = if (mode == Ft8Mode.Q65) q65.slotMs else mode.slotMs(periodS)
        _slots.value = 0
        Engine.ft8Start(if (mode == Ft8Mode.Q65) q65.id else mode.id, periodS)
        Engine.setAudioTap(true)
        job = scope.launch(Dispatchers.Default) {
            while (isActive) {
                // a finished slot is decoded beside the pump: the next slot keeps filling
                if (Engine.ft8Pump(clock())) launch {
                    val t0 = System.nanoTime()
                    val n = handle(Engine.ft8Decode())
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    // the first slot shows what the phone needs; later only a decode that takes too long
                    if (n >= 0 && (_slots.value == 1 || ms > slotMs / 4)) AppLog.i("${mode.label}: Slot mit $n Nachrichten in $ms ms dekodiert")
                }
                delay(PUMP_MS)
            }
        }
    }

    /** Stops the pump and the audio tap; the lists stay. */
    fun stop() {
        job?.cancel()
        job = null
        Engine.setAudioTap(false)
    }

    fun setPaused(on: Boolean) {
        _paused.value = on
    }

    /** Forgets all messages and stations. */
    fun clear() {
        _messages.value = emptyList()
        _stations.value = emptyList()
    }

    /**
     * Takes the text of Engine.ft8Decode: the slot start (UTC ms) in the first line, then
     * "snr|dt|freq|text" per message; the text of JS8 is "speed|slot start|bits|frame",
     * that of Q65 "slots averaged|text"; MSK144: the start of the audio decoded, and dt counts from it.
     * Returns the number of messages, -1 if no slot was decoded.
     */
    @Synchronized
    internal fun handle(out: String): Int {
        val lines = out.lines().filter { it.isNotEmpty() }
        val time = lines.firstOrNull()?.toLongOrNull() ?: return -1
        _slots.value++
        if (mode == Ft8Mode.JS8) return handleJs8(lines.drop(1))
        val msgs = lines.drop(1).mapNotNull { line ->
            val n = if (mode == Ft8Mode.Q65) 5 else 4
            val f = line.split('|', limit = n)
            if (f.size < n) return@mapNotNull null
            val (p, text) = when (mode) {
                Ft8Mode.WSPR -> Ft8Parser.parseWspr(f[3]) to "${f[3]} dBm"
                Ft8Mode.FST4W -> Ft8Parser.parseBeacon(f[3])
                else -> Ft8Parser.parse(f[n - 1]) to f[n - 1]
            }
            val pos = p.grid?.let(Maidenhead::toLatLon)
            val db = if (pos != null) home?.let { AdsbRunner.distanceBearing(it.first, it.second, pos.first, pos.second) } else null
            val dt = f[1].toFloatOrNull() ?: 0f
            val ping = mode == Ft8Mode.MSK144
            val at = time + (dt * 1000).roundToLong()
            val slot = if (ping) mode.slotStart(at) else time
            Ft8Message(
                slot, f[0].toIntOrNull() ?: return@mapNotNull null, if (ping) (at - slot) / 1000f else dt, f[2].toFloatOrNull()?.roundToInt() ?: 0,
                text, p.call, p.grid, p.cq, db?.first, db?.second?.roundToInt(),
                slots = if (mode == Ft8Mode.Q65) f[3].toIntOrNull() ?: 1 else 1, ping = ping,
            )
        }.sortedBy { it.freq }
        if (_paused.value) return msgs.size
        val new = if (mode == Ft8Mode.MSK144) msgs.filter(::addPing) else msgs
        if (mode != Ft8Mode.MSK144) _messages.value = (msgs + _messages.value).take(MAX_MESSAGES)
        for (m in new) heard(m, m.time, true)
        return msgs.size
    }

    /** The frames of JS8: each one starts a message or goes on with the one at its frequency. */
    private fun handleJs8(lines: List<String>): Int {
        class Part(val slot: Long, val freq: Float, val snr: Int, val dt: Float, val speed: Js8Speed, val bits: Int, val frame: String)
        val parts = lines.mapNotNull { line ->
            val f = line.split('|')
            if (f.size != 7) return@mapNotNull null
            Part(
                f[4].toLongOrNull() ?: return@mapNotNull null, f[2].toFloatOrNull() ?: return@mapNotNull null, f[0].toIntOrNull() ?: return@mapNotNull null,
                f[1].toFloatOrNull() ?: 0f, Js8Speed.entries.firstOrNull { it.id == f[3].toIntOrNull() } ?: return@mapNotNull null, f[5].toIntOrNull() ?: 0, f[6],
            )
        }.sortedWith(compareBy({ it.slot }, { it.freq }))
        var n = 0
        for (p in parts) {
            val o = js8.add(p.speed, p.slot, p.snr, p.dt, p.freq, p.bits, p.frame) ?: continue
            n++
            if (_paused.value) continue
            val pos = o.grid?.let(Maidenhead::toLatLon)
            val db = if (pos != null) home?.let { AdsbRunner.distanceBearing(it.first, it.second, pos.first, pos.second) } else null
            val m = Ft8Message(o.start, o.snr, o.dt, o.freq.roundToInt(), o.text.trim(), o.from, o.grid, o.cq, db?.first, db?.second?.roundToInt(), o.speed, o.done)
            val before = _messages.value.firstOrNull { it.speed != null && it.id == m.id }
            _messages.value = if (before != null) _messages.value.map { if (it === before) m else it }
            else (listOf(m) + _messages.value).sortedWith(compareByDescending<Ft8Message> { it.time }.thenBy { it.freq }).take(MAX_MESSAGES)
            heard(m, p.slot, before?.call == null)
        }
        return n
    }

    /** Enters the sender of [m] into the list of stations; [first]: the message counts, it does not go on with one counted before. */
    private fun heard(m: Ft8Message, time: Long, first: Boolean) {
        val call = m.call ?: return
        val list = _stations.value
        val old = list.firstOrNull { it.call == call }
        // a message without locator keeps the one heard before
        val st = Ft8Station(
            call, m.grid ?: old?.grid, time, maxOf(m.snr, old?.bestSnr ?: Int.MIN_VALUE), (old?.count ?: 0) + if (first) 1 else 0,
            m.distanceKm ?: old?.distanceKm, m.bearing ?: old?.bearing,
        )
        _stations.value = (listOf(st) + list.filter { it.call != call }).take(MAX_STATIONS)
    }

    /**
     * MSK144: a station sends the same all through its 15 s, and a trail that lasts gives it again every 0.3 s. One entry
     * per message and slot, with the strongest ping. True: a new one.
     */
    private fun addPing(m: Ft8Message): Boolean {
        val old = _messages.value.firstOrNull { it.ping && it.time == m.time && it.text == m.text }
        if (old == null) {
            _messages.value = (listOf(m) + _messages.value).sortedByDescending { it.time }.take(MAX_MESSAGES)
            return true
        }
        if (m.snr > old.snr) {
            _messages.value = _messages.value.map { if (it === old) m else it }
            _stations.value = _stations.value.map { if (it.call == m.call) it.copy(bestSnr = maxOf(it.bestSnr, m.snr)) else it }
        }
        return false
    }

    private companion object {
        const val PUMP_MS = 50L
        const val MAX_MESSAGES = 400
        const val MAX_STATIONS = 500
    }
}
