// SPDX-License-Identifier: GPL-3.0-or-later
package app.pocketspectra.sdr

/**
 * The words JS8 writes compressed text with (assets/js8words.txt, from JS8Call, GPL-3.0): the most
 * frequent ones have the shortest codes. Loaded at the first compressed frame.
 */
class Js8Words(load: () -> String) {
    private val text by lazy(load)

    /** Start of every line of [text]; one array instead of 262144 strings. */
    private val starts: IntArray by lazy {
        val at = IntArray(COUNT + 1)
        var n = 1
        for (i in text.indices) if (text[i] == '\n' && n <= COUNT) at[n++] = i + 1
        require(n == COUNT + 1) { "js8words: ${n - 1}" }
        at
    }

    operator fun get(i: Int): String? = if (i !in 0 until COUNT) null else
        text.substring(starts[i], starts[i + 1] - 1).let { w -> if (w.length == 2 && w[0] == '\\') (if (w[1] == 'n') "\n" else "\\") else w }

    companion object {
        const val COUNT = 262_144
    }
}

/**
 * What one frame of JS8 says: [text] goes on where the frame before it ended. [from] is the sender, when the
 * frame names it, [grid] its locator. [checked]: the text of the message that follows ends with a check sum.
 */
data class Js8Frame(
    val text: String,
    val from: String? = null,
    val grid: String? = null,
    val cq: Boolean = false,
    val checked: Boolean = false,
    val data: Boolean = false,
)

/**
 * The frames of JS8 as text. A frame has 72 bits, given as 12 characters of 6 bits; the format and the
 * tables are those of JS8Call 2.2.0 (varicode.cpp and jsc.cpp, GPL-3.0).
 */
class Js8Text(private val words: Js8Words) {
    /** [bits] are the three bits sent beside the frame; null: no frame this format knows. */
    fun decode(frame: String, bits: Int): Js8Frame? {
        if (frame.length != 12) return null
        val b = BooleanArray(72)
        frame.forEachIndexed { i, c ->
            val v = SIX.indexOf(c)
            if (v < 0) return null
            for (k in 0 until 6) b[6 * i + k] = (v shr (5 - k)) and 1 == 1
        }
        if (bits and DATA != 0) return data(uncompress(b, 0, end(b)))
        if (b[0]) return data(if (b[1]) uncompress(b, 2, end(b)) else unhuff(b, 2, end(b)))
        return when (int(b, 0, 3)) {
            0 -> heartbeat(b)
            1, 2 -> compound(b)
            else -> directed(b)
        }
    }

    private fun data(text: String): Js8Frame? = text.takeIf { it.isNotEmpty() }?.let { Js8Frame(it, data = true) }

    /** The bits of the text end before the last 0; only ones follow it. */
    private fun end(b: BooleanArray): Int = b.lastIndexOf(false).coerceAtLeast(0)

    /** Any callsign of up to 9 characters (with strokes), 16 bits and 3 more. */
    private fun wide(b: BooleanArray): Triple<String, Int, Int> {
        var v = long(b, 3, 50)
        val c = CharArray(11)
        for (i in 10 downTo 0) {
            val radix = if (i == 7 || i == 3) 2 else if (i == 0) 39 else 38
            val d = (v % radix).toInt()
            v /= radix
            c[i] = if (radix == 2) (if (d == 1) '/' else ' ') else ALNUM[d]
        }
        return Triple(String(c).replace(" ", ""), int(b, 53, 16), int(b, 69, 3))
    }

    private fun heartbeat(b: BooleanArray): Js8Frame? {
        val (call, num, which) = wide(b)
        if (call.isEmpty()) return null
        val cq = num and 0x8000 != 0
        val grid = grid(num and 0x7FFF)
        return Js8Frame("$call: ${if (cq) "@ALLCALL ${CQ[which]}" else "@HB HEARTBEAT"} ${grid.orEmpty()} ", call, grid, cq)
    }

