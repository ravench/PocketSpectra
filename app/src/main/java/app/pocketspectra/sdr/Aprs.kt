// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.i18n.tr
import app.pocketspectra.rtty.HfPacketDecoder

import android.content.Context
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One APRS station (or object) with its latest position and text. */
data class AprsStation(
    val call: String,
    val lat: Double? = null,
    val lon: Double? = null,
    val symbolTable: Char = '/',
    val symbol: Char = ' ',
    val comment: String = "",
    val path: String = "",
    val speedKmh: Double? = null,
    val course: Int? = null,
    val altitudeM: Int? = null,
    val lastSeen: Long = 0,
    val packets: Int = 0,
    val distanceKm: Double? = null,
    val isObject: Boolean = false,
) {
    /** German name of the map symbol (most common ones), null if unknown. */
    val kind: String? get() = APRS_SYMBOLS[symbol]?.takeIf { symbolTable == '/' } ?: when (symbol) {
        '#' -> tr("Digipeater")
        '&' -> tr("Gateway")
        '_' -> tr("Wetterstation")
        else -> null
    }
}

private val APRS_SYMBOLS get() = mapOf(
    '!' to tr("Polizei"), '#' to tr("Digipeater"), '$' to tr("Telefon"), '&' to tr("Gateway"), '\'' to tr("Kleinflugzeug"),
    '-' to tr("Haus"), '<' to tr("Motorrad"), '=' to tr("Zug"), '>' to tr("Auto"), 'O' to tr("Ballon"), 'R' to tr("Wohnmobil"),
    'U' to tr("Bus"), 'X' to tr("Hubschrauber"), 'Y' to tr("Segelboot"), '[' to tr("Fußgänger"), '^' to tr("Flugzeug"),
    '_' to tr("Wetterstation"), 'a' to tr("Krankenwagen"), 'b' to tr("Fahrrad"), 'f' to tr("Feuerwehr"), 'j' to tr("Geländewagen"),
    'k' to tr("Lkw"), 'r' to tr("Relais"), 's' to tr("Schiff"), 'u' to tr("Lkw"), 'v' to tr("Transporter"), 'y' to tr("Haus mit Antenne"),
    '`' to tr("Antenne"), 'l' to tr("Laptop"),
)

/** Result of parsing one APRS frame (station or object it describes). */
data class AprsPacket(
    val source: String,
    val name: String,            // = source, or the object/item name
    val path: String,
    val lat: Double?,
    val lon: Double?,
    val symbolTable: Char,
    val symbol: Char,
    val comment: String,
    val speedKmh: Double? = null,
    val course: Int? = null,
    val altitudeM: Int? = null,
    val isObject: Boolean = false,
    /** An object or item its sender has withdrawn ("killed"): it is no longer there. */
    val killed: Boolean = false,
)

/**
 * APRS parser for the lines multimon-ng prints in APRS mode ("APRS: SRC>DST,PATH:payload").
 * Positions: uncompressed ("4807.38N/01131.00E>"), compressed (base 91) and Mic-E (latitude
 * hidden in the destination callsign, used by most Kenwood/Yaesu radios); objects and items.
 * Everything else (status, messages, telemetry) is kept as text.
 */
object AprsParser {
    /** Only lines of multimon-ng's APRS mode, everything else (other decoders) is ignored. */
    fun lineOrNull(line: String): AprsPacket? = if (line.startsWith("APRS:")) parseLine(line) else null

    /** One multimon-ng line "APRS: SRC>DEST,PATH:info" (prefix optional). */
    fun parseLine(line: String): AprsPacket? {
        val s = line.trim().removePrefix("APRS:").trim()
        val gt = s.indexOf('>')
        val colon = s.indexOf(':', gt + 1)
        if (gt <= 0 || colon < 0) return null
        val src = s.substring(0, gt)
        val header = s.substring(gt + 1, colon)
        val info = s.substring(colon + 1)
        val dest = header.substringBefore(',')
        val path = header.substringAfter(',', "")
        return parse(src, dest, path, info)
    }

    /** Decodes the information field (position, Mic-E, object, item, status) of one packet. */
    fun parse(src: String, dest: String, path: String, info: String): AprsPacket? =
        runCatching { decode(src, dest, path, info) }.getOrNull()?.let(::plausible)
            // names and comments come from the air: no control, direction or invisible characters
            ?.let { it.copy(name = airUtf8(it.name, 40), comment = airUtf8(it.comment, 200)) }

