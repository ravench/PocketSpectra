// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * OliviaDecoder on audio made here (tests/run_all.sh olivia runs the radio path with a transmitter in
 * Python): text of both modes, tuning error, other sample rate; noise gives no text.
 */
class OliviaDecoderTest {
    private fun audio(text: String, tones: Int, bw: Double, contestia: Boolean = false, off: Double = 0.0, rate: Int = 8000): FloatArray {
        val bits = tones.countTrailingZeroBits()
        val block = if (contestia) 32 else 64
        val chars = text.map { c ->
            when {
                !contestia -> c.code
                c == ' ' -> 59
                c == '\n' -> 60
                else -> c.code - 32
            }
        }.let { it + List((bits - it.size % bits) % bits) { 0 } }
        val tone = chars.chunked(bits).flatMap { five ->
            (0 until block).map { t ->
                var v = 0
                five.forEachIndexed { f, c ->
                    val code = if (contestia) 0xEDB88320L shr (5 * f + t) % 32 else (-0x1da8192fd6ea8b14L).ushr((13 * f + t) % 64)
                    val neg = ((c % block) and t.inv()).countOneBits() + c / block + (code and 1).toInt()
                    v = v or ((neg and 1) shl (f + t) % bits)
                }
                v xor (v shr 1)
            }
        }
        val spacing = bw / tones
        val n = rate / spacing
        val x = FloatArray(((tone.size + block * 0.7) * n).toInt())
        val rnd = java.util.Random(5)
        tone.forEachIndexed { k, s ->
            val f = 1000 + off + (s - (tones - 1) / 2.0) * spacing
            val phase = rnd.nextDouble() * 6
            for (i in 0 until (2 * n).toInt()) x[(k * n).toInt() + i] += (0.4 * (0.5 - 0.5 * cos(PI * i / n)) * sin(2 * PI * f * i / rate + phase)).toFloat()
        }
        for (i in x.indices) x[i] += (0.02 * rnd.nextGaussian()).toFloat()
        return x
    }

    private fun decode(x: FloatArray, tones: Int, bw: Double, contestia: Boolean = false, rate: Int = 8000): Pair<String, OliviaDecoder> {
        val d = OliviaDecoder(rate.toDouble()).apply { configure(tones, bw, contestia) }
        val sb = StringBuilder()
        for (i in x.indices step 1024) {
            d.process(x, i, minOf(1024, x.size - i))
            sb.append(d.takeText())
        }
        return sb.toString() to d
    }

    @Test fun constant() = assertEquals(java.lang.Long.parseUnsignedLong("E257E6D0291574EC", 16), -0x1da8192fd6ea8b14L)

    @Test fun oliviaKinds() {
        val text = "CQ de DL0XYZ (73) = \"QSO\"?\n"
        for ((tones, bw) in listOf(8 to 250.0, 16 to 500.0, 32 to 1000.0, 4 to 1000.0)) assertEquals("$tones/$bw", text, decode(audio(text, tones, bw), tones, bw).first)
    }

    @Test fun contestia() {
        val text = "CQ DE DL0XYZ (73) = \"QSO\"?\n"
        assertEquals(text, decode(audio(text, 16, 500.0, true), 16, 500.0, true).first)
    }

    @Test fun offTuneIsFound() {
        for (off in listOf(-80.0, 55.0)) {
            val (got, d) = decode(audio("CQ de DL0XYZ", 16, 500.0, off = off), 16, 500.0)
            assertEquals("CQ de DL0XYZ", got)
            assertEquals(off, d.signalHz(), 8.0)
        }
    }

    @Test fun otherSampleRate() {
        assertEquals("CQ de DL0XYZ", decode(audio("CQ de DL0XYZ", 32, 1000.0, rate = 44100), 32, 1000.0, rate = 44100).first)
    }

    @Test fun upperHalfAndBackspace() {
        assertEquals("ü ab", decode(audio("\u007f\u007c ax\bb", 8, 500.0), 8, 500.0).first)
    }

    @Test fun noiseGivesNoText() {
        val rnd = java.util.Random(31)
        val (got, d) = decode(FloatArray(8000 * 120) { (0.3 * rnd.nextGaussian()).toFloat() }, 8, 500.0)
        assertEquals("", got)
        assertTrue(!d.open())
    }
}
