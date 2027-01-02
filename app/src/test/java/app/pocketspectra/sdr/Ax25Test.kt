// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AX.25 frames (as the 9600 Bd decoder hands them over) -> addresses, frame type, PID, text. */
class Ax25Test {
    /** Seven address bytes: callsign shifted left, SSID byte with the repeated/command and end bits. */
    private fun addr(call: String, ssid: Int = 0, flag: Boolean = false, last: Boolean = false): ByteArray =
        call.padEnd(6).map { (it.code shl 1).toByte() }.toByteArray() +
            (0x60 or (if (flag) 0x80 else 0) or (ssid shl 1) or (if (last) 1 else 0)).toByte()

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private val aprs = addr("APRS") + addr("N0CALL", 9) + addr("DB0XYZ", 0, flag = true) + addr("WIDE2", 1, last = true) +
        bytes(0x03, 0xF0) + "!4903.50N/07201.75W-Test 9600".toByteArray()

    @Test fun uiFrameWithDigipeaters() {
        val f = Ax25Frame.parse(aprs, 9600, 1234, 7)!!
        assertEquals("N0CALL-9", f.source)
        assertEquals("APRS", f.dest)
        assertEquals("DB0XYZ*,WIDE2-1", f.path)  // only the first digipeater has repeated it
        assertEquals("UI", f.type)
        assertEquals("UI", f.summary)
        assertEquals(0xF0, f.pid)
        assertEquals("PID F0", f.pidText)
        assertEquals(29, f.info.size)
        assertEquals("!4903.50N/07201.75W-Test 9600", f.text)
        assertEquals(9600, f.baud)
        assertEquals(7L, f.id)
    }

    /** A UI frame without layer 3 becomes the line multimon-ng prints, and AprsParser reads it. */
    @Test fun tnc2LikeMultimon() {
        val f = Ax25Frame.parse(aprs)!!
        assertEquals("N0CALL-9>APRS,DB0XYZ*,WIDE2-1:!4903.50N/07201.75W-Test 9600", f.tnc2())
        val p = AprsParser.lineOrNull("APRS: " + f.tnc2())!!
        assertEquals("N0CALL-9", p.name)
        assertEquals(49.0583, p.lat!!, 1e-3)
        assertEquals(-72.0292, p.lon!!, 1e-3)
        assertEquals("Test 9600", p.comment)
        // no digipeaters: no comma; a line end cuts the text as it ends a printed line
        val plain = addr("APRS") + addr("N0CALL", last = true) + bytes(0x03, 0xF0) + ">Status\rmore".toByteArray()
        assertEquals("N0CALL>APRS:>Status", Ax25Frame.parse(plain)!!.tnc2())
    }

    /** The same frame at both speeds: 9600 Bd as bytes, 1200 Bd as multimon-ng's line. */
    @Test fun sameFrameFromBothSpeeds() {
        val fast = Ax25Frame.parse(aprs, 9600)!!
        val slow = Ax25Frame.fromTnc2(fast.tnc2()!!, 1200)!!
        assertEquals(fast.source, slow.source)
        assertEquals(fast.dest, slow.dest)
        assertEquals(fast.path, slow.path)
        assertEquals("UI", slow.type)
        assertEquals(0xF0, slow.pid)
        assertEquals(fast.text, slow.text)
        assertEquals(fast.info.size, slow.info.size)
        assertEquals(1200, slow.baud)
        assertNull(Ax25Frame.fromTnc2("no header here"))
        assertNull(Ax25Frame.fromTnc2(">APRS:x"))
    }

    @Test fun connectedModeFrames() {
        val hdr = addr("N0CALL", 0, flag = true) + addr("DB0XYZ", 7, last = true)
        // I frame: N(S) 2, N(R) 2, poll (0101 0100)
        val i = Ax25Frame.parse(hdr + bytes(0x54, 0xF0) + "Hello\r".toByteArray())!!
        assertEquals("I", i.type)
        assertEquals(2, i.ns)
        assertEquals(2, i.nr)
        assertTrue(i.poll)
        assertEquals("I S2 R2 P", i.summary)
        assertEquals(0xF0, i.pid)
        assertEquals("Hello.", i.text)  // the carriage return is shown as a dot
        assertNull(i.tnc2())            // not APRS: stays in the monitor
        // supervisory: RR N(R) 3 with poll, RNR, REJ, SREJ
        val rr = Ax25Frame.parse(hdr + bytes(0x71))!!
        assertEquals("RR R3 P", rr.summary)
        assertNull(rr.pid)
        assertEquals(0, rr.info.size)
        assertEquals("RNR R5", Ax25Frame.parse(hdr + bytes(0xA5))!!.summary)
        assertEquals("REJ R1", Ax25Frame.parse(hdr + bytes(0x29))!!.summary)
        assertEquals("SREJ R0", Ax25Frame.parse(hdr + bytes(0x0D))!!.summary)
        // unnumbered
        assertEquals("SABM P", Ax25Frame.parse(hdr + bytes(0x3F))!!.summary)
        assertEquals("SABME", Ax25Frame.parse(hdr + bytes(0x6F))!!.summary)
        assertEquals("DISC P", Ax25Frame.parse(hdr + bytes(0x53))!!.summary)
        assertEquals("DM", Ax25Frame.parse(hdr + bytes(0x0F))!!.summary)
        assertEquals("UA P", Ax25Frame.parse(hdr + bytes(0x73))!!.summary)
        assertEquals("FRMR", Ax25Frame.parse(hdr + bytes(0x87, 1, 2, 3))!!.type)
        assertEquals("XID", Ax25Frame.parse(hdr + bytes(0xAF))!!.type)
        assertEquals("TEST", Ax25Frame.parse(hdr + bytes(0xE3))!!.type)
        assertEquals("U 23", Ax25Frame.parse(hdr + bytes(0x23))!!.type)
        // NET/ROM and IP are named, their payload is not interpreted
        assertEquals("PID CF NET/ROM", Ax25Frame.parse(hdr + bytes(0x00, 0xCF, 1, 2, 3))!!.pidText)
        assertEquals("PID CC IP", Ax25Frame.parse(hdr + bytes(0x03, 0xCC, 0x45))!!.pidText)
        assertNull(Ax25Frame.parse(hdr + bytes(0x03, 0xCC, 0x45))!!.tnc2())
    }

