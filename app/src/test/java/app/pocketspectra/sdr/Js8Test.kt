// SPDX-License-Identifier: GPL-3.0-or-later
package app.pocketspectra.sdr

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JS8 in Kotlin: frames to text (against what JS8Call itself makes of them, tests/js8/vectors.txt), frames to messages. */
class Js8Test {
    private class Sent(val speed: Js8Speed, val bits: Int, val frame: String, val text: String)

    /** What was typed in at the transmitter ("speed|from|locator|to|text") and the frames sent for it. */
    private val sent: List<Pair<List<String>, List<Sent>>> = run {
        val out = ArrayList<Pair<List<String>, ArrayList<Sent>>>()
        for (l in File("../tests/js8/vectors.txt").readLines()) {
            if (l.startsWith("# ")) {
                val f = l.drop(2).split('|')
                if (f.size == 5 && f[0].toIntOrNull() != null) out += f to ArrayList()
            } else {
                val f = l.split('|', limit = 5)
                out.last().second += Sent(Js8Speed.entries.first { it.id == f[0].toInt() }, f[1].toInt(), f[2], f[4])
            }
        }
        out
    }

    private fun message(typed: String) = sent.first { it.first[4] == typed }

    @Test fun everyFrameReadsAsInJs8Call() {
        assertTrue(sent.sumOf { it.second.size } > 35)
        for (f in sent.flatMap { it.second }) assertEquals(f.frame, f.text, text.decode(f.frame, f.bits)?.text)
    }

    @Test fun framesNameSenderLocatorAndCq() {
        val cq = message("CQ CQ CQ JN47").second.single()
        assertEquals(Js8Frame("HB9XYZ: @ALLCALL CQ CQ CQ JN47 ", "HB9XYZ", "JN47", cq = true), text.decode(cq.frame, cq.bits))
        val hb = message("HB JN47").second.single()
        assertEquals(Js8Frame("HB9XYZ: @HB HEARTBEAT JN47 ", "HB9XYZ", "JN47"), text.decode(hb.frame, hb.bits))
        // a callsign that needs two frames gives the locator in the first one, which does not show it
        val wide = message("DL0XYZ/QRP MSG BIN UM 20 UHR QRV").second.first()
        assertEquals("JN47", text.decode(wide.frame, wide.bits)?.grid)
        assertNull(text.decode("tooshort", 0))
        assertNull(text.decode("?=)(/&%$§!..", 0))
    }

    /** Any 72 bits: text or nothing, never an exception (the check sum of a frame has only 12 bits). */
    @Test fun anyBitsAreHarmless() {
        val r = java.util.Random(1)
        val six = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-+"
        repeat(20_000) { text.decode(String(CharArray(12) { six[r.nextInt(64)] }), r.nextInt(8)) }
        text.decode("++++++++++++", 4)
        text.decode("000000000000", 4)
    }

    private fun receive(m: Js8Messages, s: List<Sent>, start: Long, freq: Float, skip: Int = -1): Js8Messages.Open? {
        var last: Js8Messages.Open? = null
        s.forEachIndexed { i, f -> if (i != skip) last = m.add(f.speed, start + i * f.speed.slotMs, -10, 0.1f, freq + i % 2, f.bits, f.frame) }
        return last
    }

    @Test fun framesBecomeMessages() {
        for ((typed, frames) in sent) {
            val m = receive(Js8Messages(text), frames, 0, 1000f)!!
            assertTrue(typed[4], m.done)
            assertFalse(m.gap)
            assertEquals(typed[1], m.from)
            // the check sum of stored and relayed messages is checked and left out
            val said = typed[4].removePrefix("${typed[3]} ").replace("HB JN47", "HEARTBEAT JN47").filter { it != ' ' }
            assertTrue("${m.text} / $said", m.text.filter { it != ' ' }.endsWith(said))
        }
        val relay = receive(Js8Messages(text), message("F4ABC>HB9XYZ GRID?").second, 0, 1000f)!!
        assertEquals("DL0XYZ: F4ABC> HB9XYZ GRID?", relay.text.trim())
    }

