// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** HellDecoder on audio made here (tests/run_all.sh hell runs the radio path and reads whole texts). */
class HellDecoderTest {
    private val rate = 8000

    /** Every fourth column black from the third to the eighth half dot. */
    private fun audio(mode: HellDecoder.Mode, seconds: Int, off: Double = 0.0): FloatArray {
        val rnd = java.util.Random(3)
        var phase = 0.0
        return FloatArray(seconds * rate) { i ->
            val t = i.toDouble() / rate * mode.columns
            val black = t.toInt() % 4 == 2 && (t % 1 * 14).toInt() in 2..7
            phase += 2 * PI * (1000 + off + if (black) -mode.shift / 2 else mode.shift / 2) / rate
            ((if (black || mode.shift > 0) 0.4 * sin(phase) else 0.0) + 0.01 * rnd.nextGaussian()).toFloat()
        }
    }

    /** Printed columns after the first seconds, as "#" and "." with the decoder's delay taken out. */
    private fun decode(x: FloatArray, mode: HellDecoder.Mode, inverted: Boolean = false, squelch: Boolean = true): List<ByteArray> {
        val d = HellDecoder(rate.toDouble()).apply { configure(mode, inverted); setSquelch(squelch) }
        d.process(x, 0, x.size)
        return d.takeColumns().toList().chunked(HellDecoder.ROWS).map { it.toByteArray() }
    }

    private fun share(columns: List<ByteArray>) = columns.sumOf { c -> c.count { (it.toInt() and 255) > 127 } }.toDouble() / (columns.size * HellDecoder.ROWS)

    @Test fun blackAndWhite() {
        for (m in listOf(HellDecoder.Mode.FELD, HellDecoder.Mode.FSK105, HellDecoder.Mode.FSK245, HellDecoder.Mode.HELL80)) {
            val c = decode(audio(m, 20), m)
            assertTrue("$m ${c.size}", c.size > 18 * m.columns)
            val end = c.takeLast((8 * m.columns).toInt())
            // 6 of 4 x 14 half dots are black
            assertEquals(m.name, 6 / 56.0, share(end), 0.035)
            // one stroke in four columns, the same place every time
            val inked = end.map { k -> k.count { (it.toInt() and 255) > 127 } }
            assertEquals(m.name, inked.dropLast(4), inked.drop(4).let { it }.zip(inked.dropLast(4)).map { (a, b) -> if (kotlin.math.abs(a - b) <= 2) b else a })
        }
    }

    @Test fun invertedSwapsBlackAndWhite() {
        val m = HellDecoder.Mode.FSK245
        assertEquals(50 / 56.0, share(decode(audio(m, 20), m, inverted = true).takeLast(140)), 0.035)
    }

    @Test fun offTuneIsFollowed() {
        val d = HellDecoder(rate.toDouble())
        val x = audio(HellDecoder.Mode.FELD, 10, off = 35.0)
        d.process(x, 0, x.size)
        assertTrue(d.signal())
        assertEquals(35.0, d.offsetHz(), 8.0)
    }

    @Test fun noiseIsPrintedOnlyWithoutSquelch() {
        val rnd = java.util.Random(31)
        val x = FloatArray(rate * 60) { (0.3 * rnd.nextGaussian()).toFloat() }
        assertEquals(0, decode(x, HellDecoder.Mode.FELD).size)
        assertEquals(0, decode(x, HellDecoder.Mode.FSK105).size)
        assertEquals(60 * 17.5, decode(x, HellDecoder.Mode.FELD, squelch = false).size.toDouble(), 2.0)
    }
}