    /** The first of two frames names the sender ("CALL: "), the second one the receiver and the command. */
    private fun compound(b: BooleanArray): Js8Frame? {
        val (call, num, _) = wide(b)
        if (call.isEmpty()) return null
        if (int(b, 0, 3) == 1) return Js8Frame("$call: ", call, grid(num))
        val v = num - USER_GRID
        if (v !in 0 until 0x7FFF - USER_GRID) return Js8Frame("$call${grid(num)?.let { " $it" }.orEmpty()} ")
        // a report has its number in the lower six bits
        val cmd = if (v and 0x80 == 0) v and 0x7F else if (v and 0x40 != 0) HEARTBEAT_SNR else SNR
        val report = if (cmd == SNR || cmd == HEARTBEAT_SNR) " " + report(if (v and 0x80 != 0) v and 0x3F else 0) else ""
        return Js8Frame("$call${COMMANDS.getOrNull(cmd).orEmpty()}$report ", checked = cmd in CHECKED)
    }

    /** "FROM: TO command number", two usual callsigns or groups. */
    private fun directed(b: BooleanArray): Js8Frame? {
        val from = call(int(b, 3, 28), b[64]) ?: return null
        val to = call(int(b, 31, 28), b[65]) ?: return null
        val cmd = int(b, 59, 5)
        val num = int(b, 66, 6)
        val number = if (num == 0) "" else if (cmd == SNR || cmd == HEARTBEAT_SNR) " " + report(num) else " ${num - 31}"
        return Js8Frame("$from: $to${COMMANDS[cmd]}$number ", from.takeIf { it != UNKNOWN }, checked = cmd in CHECKED)
    }

    private fun report(num: Int): String = (num - 31).let { (if (it < 0) "-" else "+") + Math.abs(it).toString().padStart(2, '0') }

    private fun call(value: Int, portable: Boolean): String? {
        if (value > CALLS) return GROUPS.getOrNull(value - CALLS - 1)?.let { if (portable) "$it/P" else it }
        if (value == CALLS) return null
        var v = value
        val c = CharArray(6)
        for (i in 5 downTo 3) { c[i] = ALNUM[v % 27 + 10]; v /= 27 }
        c[2] = ALNUM[v % 10]; v /= 10
        c[1] = ALNUM[v % 36]; v /= 36
        c[0] = ALNUM[v]
        var s = String(c)
        if (s.startsWith("3D0")) s = "3DA0" + s.substring(3)
        if (s[0] == 'Q' && s[1] in 'A'..'Z') s = "3X" + s.substring(1)
        return s.trim() + if (portable) "/P" else ""
    }

    private fun grid(v: Int): String? {
        if (v >= 180 * 180) return null
        val lon = 179 - v / 180  // two degrees each, from the west
        val lat = v % 180
        return "${'A' + lon / 10}${'A' + lat / 10}${lon % 10}${lat % 10}"
    }

    /** Words by their number: groups of four bits, the last one of a word is below 7 and a bit for a space follows it. */
    private fun uncompress(b: BooleanArray, from: Int, to: Int): String {
        val out = StringBuilder()
        var i = from
        var j = 0L
        var first = 0L   // number of the first word with this many groups
        var block = 7L   // how many words there are with it
        while (i + 4 <= to) {
            val v = int(b, i, 4)
            i += 4
            if (v >= 7) {
                j = j * 9 + (v - 7)
                first += block
                block *= 9
                if (j >= Js8Words.COUNT) break
                continue
            }
            out.append(words[(j * 7 + v + first).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()] ?: break)
            if (i < to && b[i]) out.append(' ')
            i++
            j = 0
            first = 0
            block = 7
        }
        return out.toString()
    }

    private fun unhuff(b: BooleanArray, from: Int, to: Int): String {
        val out = StringBuilder()
        val code = StringBuilder()
        for (i in from until to) {
            code.append(if (b[i]) '1' else '0')
            HUFFMAN[code.toString()]?.let { out.append(it); code.setLength(0) }
        }
        return out.toString()
    }