    /**
     * Values a radio could send: a position only within ±90° / ±180° (both or none), speed below
     * 2000 km/h, course 1-360, altitude -500 to 50000 m. A damaged or crafted packet otherwise
     * puts a station at NaN or "Infinity km/h" on the map.
     */
    internal fun plausible(p: AprsPacket): AprsPacket {
        val posOk = p.lat != null && p.lon != null && p.lat.isFinite() && p.lon.isFinite() &&
            p.lat in -90.0..90.0 && p.lon in -180.0..180.0
        return p.copy(
            lat = if (posOk) p.lat else null,
            lon = if (posOk) p.lon else null,
            speedKmh = p.speedKmh?.takeIf { it.isFinite() && it in 0.0..2000.0 },
            course = p.course?.takeIf { it in 1..360 },
            altitudeM = p.altitudeM?.takeIf { it in -500..50_000 },
        )
    }

    private fun decode(src: String, dest: String, path: String, info: String): AprsPacket? {
        if (info.isEmpty()) return null
        val base = AprsPacket(src, src, path, null, null, '/', ' ', "")
        return when (info[0]) {
            '!', '=' -> position(base, info.substring(1))
            '/', '@' -> if (info.length > 8) position(base, info.substring(8)) else base
            ';' -> if (info.length >= 18) {  // object: 9-char name, '*' live / '_' killed, 7-char time
                position(base.copy(name = info.substring(1, 10).trim(), isObject = true, killed = info[10] == '_'), info.substring(18))
            } else base
            ')' -> {  // item: name up to '!' or '_' (3-9 chars)
                val end = info.indexOfAny(charArrayOf('!', '_'), 1)
                if (end in 4..10) position(base.copy(name = info.substring(1, end), isObject = true, killed = info[end] == '_'), info.substring(end + 1)) else base
            }
            '`', '\'', '\u001c', '\u001d' -> micE(base, dest, info)
            '>' -> base.copy(comment = info.substring(1).trim())
            ':' -> base.copy(comment = tr("Nachricht an ") + info.drop(1).take(9).trim() + ": " + info.substringAfter(':', "").substringAfter(':', "").trim())
            else -> base.copy(comment = info.trim())
        }
    }

    /** Position (uncompressed or compressed) followed by symbol and comment. */
    private fun position(base: AprsPacket, p: String): AprsPacket {
        if (p.length >= 19 && p[0].isDigit()) {
            val lat = dm(p.substring(0, 7), 2) ?: return base.copy(comment = p)
            val ns = p[7]
            val table = p[8]
            val lon = dm(p.substring(9, 17), 3) ?: return base.copy(comment = p)
            val ew = p[17]
            val sym = p[18]
            var rest = p.substring(19)
            var course: Int? = null
            var speed: Double? = null
            // course/speed extension "CCC/SSS" (knots)
            if (rest.length >= 7 && rest[3] == '/' && rest.substring(0, 3).all { it.isDigit() } && rest.substring(4, 7).all { it.isDigit() }) {
                course = rest.substring(0, 3).toInt().takeIf { it in 1..360 }
                speed = rest.substring(4, 7).toInt() * 1.852
                rest = rest.substring(7)
            }
            val (alt, comment) = altitude(rest)
            return base.copy(
                lat = if (ns == 'S') -lat else lat, lon = if (ew == 'W') -lon else lon,
                symbolTable = table, symbol = sym, comment = comment.trim(), course = course, speedKmh = speed, altitudeM = alt,
            )
        }
        // compressed: symbol table ('/', backslash, overlay A-Z or a-j), 4+4 base-91 chars, symbol.
        // Anything else ("!!" weather frames, status text) is not a position.
        if (p.length >= 10 && (p[0] == '/' || p[0] == '\\' || p[0] in 'A'..'Z' || p[0] in 'a'..'j')) {
            val y = b91(p.substring(1, 5)) ?: return base.copy(comment = p)
            val x = b91(p.substring(5, 9)) ?: return base.copy(comment = p)
            val lat = 90.0 - y / 380926.0
            val lon = -180.0 + x / 190463.0
            var course: Int? = null
            var speed: Double? = null
            var alt: Int? = null
            if (p.length >= 13 && p[10] != ' ') {
                val c = p[10].code - 33
                val s = p[11].code - 33
                val t = p[12].code - 33
                if ((t shr 3) and 3 == 2) alt = (1.002.pow(c * 91 + s) * 0.3048).toInt()  // altitude
                else if (c in 0..89) {
                    course = (c * 4).takeIf { it > 0 }
                    speed = (1.08.pow(s) - 1) * 1.852
                }
            }
            val (alt2, comment) = altitude(p.drop(13))
            return base.copy(
                lat = lat, lon = lon, symbolTable = p[0], symbol = p[9], comment = comment.trim(),
                course = course, speedKmh = speed, altitudeM = alt ?: alt2,
            )
        }
        return base.copy(comment = p.trim())
    }