    @Test fun eightDigipeatersAndOddCallsigns() {
        var f = addr("CQ") + addr("GS-H20", 0)
        for (k in 1..8) f += addr("RPT$k", k, flag = k <= 3, last = k == 8)
        val p = Ax25Frame.parse(f + bytes(0x03, 0xF0, 0x41))!!
        assertEquals("GS-H20", p.source)  // a satellite's callsign with a hyphen in it
        assertEquals("RPT1-1*,RPT2-2*,RPT3-3*,RPT4-4,RPT5-5,RPT6-6,RPT7-7,RPT8-8", p.path)
        // characters outside 7-bit text in a callsign are shown as dots
        val odd = bytes(0x02, 0xFE, 0x40, 0x40, 0x40, 0x40, 0x60) + addr("N0CALL", last = true) + bytes(0x03, 0xF0)
        assertEquals("..", Ax25Frame.parse(odd)!!.dest)
    }

    @Test fun malformedFramesGiveNull() {
        assertNull(Ax25Frame.parse(ByteArray(0)))
        assertNull(Ax25Frame.parse(bytes(0x03)))
        assertNull(Ax25Frame.parse(addr("APRS") + addr("N0CALL", last = true)))  // no control byte
        assertNull(Ax25Frame.parse(addr("APRS", last = true) + bytes(0x03, 0xF0)))  // one address only
        assertNull(Ax25Frame.parse(aprs.copyOf(20)))  // cut inside the address field
        var endless = ByteArray(0)
        for (k in 0 until 12) endless += addr("AAAAAA")
        assertNull(Ax25Frame.parse(endless + bytes(0x03)))  // address field never ends
        for (n in 0..aprs.size) Ax25Frame.parse(aprs.copyOf(n))  // no length throws
        // an I frame cut right after the control byte: no PID, no text
        val cut = Ax25Frame.parse(addr("A") + addr("B", last = true) + bytes(0x00))!!
        assertNull(cut.pid)
        assertEquals("", cut.text)
        assertNull(cut.pidText)
    }

    @Test fun textIsSafeToShow() {
        val hdr = addr("TLM") + addr("N0CALL", 11, last = true) + bytes(0x03, 0xF0)
        // every byte value: nothing but printable characters and dots comes out
        val all = Ax25Frame.parse(hdr + ByteArray(256) { it.toByte() })!!
        assertEquals(256, all.info.size)
        assertTrue(all.text.none { it.isISOControl() || it == '�' })
        assertTrue(all.text.contains("0123456789"))
        // UTF-8 text stays; direction overrides and zero-width characters do not
        val t = Ax25Frame.parse(hdr + "Grüße 73 ‮evil​\u0007\u0000".toByteArray())!!
        assertEquals("Grüße 73 .evil...", t.text)
        // broken UTF-8 (Latin-1 umlaut) becomes a dot, the rest stays
        assertEquals("Gr..e", Ax25Frame.safeText(bytes(0x47, 0x72, 0xFC, 0xDF, 0x65)))
        assertNotNull(all.tnc2())
    }

    @Test fun engineLinesWithErrorCorrection() {
        val hex = aprs.joinToString("") { "%02X".format(it) }
        fun of(s: String) = Ax25Frame.parseLine(hex + s, 1200, 5, 9)!!
        assertEquals(null to 0, of("").let { it.fec to it.fixed })
        assertEquals("FX.25" to 3, of(" F 3").let { it.fec to it.fixed })
        assertEquals("IL2P" to 0, of(" I 0").let { it.fec to it.fixed })
        assertEquals("IL2P+CRC" to 12, of(" C 12\n").let { it.fec to it.fixed })
        val f = of(" F 3")
        assertEquals("N0CALL-9", f.source)
        assertEquals(listOf(1200L, 5L, 9L), listOf(f.baud.toLong(), f.time, f.id))
        assertNull(Ax25Frame.parseLine("", 1200))
        // the same frame printed by multimon-ng: cut at the line end
        val cut = Ax25Frame.parse(addr("APRS") + addr("N0CALL", last = true) + bytes(0x03, 0xF0) + ">Status\rmore".toByteArray())!!
        assertTrue(cut.sameAs(Ax25Frame.fromTnc2("N0CALL>APRS:>Status")!!))
        assertTrue(!cut.sameAs(Ax25Frame.fromTnc2("N0CALL>APRS:>Status 2")!!) && !cut.sameAs(f))
    }

    @Test fun hexLinesOfTheEngine() {
        val hex = aprs.joinToString("") { "%02X".format(it) }
        assertEquals("N0CALL-9", Ax25Frame.parseHex(hex)!!.source)
        assertEquals("N0CALL-9", Ax25Frame.parseHex(hex.lowercase() + "\n")!!.source)
        assertNull(Ax25Frame.parseHex(hex.dropLast(1)))   // odd number of digits
        assertNull(Ax25Frame.parseHex("ZZ$hex"))
        assertNull(Ax25Frame.parseHex(""))
    }
}
