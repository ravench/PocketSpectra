// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * MfskReceiver on audio made here (tests/run_all.sh mfsk runs the radio path with a transmitter in
 * Python): text of the kinds, tuning error, a picture after its announcement; noise gives no text.
 */
class MfskDecoderTest {
    private val codes = mapOf(
        '\r' to 0xAC, '\n' to 0x7A0, '\u0002' to 0x768, '\u0004' to 0x770, ' ' to 0x004, ':' to 0x1EC, ';' to 0x1F8, '0' to 0x0E0, '2' to 0x140, '4' to 0x174,
        'C' to 0x0D4, 'D' to 0x0DC, 'E' to 0x0B8, 'P' to 0x0EC, 'Q' to 0x1B0, 'c' to 0x038, 'i' to 0x018, 'x' to 0x074,
    )

    /** Frequencies, one for each sample at 8 kHz, off the middle; [pic]: a picture's values follow the text. */
    private fun over(text: String, kind: Int, pic: IntArray? = null): DoubleArray {
        val len = when (kind) { 8 -> 1024; 16 -> 512; 32 -> 256; else -> 128 }
        val bits = if (kind == 8) 5 else 4
        val depth = if (kind == 8) 5 else 10
        val tones = 1 shl bits
        val sent = ArrayList<Int>()
        var reg = 0
        fun bit(b: Int) {
            reg = (reg shl 1 or b) and 127
            sent += (reg and 0x6d).countOneBits() and 1
            sent += (reg and 0x4f).countOneBits() and 1
        }
        repeat(40) { bit(0) }
        for (c in "\r\u0002\r$text" + if (pic == null) "\r\u0004\r" else "") for (b in codes.getValue(c).toString(2)) bit(b - '0')
        bit(1)
        repeat(if (kind == 64) 180 else 107) { bit(0) }
        val f = ArrayList<Double>()
        for (t in 0 until sent.size / bits) {
            var v = 0
            for (i in 0 until bits) v = v * 2 + (sent.getOrNull((t - depth * i) * bits + i) ?: 0)
            var tone = v
            for (s in listOf(1, 2, 4)) tone = tone xor (tone shr s)
            repeat(len) { f += (tone - (tones - 1) / 2.0) * 8000 / len }
        }
        if (pic != null) {
            val width = (tones - 1) * 8000.0 / len
            repeat(352) { f += -width / 2 }
            for (p in pic) repeat(8) { f += (p - 128) * width / 256 }
        }
        return f.toDoubleArray()
    }

    private fun audio(f: DoubleArray, off: Double = 0.0, seconds: Int = 4): FloatArray {
        val rnd = java.util.Random(5)
        var phase = 0.0
        return FloatArray(f.size + (seconds + 1) * 8000) { i ->
            val k = i - 8000
            phase += 2 * PI * (1000 + off + (f.getOrNull(k) ?: 0.0)) / 8000
            ((if (k in f.indices) 0.4 * sin(phase) else 0.0) + 0.02 * rnd.nextGaussian()).toFloat()
        }
    }

    private fun decode(x: FloatArray, vararg kinds: Int, watch: (MfskReceiver, String) -> Unit = { _, _ -> }): String {
        val d = MfskReceiver(8000.0)
        if (kinds.isNotEmpty()) d.configure(*kinds)
        val sb = StringBuilder()
        for (i in x.indices step 1024) {
            d.process(x, i, minOf(1024, x.size - i))
            val new = d.takeText()
            sb.append(new)
            watch(d, new)
        }
        return sb.toString()
    }

    @Test fun kindIsFound() {
        for (kind in listOf(16, 32, 64)) {
            var seen = 0
            assertEquals("CQ CQ\nDE", decode(audio(over("CQ CQ\nDE", kind))) { d, new -> if (new.isNotEmpty()) seen = d.kind() })
            assertEquals(kind, seen)
        }
    }

    @Test fun mfsk8() = assertEquals("CQ DE", decode(audio(over("CQ DE", 8)), 8))

    @Test fun offTuneIsFound() {
        for (off in listOf(-45.0, 60.0)) {
            var hz = 0.0
            assertEquals("CQ CQ", decode(audio(over("CQ CQ", 32), off)) { d, new -> if (new.isNotEmpty()) hz = d.signalHz() })
            assertEquals(off, hz, 2.0)
        }
    }

    @Test fun picture() {
        val w = 40
        val h = 20
        val sent = IntArray(w * h * 3) { i -> val x = i % w; val y = i / w / 3; when (i / w % 3) { 0 -> x * 6; 1 -> y * 12; else -> 255 - x * 6 } }
        var live = false
        var got: MfskDecoder.Picture? = null
        val text = decode(audio(over("Pic:40x20C;", 64, sent))) { d, _ ->
            live = live || d.livePicture() != null
            d.takePicture()?.let { p -> got = p }
        }
        assertEquals("Pic:40x20C;", text)
        assertTrue(live)
        val p = got
        assertNotNull(p)
        assertEquals(h, p!!.lines())
        var sum = 0.0
        for (i in sent.indices) {
            val c = p.argb[i / w / 3 * w + i % w] shr (16 - 8 * (i / w % 3)) and 255
            sum += (c - sent[i]) * (c - sent[i])
        }
        assertTrue("${sum / sent.size}", sum / sent.size < 30 * 30)
    }

    @Test fun pictureEndedByHandIsKept() {
        val d = MfskReceiver(8000.0)
        val x = audio(over("Pic:40x20C;", 64, IntArray(2400) { 200 }))
        var i = 0
        while (i < x.size && (d.livePicture()?.lines() ?: 0) < 5) {
            d.process(x, i, minOf(512, x.size - i))
            i += 512
        }
        d.endPicture()
        assertNull(d.livePicture())
        assertTrue(d.takePicture()!!.lines() in 5..12)
    }

    @Test fun noiseGivesNoText() {
        val rnd = java.util.Random(31)
        assertEquals("", decode(FloatArray(8000 * 120) { (0.3 * rnd.nextGaussian()).toFloat() }))
    }
}