    /** "DDMM.mm" / "DDDMM.mm" to degrees; spaces (position ambiguity) count as 0. */
    private fun dm(s: String, degDigits: Int): Double? {
        val t = s.replace(' ', '0')
        val deg = t.substring(0, degDigits).toIntOrNull() ?: return null
        val min = t.substring(degDigits).toDoubleOrNull() ?: return null
        if (!min.isFinite() || min < 0 || min >= 60) return null
        return deg + min / 60.0
    }

    private fun b91(s: String): Long? {
        var v = 0L
        for (c in s) {
            val d = c.code - 33
            if (d !in 0..90) return null
            v = v * 91 + d
        }
        return v
    }

    /** "/A=001234" (feet) anywhere in the comment. */
    private fun altitude(c: String): Pair<Int?, String> {
        val m = Regex("/A=(-?\\d{6})").find(c) ?: return null to c
        return (m.groupValues[1].toInt() * 0.3048).toInt() to c.removeRange(m.range)
    }

    /**
     * Mic-E: the destination field carries latitude digits and the N/S, longitude +100 and W/E
     * flags; the info field longitude, speed, course and symbol, each with an offset of 28.
     */
    private fun micE(base: AprsPacket, dest: String, info: String): AprsPacket {
        val d = dest.substringBefore('-')
        if (d.length < 6 || info.length < 9) return base.copy(comment = info)
        val digits = IntArray(6)
        for (i in 0 until 6) {
            val c = d[i]
            digits[i] = when (c) {
                in '0'..'9' -> c - '0'
                in 'A'..'J' -> c - 'A'
                in 'P'..'Y' -> c - 'P'
                'K', 'L', 'Z' -> 0
                else -> return base.copy(comment = info)
            }
        }
        fun flag(i: Int) = d[i] in 'P'..'Z'
        var lat = digits[0] * 10 + digits[1] + (digits[2] * 10 + digits[3] + (digits[4] * 10 + digits[5]) / 100.0) / 60.0
        if (!flag(3)) lat = -lat
        var lonDeg = info[1].code - 28
        if (flag(4)) lonDeg += 100
        if (lonDeg in 180..189) lonDeg -= 80 else if (lonDeg in 190..199) lonDeg -= 190
        var lonMin = info[2].code - 28
        if (lonMin >= 60) lonMin -= 60
        val lonHun = info[3].code - 28
        var lon = lonDeg + (lonMin + lonHun / 100.0) / 60.0
        if (flag(5)) lon = -lon
        // speed (knots) and course from bytes 4-6
        val sp = info[4].code - 28
        val dc = info[5].code - 28
        val se = info[6].code - 28
        var knots = sp * 10 + dc / 10
        if (knots >= 800) knots -= 800
        var course = (dc % 10) * 100 + se
        if (course >= 400) course -= 400
        var comment = info.substring(9)
        // altitude: 3 base-91 chars followed by '}' (metres + 10000)
        var alt: Int? = null
        val brace = comment.indexOf('}')
        if (brace >= 3) {
            b91(comment.substring(brace - 3, brace))?.let { alt = (it - 10000).toInt() }
            comment = comment.removeRange(brace - 3, brace + 1)
        }
        // leading type byte of newer radios (">", "]", "`", "'") belongs to no text
        comment = comment.trimStart('>', ']', '`', '\'').trimEnd('=', '^').trim()
        return base.copy(
            lat = lat, lon = lon, symbolTable = info[8], symbol = info[7], comment = comment,
            speedKmh = (knots * 1.852).takeIf { knots > 0 }, course = course.takeIf { it in 1..360 }, altitudeM = alt,
        )
    }

    /** Great-circle distance in km (haversine). */
    fun distKm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val r = Math.toRadians(1.0)
        val a = sin((la2 - la1) * r / 2).pow(2) + cos(la1 * r) * cos(la2 * r) * sin((lo2 - lo1) * r / 2).pow(2)
        return 2 * 6371.0 * asin(sqrt(a))
    }
}

