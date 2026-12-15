// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

/**
 * What a tuner's gain steps really give, for the app's gain control ([AutoGain]): the gain of each
 * step relative to the lowest one (0.1 dB), where it was measured, else the nominal value.
 *
 * The nominal steps librtlsdr reports for the R820T are the sums of its LNA and mixer tables; on a
 * stick they have little to do with what the steps do. Measured on an R820T stick (145.1 MHz,
 * 240 kS/s, two steady carriers that agreed within 0.3 dB at every step): the whole range is 44 dB,
 * not 49.6; real steps run from -1.4 to +3.7 dB (nominal +0.9 is +3.2, nominal +4.0 is +1.6), and
 * three steps go down (15.7 -> 16.6, 40.2 -> 42.1, 48.0 -> 49.6). One stick, one frequency.
 *
 * The control moves on the [ladder]: the steps that are more sensitive than every lower one. A step
 * that gives no more than a lower one only costs headroom, so it is skipped; on the R820T that is
 * 16.6, 42.1 and 49.6 dB (the top step is 48.0 dB there).
 */
class GainScale private constructor(val name: String, private val table: Map<Int, Int>?) {
    /** Real gain of [step] (0.1 dB, relative to the tuner's lowest step), never less than a lower step's. */
    fun real(step: Int): Int {
        val t = table ?: return step
        envelope[step]?.let { return it }
        // a step not in the table (not expected: [forTuner] checks the list): the nearest measured one, nominally shifted
        val k = t.keys.minBy { kotlin.math.abs(it - step) }
        return envelope.getValue(k) + (step - k)
    }

    private val envelope: Map<Int, Int> = table?.let { t ->
        var top = Int.MIN_VALUE
        t.keys.sorted().associateWith { k -> maxOf(top, t.getValue(k)).also { top = it } }
    } ?: emptyMap()

    /** The steps the control moves on, ascending: each more sensitive than every lower one. Never empty for a non-empty [gains]. */
    fun ladder(gains: List<Int>): List<Int> {
        val out = ArrayList<Int>(gains.size)
        var top = Int.MIN_VALUE
        for (g in gains.distinct().sorted()) {
            val r = real(g)
            if (r > top) { out += g; top = r }
        }
        return out
    }

    /** The highest step of [ladder] whose real gain is at most [realTenth], the lowest step if there is none. */
    fun atOrBelow(ladder: List<Int>, realTenth: Int): Int = ladder.lastOrNull { real(it) <= realTenth } ?: ladder.first()

    override fun toString() = name

    companion object {
        /** Nominal steps: what the tuner reports is what it gives (tuners without a measurement). */
        val NOMINAL = GainScale("nominal", null)

        /** The R820T measured as described above: nominal step -> real gain (0.1 dB). */
        val R820T = GainScale(
            "R820T",
            mapOf(
                0 to 0, 9 to 32, 14 to 43, 27 to 53, 37 to 70, 77 to 86, 87 to 93, 125 to 104, 144 to 137, 157 to 148,
                166 to 134, 197 to 171, 207 to 182, 229 to 216, 254 to 229, 280 to 264, 297 to 275, 328 to 311, 338 to 328,
                364 to 335, 372 to 351, 386 to 358, 402 to 372, 421 to 365, 434 to 388, 439 to 422, 445 to 424, 480 to 445,
                496 to 440,
            ),
        )

        /**
         * The scale for the stick the engine describes as [info] ("…, Tuner R820T") with the steps
         * [gains]. Only the R820T is measured; the R828D (same driver tables, other silicon) and the
         * other tuners keep their nominal steps until a measurement exists. A step list that does not
         * match the table (another server or driver) keeps the nominal steps too.
         */
        fun forTuner(info: String, gains: List<Int>): GainScale =
            if (info.contains("Tuner R820T") && gains.isNotEmpty() && gains.all { it in R820T.table!! }) R820T else NOMINAL
    }
}
