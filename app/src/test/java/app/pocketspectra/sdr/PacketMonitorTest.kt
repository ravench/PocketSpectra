// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Packet monitor of the APRS runner: frames of both speeds, stations from 9600 Bd, pause, clear. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PacketMonitorTest {
    private fun runner() = AprsRunner(ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.Unconfined))

    private fun addr(call: String, ssid: Int = 0, flag: Boolean = false, last: Boolean = false): String =
        (call.padEnd(6).map { it.code shl 1 } + (0x60 or (if (flag) 0x80 else 0) or (ssid shl 1) or (if (last) 1 else 0)))
            .joinToString("") { "%02X".format(it) }

    private fun hex(s: String) = s.toByteArray().joinToString("") { "%02X".format(it) }

    private val position = addr("APRS") + addr("N0CALL", 9) + addr("DB0XYZ", 0, flag = true, last = true) + "03F0" + hex("!4903.50N/07201.75W-Test 9600")
    private val rr = addr("DB0XYZ", 7, flag = true) + addr("N0CALL", last = true) + "71"

    /** An object its sender withdraws leaves the list and the map; the sender's other objects stay. */
    @Test fun killedObjectLeavesTheList() {
        val r = runner()
        r.handleLine("APRS: DL3ABC>APRS:;LEADER   *092345z4903.50N/07201.75W>Treffpunkt")
        r.handleLine("APRS: DL3ABC>APRS:;START    *092345z4904.50N/07201.75W>Start")
        assertEquals(setOf("LEADER", "START"), r.stations.value.map { it.call }.toSet())
        assertTrue(r.tracks.value.containsKey("LEADER"))
        r.handleLine("APRS: DL3ABC>APRS:;LEADER   _092345z4903.50N/07201.75W>Treffpunkt")
        assertEquals(listOf("START"), r.stations.value.map { it.call })
        assertEquals(false, r.tracks.value.containsKey("LEADER"))
        assertEquals(3, r.packets.value)
    }

    @Test fun fastFramesFillMonitorAndStations() {
        val r = runner()
        r.handleFrame(position)
        r.handleFrame(rr)
        val f = r.frames.value
        assertEquals(2, f.size)
        assertEquals("RR R3 P", f[0].summary)  // newest first
        assertEquals("UI", f[1].type)
        assertEquals("DB0XYZ*", f[1].path)
        assertTrue(f[0].id != f[1].id && f.all { it.baud == 9600 && it.time > 0 })
        // the APRS frame is a station exactly as from 1200 Bd, the RR frame is not
        assertEquals(1, r.packets.value)
        val s = r.stations.value.single()
        assertEquals("N0CALL-9", s.call)
        assertEquals(49.0583, s.lat!!, 1e-3)
        assertEquals("Test 9600", s.comment)
        assertEquals("DB0XYZ*", s.path)
    }

    @Test fun slowLinesFillMonitorToo() {
        val r = runner()
        r.handleLine("APRS: DL1ABC-9>APRS,WIDE1-1:!4903.50N/07201.75W-Test 123")
        r.handleLine("POCSAG1200: Address: 1 Function: 0")  // another decoder's line: ignored
        val f = r.frames.value.single()
        assertEquals("DL1ABC-9", f.source)
        assertEquals("APRS", f.dest)
        assertEquals("WIDE1-1", f.path)
        assertEquals("UI", f.type)
        assertEquals(1200, f.baud)
        assertEquals("!4903.50N/07201.75W-Test 123", f.text)
        assertEquals("DL1ABC-9", r.stations.value.single().call)
        // the same frame from both speeds gives the same station
        val fast = runner()
        fast.handleFrame(addr("APRS") + addr("DL1ABC", 9) + addr("WIDE1", 1, last = true) + "03F0" + hex("!4903.50N/07201.75W-Test 123"))
        assertEquals(r.stations.value.single().copy(lastSeen = 0), fast.stations.value.single().copy(lastSeen = 0))
    }

    /** An FX.25 packet holds the plain frame, which multimon-ng or HfPacketDecoder reports as well: listed and counted once, marked. */
    @Test fun fx25AndItsPlainFrameCountOnce() {
        val ui = addr("APRS") + addr("DL1ABC", 9) + addr("WIDE1", 1, last = true) + "03F0" + hex("!4903.50N/07201.75W-Test 123")
        val line = "APRS: DL1ABC-9>APRS,WIDE1-1:!4903.50N/07201.75W-Test 123"
        for (plainFirst in listOf(true, false)) {
            val r = runner()
            if (plainFirst) r.handleLine(line)
            r.handleFrame("$ui F 4", 1200)
            if (!plainFirst) r.handleLine(line)
            val f = r.frames.value.single()
            assertEquals("FX.25" to 4, f.fec to f.fixed)
            assertEquals(1, r.packets.value)
            assertEquals(1, r.stations.value.single().packets)
            // the next one of the same text is another packet
            r.handleLine(line)
            assertEquals(2, r.frames.value.size)
        }
        // 300 Bd: both as frames
        val hf = runner()
        hf.handleFrame(rr, 300)
        hf.handleFrame("$rr F 0", 300)
        assertEquals("FX.25", hf.frames.value.single().fec)
        // IL2P holds no plain frame, and at 9600 Bd the engine has sorted it out: nothing is taken away
        val r = runner()
        r.handleFrame(rr, 300)
        r.handleFrame("$rr C 1", 300)
        assertEquals(listOf("IL2P+CRC", null), r.frames.value.map { it.fec })
        val fast = runner()
        fast.handleFrame(rr)
        fast.handleFrame("$rr F 1")
        assertEquals(2, fast.frames.value.size)
    }

    @Test fun pauseClearAndLimit() {
        val r = runner()
        r.handleFrame(rr)
        r.setPaused(true)
        r.handleFrame(position)
        assertEquals(1, r.frames.value.size)     // not listed while held ...
        assertEquals(1, r.stations.value.size)   // ... but the station is still taken
        r.setPaused(false)
        r.handleFrame(rr)
        assertEquals(2, r.frames.value.size)
        r.clearFrames()
        assertTrue(r.frames.value.isEmpty())
        assertEquals(1, r.stations.value.size)   // clearing the monitor keeps the stations
        repeat(520) { r.handleFrame(rr) }
        assertEquals(500, r.frames.value.size)
        assertEquals(r.frames.value.size, r.frames.value.map { it.id }.toSet().size)
    }

    @Test fun damagedInputIsIgnored() {
        val r = runner()
        r.handleFrame("")
        r.handleFrame("zz")
        r.handleFrame(position.take(21))
        r.handleFrame(addr("APRS") + addr("N0CALL", last = true))
        // APRS text that is no position still lists the frame
        r.handleFrame(addr("APRS") + addr("N0CALL", last = true) + "03F0" + "FF00FE")
        assertEquals(1, r.frames.value.size)
    }
}
