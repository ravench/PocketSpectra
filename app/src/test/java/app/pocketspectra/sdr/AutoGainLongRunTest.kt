// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The gain control over hours of traffic, as a user leaves the app running: the band's own gain
 * must not be pinned low by strong overs, nor carried low into the next start, while a station
 * that is strong every time still does not make the gain go up and down with each over. Each
 * scenario prints one line of numbers (time-weighted gain, changes per hour, clipped time).
 */
class AutoGainLongRunTest {
    /** R820T/R828D (librtlsdr). */
    private val gains = listOf(0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328, 338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496)
    private val noise = -72.0

    private fun erfc(x: Double): Double {
        val t = 1 / (1 + 0.3275911 * x)
        val y = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))))
        return y * exp(-x * x)
    }

    /** What the engine measures at [gainTenth]: band noise and [signals] at the antenna (dB, 0 dB gain = dBFS), the ADC's own floor at -55 dBFS. */
    private fun reading(gainTenth: Int, signals: List<Double>, noiseDb: Double = noise): DoubleArray {
        val g = gainTenth / 10.0
        var pow = 10.0.pow((noiseDb + g) / 10) + 10.0.pow(-5.5)
        for (s in signals) pow += 10.0.pow((s + g) / 10)
        val clip = minOf(0.5, erfc(1 / sqrt(pow)))
        return doubleArrayOf(clip, minOf(10 * log10(pow), -1.0), 360_000.0)
    }

    /** One run's numbers. [weakMeanDb]: time-weighted gain over [weakFrom, end) (only weak traffic there). */
    private data class Result(
        val meanDb: Double, val weakMeanDb: Double, val endDb: Double, val bandDb: Double,
        val changesPerHour: Double, val clippedShare: Double, val recoveredAfterS: Long?,
    )

    /**
     * Runs [scene] (antenna signals at a time) for [hours] from [startGain], one reading every 150 ms.
     * [weakFrom]: from then on only weak traffic, for [Result.weakMeanDb]; [recoverTo]: the gain
     * whose reaching after [weakFrom] is [Result.recoveredAfterS].
     */
    private fun run(
        name: String, p: AutoGain.Profile, hours: Double, startGain: Int = p.startTenthDb,
        weakFrom: Long = Long.MAX_VALUE, recoverTo: Int = Int.MAX_VALUE, noiseAt: (Long) -> Double = { noise },
        scene: (t: Long) -> List<Double>,
    ): Result {
        val ag = AutoGain(p).also { it.acquire(0) }
        var gain = AutoGain.nearest(gains, startGain)
        var t = 0L
        val end = (hours * 3_600_000).toLong()
        var sum = 0.0; var n = 0
        var weakSum = 0.0; var weakN = 0
        var changes = 0; var clipped = 0
        var recovered: Long? = null
        while (t < end) {
            t += 150
            val r = reading(gain, scene(t), noiseAt(t))
            if (r[0] > p.clipDown) clipped++
            ag.step(r, t, gains, gain)?.let { gain = it; changes++ }
            sum += gain; n++
            if (t >= weakFrom) { weakSum += gain; weakN++ }
            if (t >= weakFrom && recovered == null && gain >= recoverTo) recovered = (t - weakFrom) / 1000
        }
        val res = Result(
            sum / n / 10, if (weakN > 0) weakSum / weakN / 10 else Double.NaN, gain / 10.0, (ag.bandTenth ?: 0) / 10.0,
            changes / hours, clipped.toDouble() / n, recovered,
        )
        println("LONGRUN | $name | mean ${"%.1f".format(res.meanDb)} dB | weak-only mean ${"%.1f".format(res.weakMeanDb)} dB | end ${res.endDb} dB | band ${res.bandDb} dB | ${"%.1f".format(res.changesPerHour)} changes/h | clipped ${"%.2f".format(res.clippedShare * 100)} % | back after ${res.recoveredAfterS ?: "-"} s")
        return res
    }

    /** The gain acquisition finds for the quiet band of [p]: the band's own gain. */
    private fun quietGain(p: AutoGain.Profile): Int {
        val ag = AutoGain(p).also { it.acquire(0) }
        var gain = AutoGain.nearest(gains, p.startTenthDb)
        var t = 0L
        while (t < 30_000) { t += 150; ag.step(reading(gain, emptyList()), t, gains, gain)?.let { gain = it } }
        return gain
    }

    /** Overs as (start, end, level) from [from] to [until]. */
    private fun traffic(seed: Int, from: Long, until: Long, len: LongRange, gap: LongRange, level: (Random) -> Double): List<Triple<Long, Long, Double>> {
        val r = Random(seed)
        val o = mutableListOf<Triple<Long, Long, Double>>()
        var t = from
        while (t < until) {
            val l = r.nextLong(len.first, len.last + 1)
            o += Triple(t, t + l, level(r))
            t += l + r.nextLong(gap.first, gap.last + 1)
        }
        return o
    }

    private fun List<Triple<Long, Long, Double>>.at(t: Long): List<Double> = firstOrNull { t >= it.first && t < it.second }?.let { listOf(it.third) } ?: emptyList()

    /** A quiet band and one's own handheld for 5 s every 3 minutes (-30 dB): the weak stations in between keep the band's gain. */
    @Test
    fun quietBandWithBursts() {
        val p = AutoGain.ANALOG
        val band = quietGain(p)
        val r = run("quiet band + handheld -30 dB 5 s every 3 min, 2 h", p, 2.0) { t -> if ((t % 180_000) in 60_000 until 65_000) listOf(-30.0) else emptyList() }
        assertTrue("band's own gain kept: ${r.bandDb}", r.bandDb * 10 >= band - 20)
        assertTrue("changes per hour ${r.changesPerHour}", r.changesPerHour <= 3 * 20 + 5)
        assertTrue("clipped ${r.clippedShare}", r.clippedShare <= 0.005)
    }

    /**
     * Strong long overs (-40 dB, 20 s every 2 minutes) for 30 minutes, then only a weak repeater
     * (-62 dB, 6 s every 50 s) for 2 hours: back at the band's own gain within the memory's lifetime
     * and a hold after the last strong over, and kept there while the weak traffic goes on.
     */
    @Test
    fun strongOversThenWeakTraffic() {
        val p = AutoGain.ANALOG
        val band = quietGain(p)
        val strongEnd = 1_800_000L
        val r = run("strong -40 dB overs 30 min, then weak -62 dB every 50 s, 2.5 h", p, 2.5, weakFrom = strongEnd, recoverTo = band - 20) { t ->
            if (t < strongEnd && t % 120_000 < 20_000) listOf(-40.0) else if (t >= strongEnd && t % 50_000 < 6_000) listOf(-62.0) else emptyList()
        }
        val bound = (AutoGain.MEMORY_MS + p.holdMs + 30_000) / 1000
        assertTrue("back after ${r.recoveredAfterS} s, bound $bound s", r.recoveredAfterS != null && r.recoveredAfterS <= bound)
        assertTrue("weak-only mean ${r.weakMeanDb} dB against the band's ${band / 10.0}", r.weakMeanDb >= band / 10.0 - 4.0)
        assertTrue("end ${r.endDb}", r.endDb * 10 >= band - 20)
        assertTrue("changes per hour ${r.changesPerHour}", r.changesPerHour <= 12)
    }

    /** Weak traffic every 40-120 s after strong overs: never pins the gain (the 1.17.1 control stayed at 29.7 dB for good). */
    @Test
    fun weakTrafficIntervals() {
        val p = AutoGain.ANALOG
        val band = quietGain(p)
        for (iv in listOf(40_000L, 55_000L, 90_000L)) for (wl in listOf(-62.0, -70.0)) {
            val strongEnd = 1_800_000L
            val r = run("strong overs 30 min, then weak $wl dB 6 s every ${iv / 1000} s, 3 h", p, 3.0, weakFrom = strongEnd, recoverTo = band - 20) { t ->
                if (t < strongEnd && t % 120_000 < 20_000) listOf(-40.0) else if (t >= strongEnd && t % iv < 6_000) listOf(wl) else emptyList()
            }
            assertTrue("$iv/$wl: back after ${r.recoveredAfterS} s", r.recoveredAfterS != null && r.recoveredAfterS <= (AutoGain.MEMORY_MS + p.holdMs + 30_000) / 1000)
            assertTrue("$iv/$wl: end ${r.endDb}", r.endDb * 10 >= band - 20)
        }
    }

    /**
     * Acquired with a continuous station (-45 dB, 5 minutes), which then goes off the air; a
     * repeater (-55 dB, 4 s every 45 s) remains: the gain climbs above the acquired band gain step
     * by step as far as the repeater's overs stay inside the window. Overs inside the window do not
     * hold it down (the 1.17.1 control stopped where they reached the window's lower edge).
     */
    @Test
    fun stationGoneThenTraffic() {
        val p = AutoGain.ANALOG
        val fits = gains.last { -55.0 + it / 10.0 <= p.highDbfs }
        val gone = 300_000L
        val r = run("acquired on a -45 dB station that goes off after 5 min, then -55 dB every 45 s, 1 h", p, 1.0, weakFrom = gone, recoverTo = fits - 20) { t ->
            if (t < gone) listOf(-45.0) else if (t % 45_000 < 4_000) listOf(-55.0) else emptyList()
        }
        assertTrue("up after ${r.recoveredAfterS} s", r.recoveredAfterS != null && r.recoveredAfterS <= (2 * p.holdMs + 120_000) / 1000)
        assertTrue("end ${r.endDb}", r.endDb * 10 >= fits - 20)
        assertTrue("clipped ${r.clippedShare}", r.clippedShare <= 0.005)
    }

    /** One strong burst (-40 dB, 3 s), then only weak traffic: back within the memory's lifetime. */
    @Test
    fun oneBurstThenWeakTraffic() {
        val p = AutoGain.ANALOG
        val band = quietGain(p)
        val r = run("one -40 dB burst, then weak -62 dB every 30 s, 1 h", p, 1.0, weakFrom = 63_000, recoverTo = band - 20) { t ->
            if (t in 60_000 until 63_000) listOf(-40.0) else if (t > 63_000 && t % 30_000 < 4_000) listOf(-62.0) else emptyList()
        }
        assertTrue("back after ${r.recoveredAfterS} s", r.recoveredAfterS != null && r.recoveredAfterS <= (AutoGain.MEMORY_MS + p.holdMs) / 1000)
        assertTrue("end ${r.endDb}", r.endDb * 10 >= band - 20)
    }

    /**
     * A busy repeater: overs of 5-40 s, gaps of 2-30 s, stations at -35/-45/-60/-80 dB, 3 hours.
     * Strong stations are there most of the time; the gain may sit under the band's gain for them,
     * but must not move with each over, and the band's own gain is not lowered by them.
     */
    @Test
    fun busyRepeater() {
        for (p in listOf(AutoGain.ANALOG, AutoGain.DIGITAL_VOICE)) {
            val o = traffic(11, 10_000, 3 * 3_600_000L, 5_000L..40_000L, 2_000L..30_000L) { r -> listOf(-35.0, -45.0, -60.0, -80.0)[r.nextInt(4)] }
            val band = quietGain(p)
            val r = run("busy repeater -35/-45/-60/-80 dB (${p.name}), 3 h", p, 3.0) { t -> o.at(t) }
            assertTrue("${p.name}: changes per hour ${r.changesPerHour}", r.changesPerHour <= 45)
            assertTrue("${p.name}: clipped ${r.clippedShare}", r.clippedShare <= 0.01)
            if (p.bursts == null) assertTrue("${p.name}: band ${r.bandDb} against ${band / 10.0}", r.bandDb * 10 >= band - 30)
            // with the burst tracking the stored gain is what the overs allow: where the strongest fit, not lower
            else assertTrue("${p.name}: band ${r.bandDb}", r.bandDb * 10 >= gains.last { reading(it, listOf(-35.0))[0] <= p.clipDown } - 40)
        }
    }

    /** Air band: a strong tower (-35 dB) in a third of the overs, weak aircraft (-75 dB) in the rest, 3 hours. */
    @Test
    fun airband() {
        val p = AutoGain.ANALOG
        val o = traffic(17, 5_000, 3 * 3_600_000L, 3_000L..10_000L, 30_000L..90_000L) { r -> if (r.nextInt(3) == 0) -35.0 else -75.0 }
        val band = quietGain(p)
        val r = run("airband tower -35 dB + aircraft -75 dB, 3 h", p, 3.0) { t -> o.at(t) }
        assertTrue("band ${r.bandDb}", r.bandDb * 10 >= band - 20)
        // the tower comes back every few minutes: the gain waits where it fits (the memory), the aircraft are heard there
        assertTrue("mean ${r.meanDb} against ${band / 10.0}", r.meanDb >= band / 10.0 - 22)
        assertTrue("changes per hour ${r.changesPerHour}", r.changesPerHour <= 12)
        assertTrue("clipped ${r.clippedShare}", r.clippedShare <= 0.01)
    }

    /**
     * The next start from a low stored gain (15 dB) with traffic (-45 dB, 5 s every 40 s, one over
     * during the acquisition): the gain goes up within minutes to where that traffic stays inside
     * the window, the band's own gain with it (what is stored next).
     */
    @Test
    fun startFromStoredLowGainWithTraffic() {
        val p = AutoGain.ANALOG
        val fits = gains.last { -45.0 + it / 10.0 <= p.highDbfs }
        val r = run("start from stored 15 dB, -45 dB 5 s every 40 s, 10 min", p, 1.0 / 6, startGain = 150, weakFrom = 0, recoverTo = fits - 30) { t ->
            if (t < 4_000 || t % 40_000 < 5_000) listOf(-45.0) else emptyList()
        }
        assertTrue("up after ${r.recoveredAfterS} s", r.recoveredAfterS != null && r.recoveredAfterS <= 120)
        assertTrue("band ${r.bandDb}", r.bandDb * 10 >= fits - 30)
        // and without traffic straight to the band's own gain
        val q = run("start from stored 15 dB, quiet, 10 min", p, 1.0 / 6, startGain = 150) { emptyList() }
        assertTrue("quiet: ${q.endDb}", q.endDb * 10 >= quietGain(p) - 20)
    }

    /** Steady signals stay as they were: DAB+ with slow fading, ADS-B and the analog band with noise only. */
    @Test
    fun steadySignalsUntouched() {
        val dab = run("DAB+ -45 dB fading 3 dB, 2 h", AutoGain.DAB, 2.0) { t -> listOf(-45.0 + 3 * kotlin.math.sin(t / 20_000.0)) }
        assertTrue("DAB+ changes per hour ${dab.changesPerHour}", dab.changesPerHour <= 1)
        assertTrue("DAB+ clipped ${dab.clippedShare}", dab.clippedShare == 0.0)
        for (p in listOf(AutoGain.ADSB, AutoGain.ANALOG, AutoGain.PACKET)) {
            val r = run("noise only (${p.name}), 2 h", p, 2.0) { emptyList() }
            assertTrue("${p.name} changes per hour ${r.changesPerHour}", r.changesPerHour <= if (p.bursts == null) 1.0 else 2.0)
            if (p.bursts == null) assertTrue("${p.name} at the band's gain: ${r.endDb}", r.endDb * 10 == quietGain(p).toDouble())
            // the burst tracking takes the noise up to its ceiling, not over it
            else assertTrue("${p.name} noise under the ceiling: ${r.endDb}", reading((r.endDb * 10).toInt(), emptyList())[1] <= p.bursts!!.floorMaxDbfs)
        }
    }
}