/**
 * APRS and packet radio. 1200 Bd (AFSK): multimon-ng in APRS mode on the NFM discriminator tap,
 * like the pager; it reports UI frames without layer 3 only. 9600 Bd (G3RUH): the engine's own
 * decoder, which hands over every AX.25 frame. 300 Bd (shortwave, SSB): [HfPacketDecoder] on the
 * audio tap, every frame too. Frames with FX.25 or IL2P come from the engine at every speed. Keeps
 * the stations heard in this session, newest first, with a short track per station, and the frames
 * heard for the packet monitor.
 */
class AprsRunner(ctx: Context, private val scope: CoroutineScope) {
    private val tool = ToolProcess(ctx, "multimon")
    private var job: Job? = null
    private var baud = 1200
    private var frameId = 0L
    private val _frames = MutableStateFlow<List<Ax25Frame>>(emptyList())
    /** Packet monitor: the frames heard, newest first (at most 500). */
    val frames: StateFlow<List<Ax25Frame>> = _frames
    private val _paused = MutableStateFlow(false)
    /** Packet monitor held: frames heard meanwhile are not listed (stations are still updated). */
    val paused: StateFlow<Boolean> = _paused
    private val _stations = MutableStateFlow<List<AprsStation>>(emptyList())
    val stations: StateFlow<List<AprsStation>> = _stations
    private val _tracks = MutableStateFlow<Map<String, List<Pair<Double, Double>>>>(emptyMap())
    val tracks: StateFlow<Map<String, List<Pair<Double, Double>>>> = _tracks
    private val _packets = MutableStateFlow(0)
    val packets: StateFlow<Int> = _packets
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    var home: Pair<Double, Double>? = null
        private set

