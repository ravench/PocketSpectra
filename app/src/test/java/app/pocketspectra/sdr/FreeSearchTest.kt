// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * «Frei», the channel search without a raster ([Scanner.startFree], [freeCandidates]): candidates
 * at their measured centre beside every raster, known hits checked first, the skip rule held for a
 * signal whose centre moves a little from look to look, the decoder's offset kept with the hit,
 * and the order and naming of one window's candidates. Synthetic search spectra (4096 bins at
 * 1.92 MS/s, the spread of a 120 ms dwell) against a fake engine.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FreeSearchTest {
    private val fake = FakeEngine()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val rate = 1_920_000
    private val n = NativeSdr.SEARCH_BINS
    private val binHz = rate.toDouble() / n
    private var engineBefore: EngineApi? = null
    private var frame = 0

    @Before fun setUp() {
        app.pocketspectra.i18n.I18n.setForTest("de", emptyMap())
        engineBefore = Engine.impl
        Engine.impl = fake.api
        fake.answers["sampleRate"] = { rate }
        fake.answers["analogTune"] = { args -> args[0] as Long }
        fake.answers["peekSpectrum"] = { ++frame }
    }

    @After fun tearDown() {
        scope.cancel()
        engineBefore?.let { Engine.impl = it }
    }

    private fun waitFor(ms: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    /** A signal of one look: centre beside the window centre (Hz), -10 dB width, peak over the floor. */
    private data class Sig(val offHz: Double, val widthHz: Double, val snrDb: Double)

    /** A dwell's mean and maximum in dB: noise at -70 dB with the spread of a 120 ms dwell, and [sigs]. */
    private fun spectra(sigs: List<Sig>, seed: Int): Pair<FloatArray, FloatArray> {
        val rnd = Random(seed)
        fun gauss() = sqrt(-2 * ln(rnd.nextDouble().coerceAtLeast(1e-12))) * cos(2 * PI * rnd.nextDouble())
        val floor = 10.0.pow(-7.0)
        val lin = DoubleArray(n) { floor }
        for (s in sigs) {
            val w = s.widthHz / 2 / 1.232  // exp(-(x/w)^4) is -10 dB at x = 1.232 w
            val peak = floor * 10.0.pow(s.snrDb / 10)
            for (k in 0 until n) lin[k] += peak * exp(-(((k - n / 2) * binHz - s.offHz) / w).pow(4))
        }
        val mean = FloatArray(n) { (10 * log10(lin[it]) + 0.6 * gauss()).toFloat() }
        val max = FloatArray(n) { (10 * log10(lin[it] + floor * (10.0.pow(0.66) - 1)) + 1.1 * gauss()).toFloat() }
        return mean to max
    }

    private fun sig(centre: Long, hz: Long, width: Double, snr: Double) = Sig((hz - centre).toDouble(), width, snr)

    // ---------------------------------------------------------------- one window's candidates

    @Test fun candidatesAtTheirMeasuredCentreKnownHitsFirst() {
        val centre = 430_666_000L
        val (m, x) = spectra(listOf(sig(centre, 430_103_000, 8_500.0, 12.0), sig(centre, 430_250_000, 8_500.0, 25.0), sig(centre, 430_350_000, 8_500.0, 18.0)), 1)
        val signals = findSignals(m, x, binHz, SearchProfile.DMR)
        val fresh = freeCandidates(signals, centre, SearchProfile.DMR, 430_000_000, 430_400_000, 12_500)
        // strongest first, each at its measured centre to 100 Hz, none moved to the raster
        assertEquals(fresh.toString(), 3, fresh.size)
        val want = listOf(430_250_000L, 430_350_000L, 430_103_000L)
        assertTrue(fresh.toString(), fresh.zip(want).all { (c, hz) -> abs(c.first.freq - hz) <= 600 })
        assertTrue(fresh.all { it.first.freq % 100 == 0L && it.first.bandwidth == 12_500 })
        assertTrue(fresh[0].second > fresh[1].second && fresh[1].second > fresh[2].second)
        // a hit beside the weak one (its centre measured 1.2 kHz away earlier): first, under the hit's frequency
        val known = freeCandidates(signals, centre, SearchProfile.DMR, 430_000_000, 430_400_000, 12_500, known = listOf(430_101_800))
        assertEquals(430_101_800L, known[0].first.freq)
        assertEquals(fresh.take(2).map { it.first.freq }, known.drop(1).map { it.first.freq })
        // outside the range (beyond half a channel at the ends) nothing is a candidate
        val inner = freeCandidates(signals, centre, SearchProfile.DMR, 430_200_000, 430_300_000, 12_500)
        assertTrue(inner.toString(), inner.size == 1 && abs(inner[0].first.freq - 430_250_000) <= 600)
    }

    /**
     * dPMR is about 4 kHz wide: «Frei» for it leaves out a 10 kHz signal, the other modes take it.
     * NXDN (the choice that detects the rate) takes both: NXDN 4800 is as narrow as dPMR.
     */
    @Test fun widthLimitsFollowTheMode() {
        val centre = 430_666_000L
        val (m, x) = spectra(listOf(sig(centre, 430_100_000, 3_400.0, 25.0), sig(centre, 430_300_000, 10_000.0, 25.0)), 2)
        fun found(mode: VoiceMode): List<Long> {
            val p = VoiceRange.freeProfile(mode)
            return freeCandidates(findSignals(m, x, binHz, p), centre, p, 430_000_000, 430_400_000, mode.filter).map { (it.first.freq + 5_000) / 10_000 * 10_000 }.sorted()
        }
        assertEquals(listOf(430_100_000L), found(VoiceMode.DPMR))
        for (mode in listOf(VoiceMode.DMR, VoiceMode.YSF, VoiceMode.M17, VoiceMode.P25)) assertEquals(mode.label, listOf(430_300_000L), found(mode))
        for (mode in listOf(VoiceMode.DSTAR, VoiceMode.NXDN48, VoiceMode.NXDN96)) assertEquals(mode.label, listOf(430_100_000L, 430_300_000L), found(mode))
    }

    @Test fun keysAndOffsets() {
        assertEquals(430_000_000L, freeKey(listOf(430_000_000L, 430_012_500L), 430_000_900))
        assertEquals(430_001_100L, freeKey(listOf(430_000_000L), 430_001_100))
        assertEquals(430_012_500L, freeKey(listOf(430_000_000L, 430_012_500L), 430_012_000))
        assertEquals(120, freeOffsetHz(123f))
        assertEquals(-2_500, freeOffsetHz(-2_500f))
        assertEquals(0, freeOffsetHz(2_600f))
        assertEquals(0, freeOffsetHz(Float.NaN))
        assertEquals(setOf(0, 1, 2, 3, 4, 5, 6, 7), VoiceMode.entries.map { voiceDecoder(it) }.toSet())
    }

    // ---------------------------------------------------------------- the scan loop

    /**
     * One window with two signals off the raster: a weak DMR station 3 kHz beside its channel,
     * and a stronger signal without sync whose centre moves by ±200 Hz from look to look. The
     * station is checked at its own centre and listed with the decoder's offset, from the second
     * pass on before the stronger one; the other is skipped after two failed passes, under one
     * key although no two of its looks measure the same centre.
     */
    @Test fun aPassChecksEveryCandidateAtItsCentre() {
        val station = 430_103_000L
        val other = 430_250_000L
        var looks = 0
        val tuned = java.util.Collections.synchronizedList(mutableListOf<Long>())
        fake.answers["analogTune"] = { args -> (args[0] as Long).also { tuned += it } }
        val free = FreeRange(430_000_000, 430_400_000, VoiceRange.freeProfile(VoiceMode.DMR), 12_500) { centre, _ ->
            val jitter = if (looks % 2 == 0) 200L else -200L
            spectra(listOf(sig(centre, station, 8_500.0, 12.0), sig(centre, other + jitter, 8_500.0, 25.0)), ++looks)
        }
        val activity = object : Scanner.Activity {
            override suspend fun verify() = abs((tuned.lastOrNull() ?: 0) - station) <= 1_000
            override fun active() = false
            override fun hit(ch: ScanChannel) = ch to 140
        }
        val host = object : Scanner.Host {
            override fun onWindow(center: Long) {}
            override fun onListen(ch: ScanChannel, center: Long) {}
            override fun onScanStopped() {}
        }
        val s = Scanner(scope)
        s.startFree(free, 100, host, activity)
        assertTrue("other skipped: ${s.state.value}", waitFor(10_000) { s.state.value.skipped.isNotEmpty() })
        assertTrue(waitFor(5_000) { looks >= 4 })
        // both before the stop: it forgets what was skipped, and the scan may still tune
        // a released candidate before it sees the stop
        val st = s.state.value
        val seen = synchronized(tuned) { tuned.toList() }
        s.stop()
        assertEquals(st.hits.toString(), 1, st.hits.size)
        val hit = st.hits.single()
        assertTrue("listed at its centre: $hit", abs(hit.freq - station) <= 600 && hit.freq % 100 == 0L)
        assertEquals(140, hit.offsetHz)
        assertEquals(hit.freq + 140, hit.heardHz)
        assertTrue("one window, gap-free plan", st.windows == 1)
        // checked where they are, never on a raster position beside them
        assertTrue("tuned $seen", seen.all { abs(it - station) <= 600 || abs(it - other) <= 900 })
        // pass 1: the stronger first; from pass 2 the known hit first, under its frequency
        assertTrue(abs(seen[0] - other) <= 900)
        assertTrue(abs(seen[1] - station) <= 600)
        assertEquals(hit.freq, seen[2])
        // skipped once, under one key, after two failed passes; not checked again meanwhile
        val skipped = st.skipped.single()
        assertTrue(abs(skipped - other) <= 900)
        val others = seen.filter { abs(it - other) <= 900 }
        assertEquals(seen.toString(), 2, others.size)
        assertTrue("the centre moved: $others", others[0] != others[1])
    }
}
