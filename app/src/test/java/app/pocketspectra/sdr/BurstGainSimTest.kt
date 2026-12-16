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
 * Bursty scenes over an hour, the window control (the profile without [AutoGain.Profile.bursts])
 * against the burst tracking, on the same simulated stick. Each scene prints one line per control:
 * time at the ADC's floor, clipped time, the gain the weak bursts met, changes per hour. What this
 * cannot show: whether a decoder gets the bursts (noise figure per step, intermodulation, the
 * effect of clipping on a modulation); that needs the stick.
 */
class BurstGainSimTest {
    private val gains = listOf(0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328, 338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496)
    private val adcFloor = -45.1

    private fun erfc(x: Double): Double {
        val t = 1 / (1 + 0.3275911 * x)
        val y = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))))
        return y * exp(-x * x)
    }

    private fun reading(gainTenth: Int, noiseDb: Double, signals: List<Double>): DoubleArray {
        val g = gainTenth / 10.0
        var pow = 10.0.pow((noiseDb + g) / 10) + 10.0.pow(adcFloor / 10)
        for (s in signals) pow += 10.0.pow((s + g) / 10)
        return doubleArrayOf(minOf(0.5, erfc(1 / sqrt(pow))), minOf(10 * log10(pow), -1.0), 300_000.0)
    }

    /** Bursts: (start, end, level at the antenna, weak = the one whose reception counts). */
    private data class Burst(val from: Long, val to: Long, val db: Double, val weak: Boolean)

    private fun traffic(seed: Int, hours: Double, strong: Double, strongLen: LongRange, strongGap: LongRange, weak: Double, weakEveryMs: Long): List<Burst> {
        val r = Random(seed)
        val out = ArrayList<Burst>()
        val end = (hours * 3_600_000).toLong()
        var t = 5_000L
        while (t < end) {
            val len = r.nextLong(strongLen.first, strongLen.last + 1)
            out += Burst(t, t + len, strong + r.nextDouble(-3.0, 3.0), false)
            t += len + r.nextLong(strongGap.first, strongGap.last + 1)
        }
        var w = 17_000L
        while (w < end) { out += Burst(w, w + 2_000, weak, true); w += weakEveryMs }
        return out.sortedBy { it.from }
    }

    private data class Result(val atFloor: Double, val clipped: Double, val weakGainDb: Double, val weakClipped: Double, val changesPerHour: Double)

    private fun run(name: String, p: AutoGain.Profile, bursts: List<Burst>, hours: Double, noise: Double = -68.0): Result {
        val ag = AutoGain(p).also { it.acquire(0) }
        var gain = AutoGain.nearest(gains, p.startTenthDb)
        var t = 0L
        val end = (hours * 3_600_000).toLong()
        var n = 0; var floor = 0; var clipped = 0; var changes = 0
        var weakN = 0; var weakSum = 0.0; var weakClip = 0
        var k = 0
        while (t < end) {
            t += 150
            while (k < bursts.size && bursts[k].to < t) k++
            val on = bursts.subList(k, minOf(bursts.size, k + 4)).filter { t in it.from..it.to }
            val r = reading(gain, noise, on.map { it.db })
            n++
            if (r[1] < adcFloor + 1.5) floor++
            if (r[0] > p.clipDown) clipped++
            if (on.any { it.weak } && t >= 60_000) { weakN++; weakSum += gain; if (r[0] > p.clipDown) weakClip++ }
            ag.step(r, t, gains, gain)?.let { gain = it; changes++ }
        }
        val res = Result(floor.toDouble() / n, clipped.toDouble() / n, weakSum / maxOf(1, weakN) / 10, weakClip.toDouble() / maxOf(1, weakN), changes / hours)
        println("SIM | $name | ${if (p.bursts != null) "bursts" else "window"} | at floor ${"%.0f".format(res.atFloor * 100)} % | clipped ${"%.1f".format(res.clipped * 100)} % | weak bursts met ${"%.1f".format(res.weakGainDb)} dB, ${"%.0f".format(res.weakClipped * 100)} % of them clipped | ${"%.1f".format(res.changesPerHour)} changes/h")
        return res
    }

    private fun both(name: String, p: AutoGain.Profile, bursts: List<Burst>, hours: Double = 1.0): Pair<Result, Result> =
        run(name, p.copy(bursts = null), bursts, hours) to run(name, p, bursts, hours)

    /** A strong pager now and then (+43 dB over the noise, 2-6 s every 1-3 min) and weak ones (+8 dB) every 20 s. */
    @Test
    fun rareStrongBurstsAndWeakOnes() {
        val (w, b) = both("strong pager 2-6 s every 1-3 min, weak every 20 s", AutoGain.PACKET, traffic(1, 1.0, -25.0, 2_000L..6_000L, 60_000L..180_000L, -60.0, 20_000))
        // the weak bursts are met with more gain, the noise is no longer at the ADC's floor
        assertTrue(b.weakGainDb >= w.weakGainDb && b.atFloor <= w.atFloor)
        assertTrue("clipped ${b.clipped}", b.clipped <= 0.05)
    }

    /** A neighbour on a quarter of the time far over full scale: both hold the gain for it; the burst tracking must not pump. */
    @Test
    fun busyNeighbour() {
        val (_, b) = both("neighbour 3-8 s every 10-20 s, weak every 20 s", AutoGain.DIGITAL_VOICE, traffic(2, 1.0, -20.0, 3_000L..8_000L, 10_000L..20_000L, -60.0, 20_000))
        assertTrue("clipped ${b.clipped}", b.clipped <= 0.03)
        assertTrue("changes ${b.changesPerHour}", b.changesPerHour <= 30)
    }

    /** Only weak traffic: the gain goes as high as the band allows and stays. */
    @Test
    fun weakOnly() {
        val (w, b) = both("weak every 20 s only", AutoGain.PACKET, traffic(3, 1.0, -90.0, 1_000L..1_000L, 600_000L..600_000L, -60.0, 20_000))
        assertTrue(b.weakGainDb >= w.weakGainDb && b.changesPerHour <= 12)
    }
}
