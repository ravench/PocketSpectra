// SPDX-License-Identifier: GPL-3.0-or-later
package app.pocketspectra.sdr

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lines of the engine's BPSK decoder -> frames and the values of the FUNcube satellites. */
class SatTelemetryTest {
    /** The frame received from AO-73 the host test "bpsk" decodes. */
    private val ao73 = File("../tests/bpsk/ao73.txt").readText().substringAfter("\n=\n").filterNot { it.isWhitespace() }
    private fun runner() = SatTlmRunner(CoroutineScope(Dispatchers.Unconfined))
    private fun value(f: FuncubeFrame, label: String) = f.values.first { it.label == label }.value.replace(',', '.')

    @Test fun aReceivedFrameOfFuncube1() {
        val r = runner()
        r.handle("F 3 $ao73")
        val f = r.frames.value.single()
        assertEquals(3, f.errors); assertEquals(256, f.data.size); assertNull(f.ax25)
        val t = f.funcube!!
        assertEquals("FUNcube-1 (AO-73)", t.satellite)
        assertEquals("Umlaufdaten 10/12", t.kind)
        assertNull(t.message)
        assertEquals(2543, t.sequence)
        assertEquals("8.14 V · 9 °C", value(t, "Akku"))
        assertEquals("0.00 · 0.00 · 0.00 V", value(t, "Solarspannung"))
        assertEquals("0 mA", value(t, "Solarstrom"))
        assertEquals("206 mA", value(t, "Verbrauch"))
        assertEquals("-11 · -8 · -8 · -9 °C", value(t, "Außenflächen"))
        assertEquals("10 °C", value(t, "Sendertemperatur"))
        assertEquals("212 mW · Rücklauf 108 mW", value(t, "Sendeleistung"))
        assertEquals("721", value(t, "Neustarts"))
        assertEquals("im Erdschatten", value(t, "Zustand"))
        assertEquals("2543", value(t, "Zähler"))
    }

    /** The later satellites count their kinds of frames differently and carry a second header byte. */
    @Test fun messagesAndOtherSatellites() {
        fun frame(vararg head: Int, text: String = "Hello from space") = ByteArray(256).also { b ->
            head.forEachIndexed { i, v -> b[i] = v.toByte() }
            text.toByteArray().copyInto(b, 56)
        }
        val fm = FuncubeFrame.parse(frame(0x80 or 13))!!
        assertEquals("Nachricht" to "Hello from space", fm.kind to fm.message)
        val high = FuncubeFrame.parse(frame(0x80 or 16))!!
        assertEquals("Messreihe" to null, high.kind to high.message)
        val nayif = FuncubeFrame.parse(frame(0xC0 or 17, 0x08))!!
        assertEquals("Nayif-1 (EO-88)", nayif.satellite)
        assertEquals("Hello from space", nayif.message)
        assertTrue(nayif.values.isNotEmpty())
        assertEquals("Messreihe", FuncubeFrame.parse(frame(0xC0 or 13, 0x08))!!.kind)
        val jy1 = FuncubeFrame.parse(frame(0xC0 or 20, 0x10).also { it[50] = 9; it[51] = 0xFB.toByte(); it[52] = 0x61 })!!
        assertEquals("JY1SAT (JO-97)" to "Hello from space", jy1.satellite to jy1.message)
        assertEquals(0x09FB61, jy1.sequence)
        val other = FuncubeFrame.parse(frame(0xC0 or 20, 0x20))!!
        assertTrue(other.values.isEmpty() && other.sequence == null)
        assertEquals("Hello from space", other.message)
        assertNull(FuncubeFrame.parse(ByteArray(255)))
    }

    /** Another frame of AO-73 (SatNOGS observation 15769519), its first 60 bytes with the raw values read by hand. */
    @Test fun whatSatnogsReceived() {
        val head = "8100000000000000001ff5008d05c30000161617170000030101004012e1b3adcb27342073aa2b6c628371c3265865a9798f1004cb295ff40000021f"
        val t = FuncubeFrame.parse(ByteArray(256) { i -> if (2 * i < head.length) head.substring(2 * i, 2 * i + 2).toInt(16).toByte() else 0 })!!
        assertEquals("Umlaufdaten 2/12", t.kind)
        assertEquals("8.18 V · 23 °C", value(t, "Akku"))
        assertEquals("141 mA", value(t, "Verbrauch"))
        assertEquals("1475", value(t, "Neustarts"))
        assertEquals("5 · 10 · 7 · 10 °C", value(t, "Außenflächen"))
        assertEquals("24 °C", value(t, "Sendertemperatur"))
        assertEquals(1049803, t.sequence)
        assertEquals("im Erdschatten", value(t, "Zustand"))
    }

    @Test fun ax25AndBrokenLines() {
        val r = runner()
        // CQ > ON99XX-1, UI, no layer 3, "TLM 1"
        fun addr(c: String, ssid: Int, last: Boolean) = c.padEnd(6).map { "%02X".format(it.code shl 1) }.joinToString("") + "%02X".format(0x60 or (ssid shl 1) or (if (last) 1 else 0))
        r.handle("A 0 " + addr("CQ", 0, false) + addr("ON99XX", 1, true) + "03F0" + "TLM 1".toByteArray().joinToString("") { "%02X".format(it) })
        val f = r.frames.value.single()
        assertEquals("ON99XX-1 > CQ", f.title)
        assertEquals("ON99XX-1>CQ: TLM 1", f.toString())
        assertArrayEquals("TLM 1".toByteArray(), f.ax25!!.info)
        for (bad in listOf("", "F", "F 0", "F 0 0", "F x 00", "F 0 0G", "X 0 00", "A 0 00")) r.handle(bad)
        assertEquals(1, r.frames.value.size)
        repeat(400) { r.handle("F 0 $ao73") }
        assertEquals(300, r.frames.value.size)
        assertEquals(300, r.frames.value.map { it.id }.toSet().size)
        r.clear()
        assertTrue(r.frames.value.isEmpty())
    }
}
