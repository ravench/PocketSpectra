// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Today's candidates against the peak search, on the same samples. Synthetic scenes of narrow
 * constant-envelope signals (4FSK like DMR and dPMR, GMSK like Tetrapol) over noise, as cu8 at
 * 1.92 MS/s, seeded:
 *  - A, today's channel search: the display spectrum as spectrum.cpp makes it (1024 bins, 3
 *    transforms per frame, the second frame after the retune as the scanner waits for), every
 *    raster channel of the window measured with the scanner's own [scanChannelSnr] against its
 *    automatic threshold ([scanChannelNoise], [AutoSquelch]); every channel above it is a candidate.
 *  - B, the peak search: the searches' spectrum as search_spectrum.cpp makes it (4096 bins, every
 *    sample of a 120 ms dwell, mean and maximum) into [findSignals]; candidates as the profile says.
 * Both spectra are computed here by a port of the two C++ classes (same window, scale and frame
 * timing; the host test `search` checks the C++ ones). A table per scene is printed; asserted is
 * only that B finds every on-raster signal A finds, B's centre error and that B finds the
 * signals beside the raster.
 *
 * With PS_SEARCH_RECORDINGS set (a cu8 file or a folder, the app's recording names carry centre
 * and rate), recordings at 1.92 MS/s go through both as well and only counts are printed.
 */
class SearchComparisonTest {
    private val rate = 1_920_000
    private val centre = 430_000_000L

    // ---------------------------------------------------------------- the two spectra

