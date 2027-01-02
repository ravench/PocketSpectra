// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Mt63Decoder on audio made here (tests/run_all.sh mt63 runs the radio path with a transmitter in
 * Python): text at every bandwidth and interleave, tuning error, other sample rate; noise gives no text.
 */
class Mt63DecoderTest {
    private val shape = doubleArrayOf(0.2487825, 0.416434, 0.210799, 0.045966, 0.034483, 0.043677, 0.010955, -0.004581, -0.005125, -0.001095, 0.000101, -0.000407)

    private fun audio(codes: List<Int>, bw: Int, long: Boolean, off: Double = 0.0, rate: Int = 8000): FloatArray {
        val length = if (long) 64 else 32
        val chars = List(length) { 0 } + codes + List(length) { 0 }
        val spacing = bw / 64.0
        val win = (4 / spacing * rate).toInt()
        val symbol = 100 * rate / bw
        val envelope = DoubleArray(win) { t -> 0.02 * shape.indices.sumOf { k -> shape[k] * cos(2 * PI * k * (t - win / 2) / win) } }
        val x = FloatArray((chars.size + 25) * symbol + win)
        val rnd = java.util.Random(5)
        var early = 0
        for (i in 0 until 64) {
            val step = 2 * PI * (1500 + off + (i - 32) * spacing) / rate
            var turn = if (rnd.nextBoolean()) 1 else -1
            val phase = rnd.nextDouble() * 6
            for (n in chars.indices) {
                val c = chars.getOrElse(n - (length - early) % length) { 0 }
                if ((((c % 64) and i.inv()).countOneBits() + c / 64) % 2 == 0) turn = -turn
                val at = n * symbol + (i and 1) * symbol / 2
                for (t in 0 until win) x[at + t] += (turn * envelope[t] * sin(step * (at + t) + phase)).toFloat()
            }
            early = (early + if (long) i + 1 else 4 + i % 4) % length
        }
        for (i in x.indices) x[i] += (0.01 * rnd.nextGaussian()).toFloat()
        return x
    }

    private fun codes(text: String) = text.map { it.code }

    private fun decode(x: FloatArray, bw: Int, long: Boolean, rate: Int = 8000): Pair<String, Mt63Decoder> {
        val d = Mt63Decoder(rate.toDouble()).apply { configure(bw, long) }
        val sb = StringBuilder()
        for (i in x.indices step 1024) {
            d.process(x, i, minOf(1024, x.size - i))
            sb.append(d.takeText())
        }
        return sb.toString() to d
    }

    @Test fun everyBandwidthAndInterleave() {
        val text = "CQ de DL0XYZ (73) = \"QSO\"?\n"
        for (bw in listOf(500, 1000, 2000)) for (long in listOf(false, true)) assertEquals("$bw $long", text, decode(audio(codes(text), bw, long), bw, long).first)
    }

    @Test fun offTuneIsFound() {
        for (off in listOf(-90.0, 47.0)) {
            val d = Mt63Decoder(8000.0)
            val x = audio(codes("CQ de DL0XYZ"), 1000, true, off)
            val end = x.size - 8000 * 3
            d.process(x, 0, end)
            assertEquals(off, d.signalHz(), 1.0)
            assertTrue(d.open())
            d.process(x, end, x.size - end)
            assertEquals("CQ de DL0XYZ", d.takeText())
        }
    }

    @Test fun otherSampleRate() {
        assertEquals("CQ de DL0XYZ", decode(audio(codes("CQ de DL0XYZ"), 2000, false, rate = 44100), 2000, false, rate = 44100).first)
    }

    @Test fun upperHalfAndBackspace() {
        // u umlaut as UTF-8 and as Latin-1, each byte after character 127; a letter taken back
        assertEquals("ü ü ab", decode(audio(listOf(127, 0x43, 127, 0x3C, 32, 127, 0x7C, 32) + codes("ax\bb"), 2000, false), 2000, false).first)
    }

    @Test fun noiseGivesNoText() {
        val rnd = java.util.Random(31)
        val (got, d) = decode(FloatArray(8000 * 120) { (0.3 * rnd.nextGaussian()).toFloat() }, 1000, true)
        assertEquals("", got)
        assertTrue(!d.open())
    }
}
