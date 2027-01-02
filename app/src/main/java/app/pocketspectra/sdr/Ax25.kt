// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

/**
 * One AX.25 frame as the packet monitor lists it. [path] holds the digipeaters with a `*` after
 * each one that has repeated the frame; [type] is the frame type from the control field (UI, I,
 * RR, RNR, REJ, SREJ, SABM, SABME, DISC, DM, UA, FRMR, XID, TEST or "U xx"), [ns]/[nr] the
 * sequence numbers where the type has them, [poll] the poll/final bit, [pid] the protocol byte
 * of I and UI frames and [info] the information field as received. [fec] names the error correction
 * the frame came with (FX.25, IL2P, IL2P+CRC), null for plain AX.25, [fixed] the bytes it corrected.
 */
class Ax25Frame(
    val source: String,
    val dest: String,
    val path: String,
    val type: String,
    val ns: Int?,
    val nr: Int?,
    val poll: Boolean,
    val pid: Int?,
    val info: ByteArray,
    val baud: Int = 0,
    val time: Long = 0,
    val id: Long = 0,
    val fec: String? = null,
    val fixed: Int = 0,
) {
    /** The same frame, received with error correction: keeps its place in the list. */
    fun withFec(fec: String?, fixed: Int) = Ax25Frame(source, dest, path, type, ns, nr, poll, pid, info, baud, time, id, fec, fixed)

    /** Type with its sequence numbers: "I S2 R3", "RR R3 P", "SABM P", "UI". */
    val summary: String get() = listOfNotNull(type, ns?.let { "S$it" }, nr?.let { "R$it" }, "P".takeIf { poll }).joinToString(" ")

    /** The PID byte for display, with the name of the common protocols: "PID F0", "PID CF NET/ROM". */
    val pidText: String? get() = pid?.let {
        val name = when (it) { 0xCF -> " NET/ROM"; 0xCC -> " IP"; 0xCD -> " ARP"; else -> "" }
        "PID %02X".format(java.util.Locale.US, it) + name
    }

    /**
     * The information field for display: read as UTF-8; control characters, invisible and
     * direction-changing characters and bytes that are no text become dots.
     */
    val text: String get() = safeText(info)

    /**
     * The frame as "SRC>DST,PATH:info", the form multimon-ng prints at 1200 Bd and [AprsParser]
     * reads: only UI frames without layer 3 (APRS), cut at the first line end like a printed line.
     */
    fun tnc2(): String? {
        if (type != "UI" || pid != 0xF0) return null
        val end = info.indexOfFirst { it == '\r'.code.toByte() || it == '\n'.code.toByte() }
        val text = String(info, 0, if (end < 0) info.size else end, Charsets.UTF_8)
        return source + ">" + dest + (if (path.isEmpty()) "" else ",$path") + ":" + text
    }

    /**
     * Whether [o] is the same frame; one of the two may come from a printed line of multimon-ng, which
     * has the information only up to the first line end, read as UTF-8.
     */
    fun sameAs(o: Ax25Frame): Boolean {
        if (source != o.source || dest != o.dest || path != o.path || summary != o.summary || pid != o.pid) return false
        if (info.contentEquals(o.info)) return true
        val line = tnc2()?.trim() ?: return false
        return line == o.tnc2()?.trim()
    }

    companion object {
        /**
         * Parses a frame as received (addresses, control, PID, information; no CRC). Null when
         * it is no AX.25 frame: shorter than two addresses and a control byte, or an address
         * field that does not end within ten addresses. Control fields are read modulo 8.
         */
        fun parse(f: ByteArray, baud: Int = 0, time: Long = 0, id: Long = 0): Ax25Frame? {
            var n = 0  // addresses
            while (true) {
                if (n == 10 || f.size < (n + 1) * 7 + 1) return null
                n++
                if (f[n * 7 - 1].toInt() and 1 != 0) break
            }
            if (n < 2) return null
            val path = (2 until n).joinToString(",") { call(f, it * 7) + if (f[it * 7 + 6].toInt() and 0x80 != 0) "*" else "" }
            var at = n * 7
            val c = f[at++].toInt() and 0xFF
            val poll = c and 0x10 != 0
            var type: String
            var ns: Int? = null
            var nr: Int? = null
            var hasPid = false
            when {
                c and 1 == 0 -> { type = "I"; ns = (c shr 1) and 7; nr = (c shr 5) and 7; hasPid = true }
                c and 3 == 1 -> { type = arrayOf("RR", "RNR", "REJ", "SREJ")[(c shr 2) and 3]; nr = (c shr 5) and 7 }
                else -> {
                    type = when (c and 0xEF) {
                        0x03 -> "UI"; 0x2F -> "SABM"; 0x6F -> "SABME"; 0x43 -> "DISC"; 0x0F -> "DM"
                        0x63 -> "UA"; 0x87 -> "FRMR"; 0xAF -> "XID"; 0xE3 -> "TEST"
                        else -> "U %02X".format(java.util.Locale.US, c and 0xEF)
                    }
                    hasPid = type == "UI"
                }
            }
            val pid = if (hasPid && at < f.size) f[at++].toInt() and 0xFF else null
            return Ax25Frame(call(f, 7), call(f, 0), path, type, ns, nr, poll, pid, f.copyOfRange(at, f.size), baud, time, id)
        }

        /**
         * One line of the engine: hex digits, for a frame with error correction followed by " F"
         * (FX.25), " I" (IL2P) or " C" (IL2P with CRC) and the number of bytes corrected.
         */
        fun parseLine(line: String, baud: Int = 0, time: Long = 0, id: Long = 0): Ax25Frame? {
            val p = line.trim().split(' ')
            val f = parseHex(p[0], baud, time, id) ?: return null
            val fec = when (p.getOrNull(1)) { "F" -> "FX.25"; "I" -> "IL2P"; "C" -> "IL2P+CRC"; else -> return f }
            return f.withFec(fec, p.getOrNull(2)?.toIntOrNull() ?: 0)
        }

        /** A frame from hex digits; null when malformed. */
        fun parseHex(hex: String, baud: Int = 0, time: Long = 0, id: Long = 0): Ax25Frame? {
            val h = hex.trim()
            if (h.length % 2 != 0) return null
            val b = ByteArray(h.length / 2)
            for (i in b.indices) {
                val hi = Character.digit(h[2 * i], 16)
                val lo = Character.digit(h[2 * i + 1], 16)
                if (hi < 0 || lo < 0) return null
                b[i] = (hi * 16 + lo).toByte()
            }
            return parse(b, baud, time, id)
        }

        /**
         * The frame behind a line "SRC>DST,PATH:info" (multimon-ng at 1200 Bd prints only UI
         * frames without layer 3, so that is what the line stands for); null when it is none.
         */
        fun fromTnc2(line: String, baud: Int = 0, time: Long = 0, id: Long = 0): Ax25Frame? {
            val gt = line.indexOf('>')
            val colon = line.indexOf(':', gt + 1)
            if (gt <= 0 || colon < 0) return null
            val header = line.substring(gt + 1, colon)
            return Ax25Frame(
                line.substring(0, gt), header.substringBefore(','), header.substringAfter(',', ""), "UI", null, null, false, 0xF0,
                line.substring(colon + 1).toByteArray(Charsets.UTF_8), baud, time, id,
            )
        }

        /** Callsign with SSID ("DB0XYZ-7") from the seven address bytes at [at]. */
        private fun call(f: ByteArray, at: Int): String {
            val sb = StringBuilder()
            for (i in 0 until 6) {
                val ch = (f[at + i].toInt() and 0xFF) shr 1
                if (ch != ' '.code) sb.append(if (ch in 0x21..0x7E) ch.toChar() else '.')
            }
            val ssid = (f[at + 6].toInt() shr 1) and 15
            return if (ssid != 0) "$sb-$ssid" else sb.toString()
        }

        /** Text of [b] that can be shown anywhere: no control, format or unassigned characters. */
        fun safeText(b: ByteArray): String {
            val s = String(b, Charsets.UTF_8)
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                i += Character.charCount(cp)
                val shown = when (Character.getType(cp).toByte()) {
                    Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
                    Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false
                    else -> cp != 0xFFFD
                }
                if (shown) sb.appendCodePoint(cp) else sb.append('.')
            }
            return sb.toString()
        }
    }
}