    /**
     * 1200 Bd: starts multimon-ng on a fresh FIFO and returns the FIFO path for the PCM tap.
     * 9600 Bd: switches the engine's decoder on and collects its frames; returns null. 300 Bd:
     * switches the audio tap on and decodes it here; returns null.
     */
    fun start(home: Pair<Double, Double>?, baud: Int = 1200): String? {
        stop()
        this.home = home
        this.baud = baud
        _error.value = null
        if (baud == 300) {
            Engine.setPacketDecoder(300)
            Engine.setAudioTap(true)
            job = scope.launch(Dispatchers.Default) {
                val d = HfPacketDecoder(TextRunner.RATE.toDouble())
                val buf = FloatArray(TextRunner.BLOCK)
                while (isActive) {
                    val got = Engine.readAudioTap(buf)
                    if (got == 0) {
                        delay(15)
                        continue
                    }
                    d.process(buf, 0, got)
                    d.takeFrames().forEach { f -> handleFrame(f.joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }, 300) }
                    for (i in 0 until HfPacketDecoder.BRANCHES) d.takeBits(i)?.let { Engine.packetBits(i, it) }
                    pollEngine(300)
                }
            }
            return null
        }
        if (baud == 9600) {
            startEngine(9600)
            return null
        }
        val fifo = try {
            tool.makeFifo("aprs.fifo")
        } catch (e: Exception) {
            _error.value = tr("FIFO konnte nicht angelegt werden: {0}", e.message)
            return null
        }
        _error.value = tool.start(
            listOf("-q", "-t", "raw", "-A", fifo), onStdout = ::handleLine,
            onExit = { msg -> if (msg != null) _error.value = msg },
        )
        if (_error.value != null) return null
        startEngine(1200)
        return fifo
    }

    /** The engine's decoder: every frame at 9600 Bd, those with error correction at 1200 Bd. */
    private fun startEngine(speed: Int) {
        Engine.setPacketDecoder(speed)
        job = scope.launch {
            while (isActive) {
                pollRound("APRS") { pollEngine(speed) }
                delay(300)
            }
        }
    }

    private fun pollEngine(speed: Int) = Engine.packetPoll().lineSequence().filter { it.isNotBlank() }.forEach { handleFrame(it, speed) }

    /** Stops the decoder process and the engine's decoder. */
    fun stop() {
        tool.stop()  // first: its end is then not taken for a crash
        Engine.setPcmTap(null)
        if (job != null) {
            job?.cancel()
            job = null
            if (baud == 300) Engine.setAudioTap(false)
            Engine.setPacketDecoder(0)
        }
        synchronized(this) { recent.clear() }
    }

    /** Holds or continues the packet monitor. */
    fun setPaused(on: Boolean) { _paused.value = on }

    /** Empties the packet monitor. */
    fun clearFrames() { _frames.value = emptyList() }

    /**
     * One frame of the engine or of the 300 Bd decoder ([Ax25Frame.parseLine]): into the monitor, APRS
     * frames to the stations.
     */
    @Synchronized
    internal fun handleFrame(line: String, speed: Int = 9600) {
        val f = Ax25Frame.parseLine(line, speed, System.currentTimeMillis(), ++frameId) ?: return
        if (heardTwice(f)) return
        log(f)
        f.tnc2()?.let { station("APRS: $it") }
    }

    /** Frames of the last seconds at 1200 and 300 Bd that the other decoder may still report. */
    private val recent = ArrayList<Ax25Frame>()

    /**
     * An FX.25 packet holds the plain frame too, and at 1200 and 300 Bd another decoder reads that (at
     * 9600 Bd the engine has sorted it out). The plain one normally comes first, at most a block (255
     * bytes) before the end of the FX.25 packet: it stays in its place in the list and is marked.
     */
    private fun heardTwice(f: Ax25Frame): Boolean {
        if (f.baud == 9600 || f.fec != null && f.fec != "FX.25") return false
        val block = 255 * 8 * 1000L / f.baud.coerceAtLeast(300) + 2000
        recent.removeAll { f.time - it.time > (if (it.fec == null) block else 2000L) }
        val twin = recent.firstOrNull { (it.fec == null) != (f.fec == null) && it.sameAs(f) }
        if (twin == null) {
            recent.add(f)
            return false
        }
        recent.remove(twin)
        if (f.fec != null) _frames.value = _frames.value.map { if (it.id == twin.id) it.withFec(f.fec, f.fixed) else it }
        return true
    }

    private fun log(f: Ax25Frame) {
        if (!_paused.value) _frames.value = (listOf(f) + _frames.value).take(500)
    }

    /** Forgets all stations and tracks. */
    fun clear() {
        _stations.value = emptyList()
        _tracks.value = emptyMap()
        _packets.value = 0
    }

    /** Takes one line of multimon-ng: into the monitor, then stations and tracks. */
    @Synchronized
    internal fun handleLine(line: String) {
        if (line.startsWith("APRS:")) {
            Ax25Frame.fromTnc2(line.removePrefix("APRS:").trim(), 1200, System.currentTimeMillis(), ++frameId)?.let {
                if (heardTwice(it)) return
                log(it)
            }
        }
        station(line)
    }

    /** Updates stations and tracks from one line "APRS: SRC>DST,PATH:info". */
    private fun station(line: String) {
        val p = AprsParser.lineOrNull(line) ?: return
        _packets.value++
        if (p.killed) {  // withdrawn by its sender: off the list and the map
            _stations.value = _stations.value.filter { it.call != p.name }
            _tracks.value = _tracks.value - p.name
            return
        }
        val now = System.currentTimeMillis()
        val old = _stations.value.firstOrNull { it.call == p.name }
        val lat = p.lat ?: old?.lat
        val lon = p.lon ?: old?.lon
        val st = AprsStation(
            call = p.name, lat = lat, lon = lon,
            symbolTable = if (p.lat != null) p.symbolTable else old?.symbolTable ?: '/',
            symbol = if (p.lat != null) p.symbol else old?.symbol ?: ' ',
            comment = p.comment.ifEmpty { old?.comment ?: "" },
            path = p.path, speedKmh = p.speedKmh ?: if (p.lat != null) null else old?.speedKmh,
            course = p.course ?: if (p.lat != null) null else old?.course,
            altitudeM = p.altitudeM ?: old?.altitudeM, lastSeen = now, packets = (old?.packets ?: 0) + 1,
            distanceKm = if (lat != null && lon != null) home?.let { AprsParser.distKm(it.first, it.second, lat, lon) } else null,
            isObject = p.isObject,
        )
        _stations.value = (listOf(st) + _stations.value.filter { it.call != st.call }).take(500)
        if (p.lat != null && p.lon != null) {
            val t = _tracks.value
            val list = t[st.call].orEmpty()
            if (list.lastOrNull() != (p.lat to p.lon)) {
                // tracks only of the stations still in the list (at most 500)
                val calls = _stations.value.mapTo(HashSet()) { it.call }
                _tracks.value = (t + (st.call to (list + (p.lat to p.lon)).takeLast(100))).filterKeys { it in calls }
            }
        }
    }
}