    companion object {
        /** Bits beside a frame: first and last one of a message, compressed text without a header. */
        const val FIRST = 1
        const val LAST = 2
        const val DATA = 4

        /** Sender of a frame that only another one names. */
        const val UNKNOWN = "<....>"

        private const val SIX = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-+"
        private const val ALNUM = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ /@"
        private const val CALLS = 37 * 36 * 10 * 27 * 27 * 27
        private const val USER_GRID = 180 * 180 + 10
        private const val SNR = 25
        private const val HEARTBEAT_SNR = 29
        private val CQ = listOf("CQ CQ CQ", "CQ DX", "CQ QRP", "CQ CONTEST", "CQ FIELD", "CQ FD", "CQ CQ", "CQ")

        private val COMMANDS = listOf(
            " SNR?", " DIT DIT", " NACK", " HEARING?", " GRID?", ">", " STATUS?", " STATUS", " HEARING", " MSG",
            " MSG TO:", " QUERY", " QUERY MSGS", " QUERY CALL", " ACK", " GRID", " INFO?", " INFO", " FB",
            " HW CPY?", " SK", " RR", " QSL?", " QSL", " CMD", " SNR", " NO", " YES", " 73", " HEARTBEAT SNR",
            " AGN?", " ",
        )

        /** Relay, message, message to, query ..., command: the text after them carries a check sum. */
        private val CHECKED = setOf(5, 9, 10, 11, 12, 13, 24)

        private val GROUPS = listOf(
            "<....>", "@ALLCALL", "@JS8NET", "@DX/NA", "@DX/SA", "@DX/EU", "@DX/AS", "@DX/AF", "@DX/OC", "@DX/AN",
            "@REGION/1", "@REGION/2", "@REGION/3", "@GROUP/0", "@GROUP/1", "@GROUP/2", "@GROUP/3", "@GROUP/4",
            "@GROUP/5", "@GROUP/6", "@GROUP/7", "@GROUP/8", "@GROUP/9", "@COMMAND", "@CONTROL", "@NET", "@NTS",
            "@RESERVE/0", "@RESERVE/1", "@RESERVE/2", "@RESERVE/3", "@RESERVE/4", "@APRSIS", "@RAGCHEW", "@JS8",
            "@EMCOMM", "@ARES", "@MARS", "@AMRRON", "@RACES", "@RAYNET", "@RADAR", "@SKYWARN", "@CQ", "@HB", "@QSO",
            "@QSOPARTY", "@CONTEST", "@FIELDDAY", "@SOTA", "@IOTA", "@POTA", "@QRP", "@QRO",
        )

        private val HUFFMAN = mapOf(
            "01" to ' ', "100" to 'E', "1101" to 'T', "0011" to 'A', "11111" to 'O', "11100" to 'I', "10111" to 'N',
            "10100" to 'S', "00011" to 'H', "00000" to 'R', "111011" to 'D', "110011" to 'L', "110001" to 'C',
            "101101" to 'U', "101011" to 'M', "001011" to 'W', "001001" to 'F', "000101" to 'G', "000011" to 'Y',
            "1111011" to 'P', "1111001" to 'B', "1110100" to '.', "1100101" to 'V', "1100100" to 'K',
            "1100001" to '-', "1100000" to '+', "1011001" to '?', "1011000" to '!', "1010101" to '\"',
            "1010100" to 'X', "0010101" to '0', "0010100" to 'J', "0010001" to '1', "0010000" to 'Q',
            "0001001" to '2', "0001000" to 'Z', "0000101" to '3', "0000100" to '5', "11110101" to '4',
            "11110100" to '9', "11110001" to '8', "11110000" to '6', "11101011" to '7', "11101010" to '/',
        )

        private const val BASE41 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ+-./?"

        /** The check sum JS8Call puts behind [text]: CRC-16/KERMIT as three characters. */
        fun checksum(text: String): String {
            var crc = 0
            for (c in text.toByteArray(Charsets.ISO_8859_1)) {
                crc = crc xor (c.toInt() and 0xFF)
                repeat(8) { crc = if (crc and 1 == 1) (crc shr 1) xor 0x8408 else crc shr 1 }
            }
            return "${BASE41[crc / 1681]}${BASE41[crc / 41 % 41]}${BASE41[crc % 41]}"
        }

        private fun long(b: BooleanArray, at: Int, n: Int): Long {
            var v = 0L
            for (i in at until at + n) v = v * 2 + if (b[i]) 1 else 0
            return v
        }

        private fun int(b: BooleanArray, at: Int, n: Int): Int = long(b, at, n).toInt()
    }
}