    private class Fft(val n: Int) {
        private val cosT = DoubleArray(n / 2) { cos(-2 * PI * it / n) }
        private val sinT = DoubleArray(n / 2) { sin(-2 * PI * it / n) }
        // Hann window normalised to a sum of 1, as in spectrum.cpp and search_spectrum.cpp
        val window: DoubleArray = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / (n - 1)) }.let { w -> val s = w.sum(); DoubleArray(n) { w[it] / s } }

        /** |X|^2 per bin of the windowed frame starting at sample [start] (natural order). */
        fun power(re0: FloatArray, im0: FloatArray, start: Int, out: DoubleArray) {
            val re = DoubleArray(n) { re0[start + it] * window[it] }
            val im = DoubleArray(n) { im0[start + it] * window[it] }
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j or bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val step = n / len
                for (i in 0 until n step len) for (k in 0 until len / 2) {
                    val c = cosT[k * step]; val s = sinT[k * step]
                    val a = i + k; val b = a + len / 2
                    val xr = re[b] * c - im[b] * s; val xi = re[b] * s + im[b] * c
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                len = len shl 1
            }
            for (k in 0 until n) out[k] = re[k] * re[k] + im[k] * im[k]
        }
    }

    private val fft1k = Fft(NativeSdr.SPECTRUM_BINS)
    private val fft4k = Fft(NativeSdr.SEARCH_BINS)

    private fun shiftDb(p: DoubleArray, scale: Double) = FloatArray(p.size) { (10 * log10(p[(it + p.size / 2) % p.size] * scale + 1e-12)).toFloat() }

    /**
     * The display spectrum as the scanner reads it: spectrum.cpp averages 3 transforms of 1024
     * samples, one every rate/75 samples, per frame; the scanner waits for the second frame after
     * the retune (samples from [start]).
     */
    private fun displaySpectrum(re: FloatArray, im: FloatArray, start: Int): FloatArray {
        val n = NativeSdr.SPECTRUM_BINS
        val perFft = rate / 75
        val acc = DoubleArray(n)
        val p = DoubleArray(n)
        for (f in 3 until 6) {  // the second frame: transforms 3, 4, 5
            fft1k.power(re, im, start + f * perFft, p)
            for (k in 0 until n) acc[k] += p[k]
        }
        return shiftDb(acc, 1.0 / 3)
    }

    /** The searches' spectrum over a dwell of [dwellMs] from [start]: mean and maximum. */
    private fun searchSpectrum(re: FloatArray, im: FloatArray, start: Int, dwellMs: Int = DWELL_MS): Pair<FloatArray, FloatArray> {
        val n = NativeSdr.SEARCH_BINS
        val frames = kotlin.math.ceil(dwellMs * rate / 1000.0 / n).toInt()
        val sum = DoubleArray(n)
        val mx = DoubleArray(n)
        val p = DoubleArray(n)
        for (f in 0 until frames) {
            fft4k.power(re, im, start + f * n, p)
            for (k in 0 until n) { sum[k] += p[k]; if (p[k] > mx[k]) mx[k] = p[k] }
        }
        return shiftDb(sum, 1.0 / frames) to shiftDb(mx, 1.0)
    }

    // ---------------------------------------------------------------- the two methods

    /** A candidate: frequency beside the window centre it would be checked at. */
    private data class Cand(val offHz: Double)

    /** [gridHz]: where the raster lies against the window centre (the channels are at gridHz + k * raster). */
    private fun methodA(spec: FloatArray, raster: Int, bandwidth: Int, gridHz: Long = 0): List<Cand> {
        val edge = scanEdgeHz(rate)
        val floor = scanNoiseFloor(spec)
        val (level, spread) = scanChannelNoise(spec, bandwidth, rate, floor)
        val thr = AutoSquelch(true, 10f).threshold(level, spread, 0)
        val out = mutableListOf<Cand>()
        var off = -(edge / raster + 1) * raster + gridHz
        while (off < edge) {
            if (abs(off) in SCAN_HOLE_HZ until edge) {
                val ch = ScanChannel(centre + off, app.pocketspectra.data.Demod.NFM, bandwidth)
                if (scanChannelSnr(spec, ch, centre, rate, floor) >= thr) out += Cand(off.toDouble())
            }
            off += raster
        }
        return out
    }

    private fun methodB(mean: FloatArray, mx: FloatArray, profile: SearchProfile): List<Cand> =
        findSignals(mean, mx, rate.toDouble() / mean.size, profile)
            .filter { profile.classify(it) == SignalKind.CANDIDATE }.map { Cand(it.centreHz) }

    // ---------------------------------------------------------------- scenes

    private enum class Mod(val symRate: Double, val devs: DoubleArray, val fullRamp: Boolean) {
        /** DMR-like 4FSK: 4800 sym/s, ±648/±1944 Hz */
        DMR(4800.0, doubleArrayOf(-1944.0, -648.0, 648.0, 1944.0), false),
        /** dPMR-like 4FSK: 2400 sym/s, ±350/±1050 Hz */
        DPMR(2400.0, doubleArrayOf(-1050.0, -350.0, 350.0, 1050.0), false),
        /** Tetrapol-like GMSK: 8000 bit/s, h = 0.5 (±2 kHz), smooth over a whole bit */
        GMSK(8000.0, doubleArrayOf(-2000.0, 2000.0), true),
        CW(1.0, doubleArrayOf(0.0), true),
    }

    /** One signal: [snrDb] in 12.5 kHz of noise; on in [on] (ms from the dwell start; empty = always). */
    private data class Sig(val offHz: Double, val mod: Mod, val snrDb: Double, val wanted: Boolean = true, val onRaster: Boolean = true, val on: List<Pair<Double, Double>> = emptyList())

    /** [droopDb]: the stick's filters, the noise falling by this from 700 kHz to the band edge, with the DC spike. */
    private data class Scene(val name: String, val profile: SearchProfile, val raster: Int, val bandwidth: Int, val signals: List<Sig>, val droopDb: Double = 0.0)

    private val sigma = 0.04  // noise per component, full scale 1 (about 5 LSB)

    /** cu8 samples of a scene as the stick delivers them (rounded, clipped), as floats like cu8ToComplex. */
    private fun render(scene: Scene, seed: Int, samples: Int): Pair<FloatArray, FloatArray> {
        val re = DoubleArray(samples)
        val im = DoubleArray(samples)
        val rnd = Random(seed)
        for (s in scene.signals) {
            val amp = sqrt(10.0.pow(s.snrDb / 10) * 2 * sigma * sigma * 12_500 / rate)
            val sps = rate / s.mod.symRate
            val ramp = if (s.mod.fullRamp) sps else sps / 2
            var ph = rnd.nextDouble() * 2 * PI
            var prev = s.mod.devs[rnd.nextInt(s.mod.devs.size)]
            var cur = prev
            var nextSym = rnd.nextDouble() * sps
            var symStart = nextSym - sps
            val rampMs = 1.0
            for (i in 0 until samples) {
                if (i >= nextSym) { prev = cur; cur = s.mod.devs[rnd.nextInt(s.mod.devs.size)]; symStart = nextSym; nextSym += sps }
                val t = (i - symStart) / ramp
                val dev = if (t >= 1) cur else prev + (cur - prev) * (0.5 - 0.5 * cos(PI * t))
                ph += 2 * PI * (s.offHz + dev) / rate
                var env = 1.0
                if (s.on.isNotEmpty()) {
                    val ms = i * 1000.0 / rate
                    env = s.on.maxOf { (a, b) -> ((min(ms - a, b - ms)) / rampMs).coerceIn(0.0, 1.0) }
                }
                re[i] += amp * env * cos(ph)
                im[i] += amp * env * sin(ph)
            }
        }
        val g = Random(seed * 7919 + 1)
        fun gauss() = sqrt(-2 * ln(g.nextDouble().coerceAtLeast(1e-300))) * cos(2 * PI * g.nextDouble())
        fun q(v: Double): Float = ((127.4 + 128 * v + 128 * sigma * gauss()).roundToInt().coerceIn(0, 255) - 127.4f) / 128f
        if (scene.droopDb == 0.0) return FloatArray(samples) { q(re[it]) } to FloatArray(samples) { q(im[it]) }
        // noise through the stick's filters (circular, over a power of two), and its DC offset
        var m = 1
        while (m < samples) m = m shl 1
        val nr = DoubleArray(m) { sigma * gauss() }
        val ni = DoubleArray(m) { sigma * gauss() }
        transform(nr, ni, false)
        for (k in 0 until m) {
            val f = abs((if (k < m / 2) k else k - m) * rate.toDouble() / m)
            if (f > 700_000) { val a = 10.0.pow(-scene.droopDb * (f - 700_000) / (rate / 2 - 700_000) / 20); nr[k] *= a; ni[k] *= a }
        }
        transform(nr, ni, true)
        fun u8(v: Double): Float = ((127.4 + 128 * (v + 0.004)).roundToInt().coerceIn(0, 255) - 127.4f) / 128f
        return FloatArray(samples) { u8(re[it] + nr[it]) } to FloatArray(samples) { u8(im[it] + ni[it]) }
    }

    /** In-place complex FFT (size a power of two); [inverse] scales by 1/n. */
    private fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = (if (inverse) 2 else -2) * PI / len
            for (i in 0 until n step len) for (k in 0 until len / 2) {
                val c = cos(ang * k); val s = sin(ang * k)
                val a = i + k; val b = a + len / 2
                val xr = re[b] * c - im[b] * s; val xi = re[b] * s + im[b] * c
                re[b] = re[a] - xr; im[b] = im[a] - xi
                re[a] += xr; im[a] += xi
            }
            len = len shl 1
        }
        if (inverse) for (k in 0 until n) { re[k] /= n; im[k] /= n }
    }

    private fun Double.pow(e: Double) = Math.pow(this, e)

    private fun scenes(): List<Scene> {
        val dmr = SearchProfile.DMR
        val four = listOf(200_000.0, -300_000.0, 412_500.0, -537_500.0)
        return listOf(
            Scene("on raster 15 dB", dmr, 12_500, 12_500, four.map { Sig(it, Mod.DMR, 15.0) }),
            Scene("3 kHz off raster", dmr, 12_500, 12_500, four.map { Sig(it + 3_000, Mod.DMR, 15.0, onRaster = false) }),
            Scene("6 kHz off raster", dmr, 12_500, 12_500, four.map { Sig(it + 6_000, Mod.DMR, 15.0, onRaster = false) }),
            Scene("weak 3/6/9/12 dB", dmr, 12_500, 12_500, four.mapIndexed { i, f -> Sig(f, Mod.DMR, 3.0 + 3 * i) }),
            Scene("very weak -3/-1/1/3 dB", dmr, 12_500, 12_500, four.mapIndexed { i, f -> Sig(f, Mod.DMR, -3.0 + 2 * i) }),
            Scene(
                "bursts", dmr, 12_500, 12_500,
                listOf(
                    Sig(250_000.0, Mod.DMR, 15.0, on = listOf(85.0 to 115.0)),                                   // 30 ms, late in the dwell
                    Sig(-350_000.0, Mod.DMR, 12.0, on = listOf(0.0 to 30.0, 60.0 to 90.0, 120.0 to 150.0)),      // one TDMA slot
                ),
            ),
            Scene("carrier + signal", dmr, 12_500, 12_500, listOf(Sig(250_000.0, Mod.CW, 20.0, wanted = false), Sig(-300_000.0, Mod.DMR, 15.0))),
            Scene(
                "neighbours 12.5 kHz", dmr, 12_500, 12_500,
                listOf(Sig(300_000.0, Mod.DMR, 15.0), Sig(312_500.0, Mod.DMR, 15.0), Sig(-300_000.0, Mod.DMR, 25.0), Sig(-312_500.0, Mod.DMR, 10.0)),
            ),
            Scene(
                "dPMR neighbours 6.25 kHz", SearchProfile.DPMR, 6_250, 8_000,
                listOf(Sig(300_000.0, Mod.DPMR, 15.0), Sig(306_250.0, Mod.DPMR, 15.0), Sig(-400_000.0, Mod.DPMR, 10.0)),
            ),
            Scene(
                "GMSK 10 kHz raster", SearchProfile.TETRAPOL.copy(rasterHz = 10_000), 10_000, 12_500,
                listOf(Sig(200_000.0, Mod.GMSK, 12.0), Sig(-310_000.0, Mod.GMSK, 12.0), Sig(424_000.0, Mod.GMSK, 12.0, onRaster = false), Sig(-530_000.0, Mod.GMSK, 6.0)),
            ),
            Scene("noise only", dmr, 12_500, 12_500, emptyList()),
            Scene("roll-off 6 dB, weak 0/2/4/6 dB", dmr, 12_500, 12_500, four.mapIndexed { i, f -> Sig(f, Mod.DMR, 2.0 * i) }, droopDb = 6.0),
            Scene("roll-off 10 dB, noise only", dmr, 12_500, 12_500, emptyList(), droopDb = 10.0),
        )
    }

    /** Found / missed / false / extra (a second candidate for the same signal) and the centre errors of the found ones. */
    private class Tally {
        var found = 0; var missed = 0; var falseC = 0; var extra = 0
        val errors = mutableListOf<Double>()
        val foundSet = mutableSetOf<Int>()
        fun cell() = "%2d %2d %2d %2d  %5s %5s".format(
            found, missed, falseC, extra,
            if (errors.isEmpty()) "-" else "%.0f".format(errors.average()), if (errors.isEmpty()) "-" else "%.0f".format(errors.max()),
        )
    }

    /** Each candidate goes to the nearest signal within half a raster step + 1 kHz; the nearest candidate of a wanted signal finds it. */
    private fun tally(t: Tally, cands: List<Cand>, sigs: List<Sig>, raster: Int, seedKey: Int) {
        val tol = raster / 2.0 + 1_000
        val bySig = HashMap<Int, MutableList<Double>>()
        for (c in cands) {
            val i = sigs.indices.minByOrNull { abs(sigs[it].offHz - c.offHz) }
            if (i == null || abs(sigs[i].offHz - c.offHz) > tol || !sigs[i].wanted) t.falseC++
            else bySig.getOrPut(i) { mutableListOf() } += abs(sigs[i].offHz - c.offHz)
        }
        for ((i, s) in sigs.withIndex()) {
            if (!s.wanted) continue
            val e = bySig[i]
            if (e == null) { t.missed++; continue }
            t.found++
            t.errors += e.min()
            t.extra += e.size - 1
            t.foundSet += seedKey * 100 + i
        }
    }

    @Test fun displayAgainstSearchSpectrum() {
        val seeds = 3
        val samples = (rate * 0.16).toInt()
        println("A = display spectrum at raster channels, B = search spectrum + findSignals; $seeds seeds per scene")
        println("found missed false extra  mean/max centre error (Hz)")
        println("%-26s | %-24s | %-24s".format("scene", "A", "B"))
        val bErrors = mutableListOf<Pair<String, Double>>()
        for (scene in scenes()) {
            val a = Tally()
            val b = Tally()
            for (seed in 1..seeds) {
                val (re, im) = render(scene, seed * 31 + scene.name.length, samples)
                tally(a, methodA(displaySpectrum(re, im, 0), scene.raster, scene.bandwidth), scene.signals, scene.raster, seed)
                val (mean, mx) = searchSpectrum(re, im, 0)
                val before = b.errors.size
                tally(b, methodB(mean, mx, scene.profile), scene.signals, scene.raster, seed)
                b.errors.drop(before).forEach { bErrors += scene.name to it }
            }
            println("%-26s | %s | %s".format(scene.name, a.cell(), b.cell()))
            // B finds every on-raster signal A finds
            val onRaster = scene.signals.withIndex().filter { it.value.onRaster && it.value.wanted }.map { it.index }.toSet()
            val lost = a.foundSet.filter { it % 100 in onRaster } - b.foundSet
            assertTrue("${scene.name}: on-raster signals A finds and B does not: $lost", lost.isEmpty())
            // B finds every signal beside the raster
            if (scene.signals.any { !it.onRaster }) {
                val off = (1..seeds).flatMap { s -> scene.signals.withIndex().filter { !it.value.onRaster }.map { s * 100 + it.index } }
                assertTrue("${scene.name}: off-raster signals B misses: ${off - b.foundSet}", (off - b.foundSet).isEmpty())
            }
        }
        // the centre B measures is within 1 kHz of the true one (469 Hz bins)
        val worst = bErrors.maxByOrNull { it.second }
        assertTrue("B's centre error: $worst", worst == null || worst.second <= CENTRE_BOUND_HZ)
    }

    // ---------------------------------------------------------------- local recordings

    /** PS_SEARCH_RECORDINGS: counts per recording (by number), nothing else. */
    @Test fun recordings() {
        val path = System.getenv("PS_SEARCH_RECORDINGS")
        assumeTrue("PS_SEARCH_RECORDINGS not set", !path.isNullOrBlank())
        val root = File(path!!)
        val files = (if (root.isDirectory) root.walkTopDown().filter { it.isFile }.toList() else listOf(root))
            .filter { it.extension == "cu8" }.sortedBy { it.length() }
        println("recording: dwells | A candidates | B candidates, carriers, too wide, of the candidates only in the maximum | A and B within 7.25 kHz | A candidates B calls carrier, too wide, nothing")
        var index = 0
        for (f in files) {
            // PS_<function>_<centre>_<rate>_<tuned>_<date-time>.cu8
            val parts = f.nameWithoutExtension.split('_')
            val fileRate = parts.getOrNull(parts.size - 3)?.toIntOrNull() ?: continue
            val fileCentre = parts.getOrNull(parts.size - 4)?.toLongOrNull() ?: continue
            if (fileRate != rate) continue
            index++
            val dwell = (rate * 0.16).toInt()
            val buf = ByteArray(2 * dwell)
            var dwells = 0; var aN = 0; var bN = 0; var carriers = 0; var wide = 0; var peakOnly = 0; var both = 0
            val aAs = IntArray(3)
            f.inputStream().buffered(1 shl 20).use { input ->
                input.skip(2L * rate / 5)  // the first 200 ms: settling
                while (input.readNBytes(buf, 0, buf.size) == buf.size) {
                    val re = FloatArray(dwell) { (((buf[2 * it].toInt() and 0xff)) - 127.4f) / 128f }
                    val im = FloatArray(dwell) { (((buf[2 * it + 1].toInt() and 0xff)) - 127.4f) / 128f }
                    // the raster of the channel search: positions on 12.5 kHz from 0 Hz
                    val grid = -(((fileCentre % 12_500) + 12_500) % 12_500)
                    val a = methodA(displaySpectrum(re, im, 0), 12_500, 12_500, grid).map { it.offHz }
                    val (mean, mx) = searchSpectrum(re, im, 0)
                    val sigs = findSignals(mean, mx, rate.toDouble() / mean.size, SearchProfile.DMR)
                    val cands = sigs.filter { SearchProfile.DMR.classify(it) == SignalKind.CANDIDATE }
                    dwells++
                    aN += a.size
                    bN += cands.size
                    carriers += sigs.count { SearchProfile.DMR.classify(it) == SignalKind.CARRIER }
                    wide += sigs.count { SearchProfile.DMR.classify(it) == SignalKind.TOO_WIDE }
                    peakOnly += cands.count { it.peakOnly }
                    both += cands.count { c -> a.any { abs(it - c.centreHz) <= 7_250 } }
                    for (x in a) {
                        val near = sigs.filter { abs(it.centreHz - x) <= 7_250 }.map { SearchProfile.DMR.classify(it) }
                        if (SignalKind.CANDIDATE in near) continue
                        aAs[if (SignalKind.CARRIER in near) 0 else if (SignalKind.TOO_WIDE in near) 1 else 2]++
                    }
                }
            }
            println("recording $index: $dwells | $aN | $bN, $carriers, $wide, $peakOnly | $both | ${aAs.joinToString()}")
        }
    }

    private companion object {
        const val DWELL_MS = 120
        const val CENTRE_BOUND_HZ = 1_000.0
    }
}