    @Test fun checkSumStaysWhenItIsWrong() {
        assertEquals("CK0", Js8Text.checksum("BIN UM 20 UHR QRV"))
        val f = message("DL0XYZ/QRP MSG BIN UM 20 UHR QRV").second
        val m = receive(Js8Messages(text), f, 0, 1000f, skip = 2)!!
        assertEquals("HB9XYZ: DL0XYZ/QRP MSG … QRV CK0", m.text.trim())
        assertTrue(m.gap)
    }

    @Test fun missedFramesAndNeighbours() {
        val long = message("HELLO MAX, NAME IS HANS. RIG IS IC-7300 AT 50 WATTS").second
        val other = message("DL0XYZ SNR -12").second
        val m = Js8Messages(text)
        // two stations side by side, frame by frame
        for ((i, f) in long.withIndex()) {
            m.add(f.speed, i * 15_000L, -10, 0f, 1000f, f.bits, f.frame)
            other.getOrNull(i)?.let { assertEquals("HB9XYZ: DL0XYZ SNR -12", m.add(it.speed, i * 15_000L, -3, 0f, 1060f, it.bits, it.frame)!!.text.trim()) }
        }
        // the middle of a message only: it begins and goes on with a gap
        val late = Js8Messages(text)
        assertEquals("… HELLO MAX, NAME I", late.add(long[1].speed, 15_000, -10, 0f, 1000f, long[1].bits, long[1].frame)!!.text)
        val o = late.add(long[3].speed, 45_000, -5, 0f, 1002f, long[3].bits, long[3].frame)!!
        assertEquals("… HELLO MAX, NAME I… C-7300 AT 50", o.text.trimEnd())
        assertEquals(15_000L, o.start)
        assertEquals(-5, o.snr)
        // long after it something new begins
        assertEquals(300_000L, late.add(long[4].speed, 300_000, -5, 0f, 1000f, long[4].bits, long[4].frame)!!.start)
        // another speed or another frequency is another station
        assertEquals(315_000L, late.add(long[2].speed, 315_000, -5, 0f, 1010f, long[2].bits, long[2].frame)!!.start)
    }

    @Test fun runnerShowsMessagesWhileTheyGrow() {
        val r = Ft8Runner(CoroutineScope(Dispatchers.Unconfined), { words }) { 0 }
        val f = message("HELLO MAX, NAME IS HANS. RIG IS IC-7300 AT 50 WATTS").second
        r.home = 48.5 to 9.0
        r.mode = Ft8Mode.JS8
        fun line(i: Int, x: Sent, hz: Int) = "-10|0.1|$hz|${x.speed.id}|${i * 15_000L}|${x.bits}|${x.frame}"
        val cq = message("CQ CQ CQ JN47").second.single()
        assertEquals(2, r.handle("0\n${line(0, f[0], 1500)}\n${line(0, cq, 700)}\nbroken|line\n"))
        assertEquals(listOf(700, 1500), r.messages.value.map { it.freq })
        assertFalse(r.messages.value[1].done)
        assertEquals(110.0, r.messages.value[0].distanceKm!!, 40.0)
        val id = r.messages.value[1].id
        for (i in 1 until f.size) assertEquals(1, r.handle("${i * 15_000L}\n${line(i, f[i], 1500)}\n"))
        assertEquals(2, r.messages.value.size)
        val m = r.messages.value[1]
        assertEquals(id, m.id)
        assertTrue(m.done)
        assertEquals("HB9XYZ: DL0XYZ  HELLO MAX, NAME IS HANS. RIG IS IC-7300 AT 50 WATTS", m.text)
        // both messages came from one station: counted once each, not once per frame
        assertEquals(listOf(2), r.stations.value.map { it.count })
        assertEquals("JN47", r.stations.value.single().grid)
        assertEquals(60_000L, r.stations.value.single().lastHeard)
        assertEquals(-1, r.handle(""))
    }

    private companion object {
        val words by lazy { File("src/main/assets/js8words.txt").readText() }
        val text by lazy { Js8Text(Js8Words { words }) }
    }
}