/** How fast a JS8 station sends: the number JS8Call gives it, the length of its time slots, the distance of its tones. */
enum class Js8Speed(val id: Int, val slotMs: Long, val toneHz: Float) {
    SLOW(4, 30_000, 3.125f), NORMAL(0, 15_000, 6.25f), FAST(1, 10_000, 10f), TURBO(2, 6_000, 20f)
}

/**
 * Puts the frames of the stations together: a message takes several time slots, always at the same
 * audio frequency. A frame that was missed shows as "…".
 */
class Js8Messages(private val text: Js8Text) {
    /** A message as far as it was received; [done] when its last frame is here. */
    data class Open(
        val speed: Js8Speed, val freq: Float, val start: Long, val last: Long, val snr: Int, val dt: Float,
        val text: String, val from: String?, val grid: String?, val cq: Boolean, val done: Boolean,
        val checkFrom: Int = -1,   // where the text begins that the check sum is for
        val gap: Boolean = false,
    )

    private var open = listOf<Open>()

    fun clear() {
        open = emptyList()
    }

    /** Takes a frame: the message it belongs to as it now stands, null if the frame makes no sense. [slot] is the start of its time slot. */
    fun add(speed: Js8Speed, slot: Long, snr: Int, dt: Float, freq: Float, bits: Int, frame: String): Open? {
        val f = text.decode(frame, bits) ?: return null
        open = open.filter { slot - it.last <= MAX_GAP * it.speed.slotMs }
        val near = open.filter { it.speed == speed && Math.abs(it.freq - freq) <= maxOf(4f, speed.toneHz / 2) && slot > it.last }
        // a new message ends the one before it
        val old = near.takeIf { bits and Js8Text.FIRST == 0 }?.minByOrNull { Math.abs(it.freq - freq) }
        val lost = old != null && slot - old.last > speed.slotMs || old == null && bits and Js8Text.FIRST == 0
        val before = old?.text.orEmpty() + if (lost) "… " else ""
        var all = before + f.text
        var checkFrom = if (f.checked) all.length else old?.checkFrom ?: -1
        val gap = lost || old?.gap == true
        val done = bits and Js8Text.LAST != 0
        if (done && checkFrom in 0..all.length && !gap) {
            // "TEXT ABC": the check sum tells nothing to the reader
            val body = all.substring(checkFrom).trim()
            if (body.length > 4 && body[body.length - 4] == ' ' && Js8Text.checksum(body.dropLast(4)) == body.takeLast(3)) all = all.substring(0, checkFrom) + body.dropLast(4)
        }
        val m = Open(
            speed, old?.freq ?: freq, old?.start ?: slot, slot, maxOf(snr, old?.snr ?: Int.MIN_VALUE), old?.dt ?: dt,
            all, f.from ?: old?.from, f.grid ?: old?.grid, f.cq || old?.cq == true, done, checkFrom, gap,
        )
        open = open - near.toSet() + if (done) emptyList() else listOf(m)
        return m
    }

    private companion object {
        const val MAX_GAP = 4L
    }
}
