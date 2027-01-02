// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty

import app.pocketspectra.rtty.DominoDecoder.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * DominoDecoder on audio made here from symbols that fldigi's own modulators (dominoex.cxx, thor.cxx) sent for
 * the text below (tests/run_all.sh domino runs the radio path with a transmitter in Python): text and second text
 * of all kinds, tuning error, other sample rate; noise gives no text.
 */
class DominoDecoderTest {
    private val text = "CQ de DL0XYZ ü? 73"
    private val second = "JN47 xyz/P J"
    private val symbols = mapOf(
        Mode.DOMINO_11 to
            "6f92d1fb2d3c6f00b103e4b3f5f697901ed7c4f84cd4e84ec38849f49a4a95894c93884f806c592d1fd2d6f96f96f96f9",
        Mode.FEC_11 to
            "800048040a2276f2628baff726887480083e6c8b06d4c5241e4e55d98f8ad5fe188819afeeb709fcdc01ecdd2b48cf583e3f" +
            "54c3a39cd10b3db25e849c1a2fb8835fe5b07602b1cd36d127d1b2e8a4cbecca881dbcdca889db898ca8",
        Mode.THOR_16 to
            "000000000000000080808800884ccc048448a8c86248c64b60b6f2b9835d490366c4e168ccdecd28f08dc4e9b19a38c5d9cf" +
            "6e2bf45e8bd81bcb0278dea814ffa3847f429e61a2441fb359e8722ca85dbe669ac6b14b933b1d1b1bb9d6940ed386b9aa05" +
            "a85d2c",
        Mode.THOR_50X1 to
            "000000000000000080000808080080008080008088800088008880000080000880c4cc48c4cc8c8880040c4c08c0888c0448" +
            "080c888848c888c0684402224c2c8ec6a02ecea8262864ccaa2ec4244424a68468ad3e7b7b3176a141e437a1b25b1a958066" +
            "a4f4ad1854680b7ac2c53183a4897c41297c0d92b202b293a94a311a180b95a032a2b3ab79101a292bb5810391a08869313b" +
            "1a09969312b1a19968212a1a19968212a1a18868202a1a08868202a1a08868202a1a08868202a1a08868202a1a08868202a1" +
            "a088",
    )

    /** One tone per symbol, 2 to 17 tones up from the last one, around the end. */
    private fun audio(m: Mode, off: Double = 0.0, rate: Int = 8000, noise: Double = 0.02): FloatArray {
        val spacing = m.bandwidth() / 18
        val steps = symbols.getValue(m).map { it.digitToInt(16) }
        val rnd = java.util.Random(5)
        val n = rate / m.baud
        val lead = rate / 2
        val x = FloatArray(lead + ((steps.size + 120) * n).toInt()) { (noise * rnd.nextGaussian()).toFloat() }
        var tone = 0
        var phase = 0.0
        steps.forEachIndexed { k, s ->
            tone = (tone + 2 + s) % 18
            for (i in (k * n).toInt() until ((k + 1) * n).toInt()) {
                phase += 2 * PI * (1000 + off + (tone - 8.5) * spacing) / rate
                x[lead + i] += (0.4 * sin(phase)).toFloat()
            }
        }
        return x
    }

    private fun decode(x: FloatArray, m: Mode, rate: Int = 8000): Pair<String, DominoDecoder> {
        val d = DominoDecoder(rate.toDouble()).apply { configure(m) }
        val sb = StringBuilder()
        for (i in x.indices step 1024) {
            d.process(x, i, minOf(1024, x.size - i))
            sb.append(d.takeText())
        }
        return sb.toString() to d
    }

    private fun check(m: Mode, got: Pair<String, DominoDecoder>) {
        assertTrue("$m: ${got.first}", text in got.first)
        assertTrue("$m, second text: ${got.second.second()}", (if (m == Mode.FEC_11) second.uppercase() else second) in got.second.second())
    }

    @Test fun allKinds() {
        for (m in symbols.keys) check(m, decode(audio(m), m))
    }

    /** Again and again: the table of the convolutional code once came out wrong when the JVM had compiled its loop fully. */
    @Test fun sameTextWhenTheCodeRunsHot() {
        val x = audio(Mode.THOR_50X1)
        repeat(30) { check(Mode.THOR_50X1, decode(x, Mode.THOR_50X1)) }
    }

    @Test fun offTuneIsFound() {
        for ((m, off) in listOf(Mode.DOMINO_11 to -60.0, Mode.THOR_16 to 85.0)) {
            val got = decode(audio(m, off), m)
            check(m, got)
            assertEquals(off, got.second.signalHz(), 4.0)
        }
    }

    @Test fun otherSampleRate() = check(Mode.THOR_16, decode(audio(Mode.THOR_16, rate = 44100), Mode.THOR_16, 44100))

    @Test fun noiseGivesNoText() {
        val rnd = java.util.Random(31)
        val x = FloatArray(8000 * 120) { (0.3 * rnd.nextGaussian()).toFloat() }
        for (m in listOf(Mode.DOMINO_16, Mode.THOR_16)) {
            val (got, d) = decode(x, m)
            assertEquals("$m", "", got)
            assertEquals("$m", "", d.second())
            assertTrue(!d.open())
        }
    }
}
