// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.Demod
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.lang.reflect.Proxy

/**
 * Function starts and stops against a fake engine ([FakeEngine]): what one function sets (mute,
 * AFC, Morse decoder, volume) must not be left for the next one, and what the user chose must
 * survive a settings change. Table-driven over all functions that start without a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RadioFunctionTest {
    private val fake = FakeEngine()

    private fun set(owner: Any, name: String, value: Any?) {
        val f = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(owner) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Every function that starts on the JVM, with its start. */
    private val starts: Map<Function, () -> Unit> = mapOf(
        Function.RADIO to { Radio.startRadio() }, Function.DCF77 to { Radio.startDcf77() }, Function.PAGER to { Radio.startPager() },
        Function.SSTV to { Radio.startSstv() }, Function.FAX to { Radio.startFax() }, Function.RTTY to { Radio.startRtty() },
        Function.FT8 to { Radio.startFt8() }, Function.APRS to { Radio.startAprs() }, Function.SONDE to { Radio.startSonde() },
        Function.VDL2 to { Radio.startVdl2() }, Function.TETRA to { Radio.startTetra() }, Function.DIGIVOICE to { Radio.startDigitalVoice() },
        Function.AIS to { Radio.startAis() }, Function.ACARS to { Radio.startAcars() }, Function.ISM to { Radio.startIsm() },
        Function.ADSB to { Radio.startAdsb() }, Function.TETRAPOL to { Radio.startTetrapol() },
        Function.P25 to { Radio.startP25() }, Function.MPT1327 to { Radio.startMpt1327() },
    )

    private fun start(f: Function) { starts.getValue(f)(); idle(); assertEquals(f, Radio.function.value) }

    /** The engine before the test: given back afterwards, so later test classes do not run on a fake that records forever. */
    private var engineBefore: EngineApi? = null

    @Before fun setUp() {
        engineBefore = Engine.impl
        Engine.impl = fake.api
        Radio.gainClock = { clock }
        if (!ready) { Radio.init(ApplicationProvider.getApplicationContext()); ready = true }
        set(Radio, "_device", DeviceState.Connected("fake", listOf(0, 100)))
        Radio.setAfc(false)
        Radio.setCwDecode(false)
        Radio.setPagerListen(false)
        fake.clear()
        filterBefore = Radio.settings.value.spurFilter
        // the gain tests here are about the app's own control; gainModePerFunction sets "Automatisch" itself
        if (Radio.settings.value.gainMode != GainMode.APP) Radio.updateSettings { it.copy(gainMode = GainMode.APP) }
    }

    /** The automatic interference filter as it was before the test: no test depends on its default or changes it for the next. */
    private var filterBefore = false

    @After fun tearDown() {
        Radio.stop(); idle()
        if (Radio.settings.value.spurFilter != filterBefore) Radio.updateSettings { it.copy(spurFilter = filterBefore) }
        engineBefore?.let { Engine.impl = it }
        Radio.gainClock = realClock
    }

    /**
     * Gain "Automatisch": each function runs under the app's own control with a fixed tuner step
     * (never the tuner's AGC); back to idle the tuner's AGC returns; a manual gain is kept as it is;
     * direct sampling leaves the tuner's AGC on.
     */
    @Test fun autoGainControlsEveryFunction() {
        Radio.updateSettings { it.copy(gain = -1) }
        for (f in starts.keys) {
            start(f)
            val g = fake.last("setGain") as Int
            assert(g == 0 || g == 100) { "$f: gain $g" }
            assertEquals(AutoGain.profileFor(f, Radio.analog.value.demod)!!.name, Radio.autoGainProfile.value)
            assertNotEquals(null, Radio.autoGainDb.value)
            Radio.stop(); idle()
            assertEquals("$f: tuner AGC after stop", -1, fake.last("setGain"))
            assertEquals(null, Radio.autoGainDb.value)
        }
        Radio.updateSettings { it.copy(gain = 100) }
        start(Function.ADSB)
        assertEquals(100, fake.last("setGain"))
        assertEquals(null, Radio.autoGainDb.value)
        Radio.stop(); idle()
        // direct sampling only where it is in the signal path: below 24 MHz (the fake engine's centre is 0)
        Radio.updateSettings { it.copy(gain = -1, directSampling = true) }
        start(Function.FT8)
        assertEquals(-1, fake.last("setGain"))
        assertEquals(null, Radio.autoGainDb.value)
        Radio.stop(); idle()
        fake.answers["centerFrequency"] = { 1_090_000_000L }
        start(Function.ADSB)
        assertNotEquals(-1, fake.last("setGain"))
        assertEquals(AutoGain.ADSB.name, Radio.autoGainProfile.value)
        Radio.stop(); idle()
        fake.answers.remove("centerFrequency")
        Radio.updateSettings { it.copy(directSampling = false) }
    }

    private val tick = Radio::class.java.getDeclaredMethod("tickAutoGain").apply { isAccessible = true }

    /** The gain control's clock in these tests: moved by [ticks] only, no wall clock. */
    private var clock = 1_000_000L

    /**
     * Polls the gain control for [ms] as the poll loop does, one reading every 150 ms of [clock].
     * The poll loop itself is stopped first: only these ticks reach the control, at known times.
     */
    private fun ticks(ms: Long) {
        stopPolling()
        repeat(((ms + 149) / 150).toInt()) { tick.invoke(Radio); clock += 150 }
    }

    private fun stopPolling() {
        val job = Radio::class.java.getDeclaredField("pollJob").apply { isAccessible = true }.get(Radio) as kotlinx.coroutines.Job?
        if (job != null) kotlinx.coroutines.runBlocking { job.cancelAndJoin() }
    }

    private val deviceKey = Radio::class.java.getDeclaredField("deviceKey").apply { isAccessible = true }

    /**
     * The control through Radio's wiring: a start finds the gain within about a second (here a
     * hard-clipping band: 20 dB down at once), a retune across 24 MHz with direct sampling on
     * switches it off and on again, and a manual gain is left alone.
     */
    @Test fun gainControlFollowsTheReceiver() {
        set(Radio, "_device", DeviceState.Connected("fake", r820t))
        deviceKey.set(Radio, null)  // no stored gain (another test may have left its stick)
        var center = 145_000_000L
        fake.answers["centerFrequency"] = { center }
        fake.answers["sampleRate"] = { 1_920_000 }
        fake.answers["takeLevel"] = { doubleArrayOf(0.05, -2.0, 300_000.0) }
        try {
            Radio.updateSettings { it.copy(gain = -1, directSampling = true) }
            start(Function.RADIO)
            val g0 = fake.last("setGain") as Int
            ticks(2_000)  // a hard-clipping first measurement is measured once more (it may still be the stick's AGC)
            val g1 = fake.last("setGain") as Int
            assert(g1 <= g0 - 150) { "acquisition on hard clipping: $g0 -> $g1" }
            center = 7_000_000L  // short wave: direct sampling, no tuner gain
            ticks(150)
            assertEquals(-1, fake.last("setGain"))
            assertEquals(null, Radio.autoGainDb.value)
            center = 145_000_000L
            ticks(150)
            assert((fake.last("setGain") as Int) >= 0)
            assertEquals(AutoGain.ANALOG.name, Radio.autoGainProfile.value)
            Radio.updateSettings { it.copy(gain = 280) }
            val calls = fake.count("setGain")
            ticks(1_000)
            assertEquals(280, fake.last("setGain"))
            assertEquals(calls, fake.count("setGain"))  // a manual gain is not touched
        } finally {
            fake.answers.remove("centerFrequency"); fake.answers.remove("sampleRate"); fake.answers.remove("takeLevel")
            Radio.updateSettings { it.copy(gain = -1, directSampling = false) }
        }
    }

    private val r820t = listOf(0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328, 338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496)

    /**
     * A stick for the gain control: the fake engine answers the level from the gain last set and
     * the signal at the antenna of the tuned centre ([antenna]), clipping over -8 dBFS.
     */
    private fun stickWithBand(antenna: (Long) -> Double, center: () -> Long, rate: () -> Int = { 1_920_000 }, gains: List<Int> = r820t) {
        set(Radio, "_device", DeviceState.Connected("fake", gains))
        deviceKey.set(Radio, null)  // no stored gain unless the test sets a stick
        fake.answers["centerFrequency"] = { center() }
        fake.answers["sampleRate"] = { rate() }
        fake.answers["takeLevel"] = {
            val g = (fake.last("setGain") as? Int ?: 0) / 10.0
            val rms = antenna(center()) + g
            doubleArrayOf(if (rms > -8) 0.01 else 0.0, minOf(rms, -1.0), 300_000.0)
        }
    }

    private fun clearStick() {
        listOf("centerFrequency", "sampleRate", "takeLevel", "dabTune").forEach { fake.answers.remove(it) }
        Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO, directSampling = false) }
        deviceKey.set(Radio, null)
    }

    /**
     * A retune by more than 5 MHz finds the gain anew within about a second, a smaller one only
     * measures again (the slow control does not move within that time); so does another sample rate.
     */
    @Test fun gainAcquisitionOnBandAndRateChange() {
        var center = 145_000_000L
        var rate = 1_920_000
        // 145 MHz: a strong station (fits at about 28 dB); 146 and 446 MHz: only noise
        stickWithBand({ c -> if (c == 145_000_000L) -48.0 else -80.0 }, { center }, { rate })
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
            start(Function.RADIO)
            ticks(2_000)
            val g0 = fake.last("setGain") as Int
            assert(g0 <= 300) { "strong station: $g0" }
            center = 146_000_000L  // 1 MHz: same band, measured again only
            ticks(1_500)
            assertEquals(g0, fake.last("setGain"))
            center = 446_000_000L  // 300 MHz away: found anew
            ticks(1_500)
            val g1 = fake.last("setGain") as Int
            assert(g1 >= g0 + 150) { "band change: $g0 -> $g1" }
            center = 145_000_000L; ticks(2_000)  // back to the strong station (found anew, down)
            val g2 = fake.last("setGain") as Int
            center = 145_500_000L
            ticks(300)
            rate = 2_400_000  // another sample rate on a quiet centre: found anew
            fake.answers["takeLevel"] = { doubleArrayOf(0.0, -75.0 + (fake.last("setGain") as Int) / 10.0, 300_000.0) }
            ticks(1_500)
            assert((fake.last("setGain") as Int) >= g2 + 150) { "rate change: $g2 -> ${fake.last("setGain")}" }
        } finally { clearStick() }
    }

    /** E4000, FC0012, FC0013: the control may use the steps below 0 dB, and never sends the value for "tuner AGC". */
    @Test fun gainControlUsesNegativeSteps() {
        val fc0012 = listOf(-99, -40, 71, 179, 192)
        stickWithBand({ 5.0 }, { 145_000_000L }, gains = fc0012)  // overloaded even at the lowest step
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
            start(Function.RADIO)
            fake.clear()
            ticks(2_500)
            val sent = synchronized(fake.calls) { fake.calls.filter { it.name == "setGain" }.map { it.args[0] as Int } }
            assert(-99 in sent) { "steps sent: $sent" }
            assert(Engine.GAIN_AUTO !in sent) { "tuner AGC switched on: $sent" }
        } finally { clearStick() }
    }

    /**
     * What is stored per stick and function is a settled gain: nothing during the acquisition (its
     * blind 20 dB drop on a clipping band is a round, not a result), its result once it ends, and
     * the band's own gain while a handheld's burst holds the gain down, not the protective value.
     */
    @Test fun gainStoredOnlyWhenSettled() {
        var handheld: Double? = null
        // the band at -30 dB: full scale at the start gain (29.7 dB), so the first round drops 20 dB blind
        stickWithBand({ handheld ?: -30.0 }, { 145_000_000L })
        deviceKey.set(Radio, "settled-stick")
        val where = "RADIO:" + Radio.analog.value.demod.name
        fun stored() = Radio.prefs.autoGainFor("settled-stick", where)
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
            start(Function.RADIO)
            val g0 = fake.last("setGain") as Int
            ticks(900)  // the first round: the reading dropped after the change, 600 ms measured ...
            assertEquals("first clipped measurement trusted", g0, fake.last("setGain"))
            ticks(750)  // ... and measured once more, as it may still be the stick's own AGC
            val g1 = fake.last("setGain") as Int
            assert(g1 <= g0 - 200) { "blind drop: $g0 -> $g1" }
            assertEquals("stored during the acquisition", null, stored())
            ticks(2_000)
            val band = fake.last("setGain") as Int
            assertEquals("the acquisition's result", band, stored())
            ticks(10_000)
            handheld = -10.0  // a handheld beside the stick: down at once
            ticks(3_000)
            val held = fake.last("setGain") as Int
            assert(held < band) { "under the handheld: $band -> $held" }
            assertEquals("the band's gain stays stored", band, stored())
            handheld = null
            ticks(20_000)
            assertEquals(held, fake.last("setGain"))  // still held down by the memory
            assertEquals("the band's gain stays stored", band, stored())
        } finally { clearStick() }
    }

    /**
     * A fake DAB+ decoder on the gain control's virtual clock: [ensembles] maps a channel frequency
     * to the time (ms after the decoder's (re)start) when it reports sync, given the gain is at most
     * [syncUpTo] (0.1 dB); every other channel reports "no signal" after [emptyAfterMs] (null:
     * never). Services appear a second after sync. Records the gain at every (re)start and every
     * gain change after a (re)start until the verdict.
     *
     * The times are not measured on a stick. welle.io (ofdm-processor.cpp, scan mode) reports "no
     * signal" after five failed sync attempts, about 0.55 s of samples, and presence at its first
     * successful findIndex, typically 0.1-0.3 s after the start: [emptyAfterMs] 600 follows the
     * first; the later sync times (up to 3 s) are invented to test the bounds.
     */
    private inner class FakeDab(val ensembles: Map<Long, Long>, val emptyAfterMs: Long? = 600, val syncUpTo: Int = Int.MAX_VALUE) {
        var center = 0L
        var startedAt = 0L
        val startGains = mutableListOf<Int>()
        var changedWhileDeciding = 0
        private var deciding = false
        fun gain() = fake.last("setGain") as? Int ?: 0
        fun state(): String {
            val since = clock - startedAt
            val sync = ensembles[center]?.let { since >= it && gain() <= syncUpTo } ?: false
            if (sync) deciding = false
            val signal = if (sync) 1 else if (emptyAfterMs != null && since >= emptyAfterMs && center !in ensembles) 0 else -1
            if (signal == 0) deciding = false
            val services = if (sync && since >= ensembles.getValue(center) + 1_000) """[{"sid":${center / 1000},"label":"S${center / 1000}","bitrate":96,"plus":true}]""" else "[]"
            return """{"signal":$signal,"sync":${if (sync) 1 else 0},"ensemble":"${if (sync) "E" else ""}","services":$services}"""
        }
        fun install() {
            fake.answers["dabTune"] = { a -> center = a[0] as Long; startedAt = clock; startGains += gain(); deciding = true; null }
            fake.answers["dabState"] = { state().toByteArray() }
            // a change after the decoder's bound is the search's own acquisition, which restarts the decoder
            fake.answers["setGain"] = { _ -> if (deciding && clock - startedAt < Radio.dabScanDetectMs(network = false)) changedWhileDeciding++; null }
        }
    }

    /** The search's waits on the virtual clock: the gain control is polled every 150 ms meanwhile, as the poll loop does. */
    private fun virtualScanTime() {
        stopPolling()
        var acc = 0L
        Radio.dabScanSleep = { ms -> acc += ms; while (acc >= 150) { tick.invoke(Radio); clock += 150; acc -= 150 } }
    }

    private fun scanChannel(name: String, freq: Long): Pair<Boolean, Long> = kotlinx.coroutines.runBlocking {
        val t0 = clock
        Radio.dabScanChannel(name, freq) to clock - t0
    }

    private fun dabStick(level: (Long, Int) -> Double = { _, _ -> -60.0 }) {
        set(Radio, "_device", DeviceState.Connected("fake", r820t))
        deviceKey.set(Radio, null)
        fake.answers["centerFrequency"] = { fake.calls.lastOrNull { it.name == "dabTune" }?.args?.first() as? Long ?: 0L }
        fake.answers["sampleRate"] = { 2_048_000 }
        fake.answers["takeLevel"] = {
            val c = fake.answers.getValue("centerFrequency")(emptyList()) as Long
            val g = fake.last("setGain") as? Int ?: 0
            val rms = level(c, g)
            doubleArrayOf(if (rms > -8) 0.01 else 0.0, minOf(rms, -1.0), 300_000.0)
        }
        Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
        set(Radio, "_function", Function.DAB)
        set(Radio, "_dab", Radio.dab.value.copy(channel = "5A", scanning = true))
        Radio::class.java.getDeclaredMethod("applyGain").apply { isAccessible = true }.invoke(Radio)
        virtualScanTime()
    }

    private fun dabStickDone() {
        Radio.dabScanSleep = { kotlinx.coroutines.delay(it) }
        set(Radio, "_dab", Radio.dab.value.copy(scanning = false, channel = ""))
        set(Radio, "_function", Function.IDLE)
        listOf("dabTune", "dabState", "setGain", "centerFrequency", "sampleRate", "takeLevel").forEach { fake.answers.remove(it) }
        clearStick()
    }

    /**
     * 1.17.1 found no station: each channel got a gain acquisition that could still change the gain
     * after the decoder had been restarted for it, and a gain step in the middle of the decoder's
     * sync attempts made it give up. Now the gain is set before the channel is tuned and stays until
     * the decoder's verdict: an ensemble whose sync comes 0.3 to 2 s after the start is found, the
     * gain never changes while the decoder decides, and an empty channel is left as soon as the
     * decoder says so.
     */
    @Test fun dabSearchFindsLateSyncAndLeavesEmptyChannels() {
        dabStick()
        try {
            for (late in listOf(300L, 1_200L, 2_000L)) {
                val dab = FakeDab(mapOf(178_352_000L to late)).apply { install() }
                val (found, ms) = scanChannel("5C", 178_352_000L)
                assert(found) { "sync after $late ms not found" }
                assert(ms <= late + 200) { "sync after $late ms seen after $ms ms" }
                assertEquals("gain changed while the decoder decided", 0, dab.changedWhileDeciding)
                assertEquals("one decoder start", 1, dab.startGains.size)
            }
            FakeDab(emptyMap()).install()
            val (found, ms) = scanChannel("5B", 176_640_000L)
            assert(!found)
            assert(ms <= 800) { "empty channel left after $ms ms" }
            FakeDab(emptyMap(), emptyAfterMs = null).install()  // a decoder that never says
            val (found2, ms2) = scanChannel("5D", 180_064_000L)
            assert(!found2)
            assert(kotlin.math.abs(ms2 - Radio.dabScanDetectMs(network = false)) <= 150) { "left after $ms2 ms, bound ${Radio.dabScanDetectMs(network = false)}" }
        } finally { dabStickDone() }
    }

    /** rtl_tcp: the samples come later; the decoder gets a longer bound (a sync after 3 s is found there, not on USB). */
    @Test fun dabSearchOverRtlTcpWaitsLonger() {
        dabStick()
        try {
            FakeDab(mapOf(178_352_000L to 3_000L)).install()
            assert(!scanChannel("5C", 178_352_000L).first)
            set(Radio, "_source", SourceConfig(true, "10.0.0.2", 1234))
            FakeDab(mapOf(178_352_000L to 3_000L)).install()
            assert(scanChannel("5C", 178_352_000L).first)
            assert(Radio.dabScanDetectMs(network = true) > Radio.dabScanDetectMs(network = false))
            assert(Radio.dabScanAcquireMs(network = true) >= Radio.dabScanAcquireMs(network = false) + AutoGain.ACQUIRE_ROUNDS * 400)
        } finally {
            set(Radio, "_source", SourceConfig(false, "", 1234))
            dabStickDone()
        }
    }

    /**
     * The gain on arrival at a channel: the channel's own stored gain or the profile's start, never
     * what an empty channel before left (1.17.1: the top step) and never changed by the channel
     * before. An ensemble so strong that it overloads at that gain (and finds no sync there) gets an
     * acquisition, and the decoder starts again at the gain found.
     */
    @Test fun dabSearchGainOnArrivalAndOverload() {
        val strong = 180_064_000L
        // 5D overloads at the start gain (clips over about 20 dB); elsewhere noise near the floor
        dabStick { c, g -> if (c == strong) -30.0 + g / 10.0 else -75.0 + g / 10.0 }
        deviceKey.set(Radio, "scan-stick")
        try {
            Radio.prefs.setAutoGainFor("scan-stick", "DAB:5C", 254)
            val dab = FakeDab(mapOf(strong to 400L), syncUpTo = 229).apply { install() }
            val start = AutoGain.nearest(r820t, Radio.DAB_SCAN_START_TENTH)
            for ((name, freq) in listOf("5A" to 174_928_000L, "5B" to 176_640_000L, "5C" to 178_352_000L)) scanChannel(name, freq)
            assertEquals("the search's start gain, the stored gain of 5C", listOf(start, start, 254), dab.startGains)
            dab.startGains.clear()
            val (found, ms) = scanChannel("5D", strong)
            assert(found) { "overloaded ensemble not found" }
            assertEquals("decoder started again after the acquisition", 2, dab.startGains.size)
            assert(dab.startGains[1] <= 229) { "restarted at ${dab.startGains[1]}" }
            assert(ms <= Radio.dabScanDetectMs(false) * 2 + Radio.dabScanAcquireMs(false)) { "took $ms ms" }
            assertEquals("gain changed while the decoder decided", 0, dab.changedWhileDeciding)
            assert(dab.startGains.none { it == r820t.last() })
        } finally { dabStickDone() }
    }

    /**
     * An ensemble that syncs although it clips at the search's gain (its service list might still
     * fail): it is acquired all the same, the decoder starts again at the gain found and syncs.
     */
    @Test fun dabSearchAcquiresAnOverloadedChannelThatSynced() {
        val strong = 180_064_000L
        dabStick { c, g -> if (c == strong) -30.0 + g / 10.0 else -75.0 + g / 10.0 }
        try {
            val dab = FakeDab(mapOf(strong to 200L)).apply { install() }
            val (found, _) = scanChannel("5D", strong)
            assert(found)
            assertEquals("decoder started again after the acquisition", 2, dab.startGains.size)
            assert(dab.startGains[1] < dab.startGains[0]) { "restarted at ${dab.startGains}" }
            // and an ensemble that syncs without overload is not touched
            dab.startGains.clear()
            FakeDab(mapOf(178_352_000L to 200L)).apply { install() }.let { quiet ->
                assert(scanChannel("5C", 178_352_000L).first)
                assertEquals(1, quiet.startGains.size)
            }
        } finally { dabStickDone() }
    }

    /**
     * The decoder may sync before the poll loop has taken a level reading of the channel (it answers
     * 0.1-0.3 s after the tune, the level comes every 150 ms): overload is judged on two readings at
     * least, so an ensemble that syncs at once and clips is still acquired.
     */
    @Test fun dabSearchJudgesOverloadOnTwoReadings() {
        val strong = 180_064_000L
        dabStick { c, g -> if (c == strong) -30.0 + g / 10.0 else -75.0 + g / 10.0 }
        try {
            val dab = FakeDab(mapOf(strong to 0L)).apply { install() }
            assert(scanChannel("5D", strong).first)
            assertEquals("acquired although the sync came before the first reading", 2, dab.startGains.size)
        } finally { dabStickDone() }
    }

    /** The whole search: the counter and the list grow channel by channel while it runs; the gain control decides again afterwards. */
    @Test fun dabSearchCountsWhileItRuns() {
        val ensembles = mapOf(174_928_000L to 500L, 188_928_000L to 700L, 216_928_000L to 400L)
        dabStick()
        set(Radio, "_dab", Radio.dab.value.copy(scanning = false))
        val counts = mutableListOf<Int>()
        try {
            FakeDab(ensembles).install()
            var acc = 0L
            Radio.dabScanSleep = { ms ->
                acc += ms
                while (acc >= 150) { tick.invoke(Radio); clock += 150; acc -= 150 }
                counts += Radio.dab.value.scanFound
            }
            Radio.dabScan()
            val hold = Radio::class.java.getDeclaredField("dabScanHold").apply { isAccessible = true }
            val end = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < end && (Radio.dab.value.scanning || hold.get(Radio) == true)) { idle(); Thread.sleep(5) }
            assertEquals(3, Radio.dab.value.scanFound)
            assertEquals("counted up one by one while running", listOf(0, 1, 2, 3), counts.distinct())
            assert(Radio.dab.value.stations.size >= 3)
            assertEquals("the control decides again", false, hold.get(Radio))
        } finally { dabStickDone() }
    }

    private val autoGainField = Radio::class.java.getDeclaredField("autoGain").apply { isAccessible = true }
    private fun control() = autoGainField.get(Radio) as AutoGain

    /**
     * Ticks for [ms] and counts how often the control starts a quick measurement (an acquisition,
     * which forgets the band's gain, or a check), also one started while another runs.
     */
    private fun quickStarts(ms: Long, each: () -> Unit = {}): Int {
        var n = 0
        repeat(((ms + 149) / 150).toInt()) {
            each()
            val was = control().acquiring
            val band = control().bandTenth
            ticks(150)
            if ((!was && control().acquiring) || (band != null && control().bandTenth == null)) n++
        }
        return n
    }

    /**
     * The tuner filter's width reaches the control from the engine: narrower measures anew and
     * keeps the memory; wider than any width since the acquisition: one quick check, which steps
     * down for a strong neighbour; back and forth between known widths at every poll (zooming,
     * NCO steps): no check, no acquisition, the memory stays.
     */
    @Test fun tunerFilterWidthReachesTheGainControl() {
        var level = -80.0
        var tf = intArrayOf(0, 1_950_000)  // automatic, as wide as 1.92 MS/s
        stickWithBand({ level }, { 145_000_000L })
        fake.answers["tunerFilter"] = { tf }
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
            start(Function.RADIO)
            ticks(2_000)
            level = -45.0; ticks(3_000)  // a strong over: remembered
            level = -80.0; ticks(2_000)
            val g0 = fake.last("setGain") as Int
            val mem = control().memoryTenth
            tf = intArrayOf(1, 700_000)
            assertEquals("narrower: measured anew only", 0, quickStarts(1_500))
            assertEquals(g0, fake.last("setGain"))
            assertEquals(mem, control().memoryTenth)
            tf = intArrayOf(0, 1_950_000)
            assertEquals("back to a known width: no check", 0, quickStarts(1_500))
            val widths = listOf(intArrayOf(1, 700_000), intArrayOf(1, 1_450_000), intArrayOf(0, 1_950_000))
            var k = 0
            assertEquals("a width change at every poll: no check", 0, quickStarts(30_000) { tf = widths[k++ % widths.size] })
            assertEquals(g0, fake.last("setGain"))
            assertEquals(mem, control().memoryTenth)
            level = -40.0  // wider than ever: a strong neighbour comes in
            tf = intArrayOf(0, 2_430_000)
            assertEquals("wider than ever: one check", 1, quickStarts(1_500))
            assert((fake.last("setGain") as Int) < g0) { "wider: ${fake.last("setGain")}" }
            assertEquals(mem, control().memoryTenth)
        } finally { clearStick(); fake.answers.remove("tunerFilter") }
    }

    /**
     * "Fokus" changes the sample rate (and with it the filter width): one acquisition per switch,
     * also when the engine's new width is seen a poll after the new rate; what is stored then is
     * the result, under the same key.
     */
    @Test fun focusAcquiresOnce() {
        for (lag in listOf(false, true)) {
            var narrow = false
            var tf = intArrayOf(0, 1_950_000)
            stickWithBand({ -80.0 }, { 145_000_000L }, rate = { if (fake.last("setAnalogNarrow") == true) 240_000 else 1_920_000 })
            fake.answers["tunerFilter"] = { tf }
            deviceKey.set(Radio, "focus-stick-$lag")
            fun width() = if (narrow) intArrayOf(1, 350_000) else intArrayOf(0, 1_950_000)
            try {
                Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
                Radio.setDemod(Demod.NFM)
                start(Function.RADIO)
                ticks(5_000)
                for (on in listOf(true, false)) {
                    Radio.setFocus(on)
                    narrow = on
                    if (!lag) tf = width()
                    var first = true
                    val n = quickStarts(5_000) { if (lag && !first) tf = width(); first = false }
                    assertEquals("Fokus $on (filter seen a poll later: $lag): acquisitions", 1, n)
                    assertEquals(false, control().acquiring)
                    assertEquals(control().bandTenth, Radio.prefs.autoGainFor("focus-stick-$lag", "RADIO:NFM"))
                }
            } finally {
                Radio.setFocus(false)
                clearStick()
                fake.answers.remove("tunerFilter")
                Radio.stop(); idle()
            }
        }
    }

    /**
     * "Gain-Regelung": "App" runs the app's control (an acquisition, a stored gain), "Stick" the tuner's
     * AGC (the engine gets the value for tuner AGC, the app's control stops and its stored gain is
     * not touched); a fixed value overrides both.
     */
    @Test fun gainModeSwitch() {
        stickWithBand({ -60.0 }, { 98_000_000L })
        deviceKey.set(Radio, "mode-stick")
        val modeBefore = Radio.settings.value.gainMode
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO, gainMode = GainMode.APP) }
            Radio.setDemod(Demod.NFM)
            start(Function.RADIO)
            ticks(3_000)
            assertEquals("App: the app", false, Radio.gainStick.value)
            assertNotEquals(Engine.GAIN_AUTO, fake.last("setGain"))
            val stored = Radio.prefs.autoGainFor("mode-stick", "RADIO:NFM")
            assert(stored != null) { "the app's gain stored" }
            Radio.updateSettings { it.copy(gainMode = GainMode.STICK) }
            ticks(300)
            assertEquals("Stick: the stick", true, Radio.gainStick.value)
            assertEquals(Engine.GAIN_AUTO, fake.last("setGain"))
            assertEquals(null, Radio.autoGainDb.value)
            ticks(5_000)
            assertEquals("the stick's AGC is left alone", Engine.GAIN_AUTO, fake.last("setGain"))
            assertEquals("stored gain untouched", stored, Radio.prefs.autoGainFor("mode-stick", "RADIO:NFM"))
            Radio.updateSettings { it.copy(gainMode = GainMode.APP) }
            ticks(150)
            assertEquals("back to the app: it acquires", true, control().acquiring)
            assertEquals(false, Radio.gainStick.value)
            // forced: the app on WFM, the stick on NFM
            Radio.updateSettings { it.copy(gainMode = GainMode.STICK) }
            ticks(300)
            assertEquals(true, Radio.gainStick.value)
            assertEquals(Engine.GAIN_AUTO, fake.last("setGain"))
            Radio.updateSettings { it.copy(gainMode = GainMode.APP) }
            Radio.setDemod(Demod.WFM)
            ticks(300)
            assertEquals(false, Radio.gainStick.value)
            assertNotEquals(Engine.GAIN_AUTO, fake.last("setGain"))
            // a fixed value overrides every position
            Radio.updateSettings { it.copy(gain = 280, gainMode = GainMode.STICK) }
            ticks(300)
            assertEquals(280, fake.last("setGain"))
            assertEquals(false, Radio.gainStick.value)
        } finally {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO, gainMode = modeBefore) }
            Radio.setDemod(Demod.NFM)
            clearStick()
        }
    }

    /** A tuner without AGC (FC0012): "Stick" would do nothing there, so the app regulates and says so. */
    @Test fun gainModeOnATunerWithoutAgc() {
        stickWithBand({ -60.0 }, { 98_000_000L }, gains = listOf(-99, -40, 71, 179, 192))
        set(Radio, "_device", DeviceState.Connected("Generic RTL2832U, Tuner FC0012", listOf(-99, -40, 71, 179, 192)))
        val modeBefore = Radio.settings.value.gainMode
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO, gainMode = GainMode.STICK) }
            Radio.setDemod(Demod.WFM)
            start(Function.RADIO)
            ticks(300)
            assertEquals(false, Radio.gainStick.value)
            assertEquals(true, Radio.stickAgcMissing.value)
            assertNotEquals(Engine.GAIN_AUTO, fake.last("setGain"))
        } finally {
            Radio.updateSettings { it.copy(gainMode = modeBefore) }
            Radio.setDemod(Demod.NFM)
            clearStick()
        }
    }

    /** DAB+ search with the stick's AGC: no acquisition per channel, the decoder is not restarted for a gain, the gain stays the tuner's AGC. */
    @Test fun dabSearchWithTheStick() {
        var center = 174_928_000L
        stickWithBand({ c -> if (c == 174_928_000L) -45.0 else -90.0 }, { center })
        fake.answers["dabTune"] = { a -> center = a[0] as Long; null }
        val modeBefore = Radio.settings.value.gainMode
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO, gainMode = GainMode.STICK) }
            set(Radio, "_function", Function.DAB)
            set(Radio, "_dab", Radio.dab.value.copy(channel = "5A", scanning = true))
            Radio::class.java.getDeclaredMethod("applyGain").apply { isAccessible = true }.invoke(Radio)
            assertEquals(true, Radio.gainStick.value)
            fake.clear()
            virtualScanTime()
            kotlinx.coroutines.runBlocking { Radio.dabScanChannel("5B", 176_640_000L) }
            Radio.dabScanSleep = { kotlinx.coroutines.delay(it) }
            assertEquals("tuned once, no restart for a gain", 1, fake.count("dabTune"))
            assertEquals("no gain set by the app", 0, synchronized(fake.calls) { fake.calls.count { it.name == "setGain" && it.args[0] != Engine.GAIN_AUTO } })
        } finally {
            set(Radio, "_dab", Radio.dab.value.copy(scanning = false, channel = ""))
            set(Radio, "_function", Function.IDLE)
            Radio.updateSettings { it.copy(gainMode = modeBefore) }
            fake.answers.remove("dabTune")
            clearStick()
        }
    }

    /**
     * The front end's hook: narrower keeps what is known (here the memory of a strong over, which
     * holds the gain down), wider may step down at once.
     */
    @Test fun gainFrontEndHook() {
        var level = -80.0
        stickWithBand({ level }, { 145_000_000L })
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
            start(Function.RADIO)
            ticks(2_000)
            val top = fake.last("setGain") as Int
            level = -45.0; ticks(3_000)  // a strong over: down to where it fits, remembered
            level = -80.0; ticks(2_000)
            val g0 = fake.last("setGain") as Int
            assert(g0 < top) { "after the over: $top -> $g0" }
            Radio.gainFrontEndChanged(widened = false)
            ticks(1_500)
            assertEquals("narrower: the memory still holds the gain", g0, fake.last("setGain"))
            level = -40.0  // the wider filter lets a stronger neighbour in
            Radio.gainFrontEndChanged(widened = true)
            ticks(1_200)
            assert((fake.last("setGain") as Int) < g0) { "wider: ${fake.last("setGain")}" }
        } finally { clearStick() }
    }
    /** Every function starts and stops cleanly; stopping leaves the receiver unmuted. */
    @Test fun everyFunctionStartsAndStops() {
        for (f in starts.keys) {
            start(f)
            Radio.stop(); idle()
            assertEquals(Function.IDLE, Radio.function.value)
            assertNotEquals("$f left the receiver muted", true, fake.last("setAudioMuted"))
        }
    }

    /** After any function, the radio plays: not muted, full volume, the user's AFC, no Morse decoder unless chosen. */
    @Test fun nothingIsLeftForTheRadio() {
        for (f in starts.keys) {
            start(f)
            Radio.stop(); idle()
            fake.clear()
            start(Function.RADIO)
            val muted = fake.last("setAudioMuted")
            assertNotEquals("$f -> RADIO: muted", true, muted)
            assertEquals("$f -> RADIO: AFC", false, fake.last("setAfc"))
            assertEquals("$f -> RADIO: Morse decoder", false, fake.last("setCwDecoder"))
            Radio.stop(); idle()
        }
    }

    /** The pager's listen switch only acts on the pager. */
    /** Pager wideband: the known channels within 500 kHz, and the whole band from the stick. */
    @Test fun pagerWideband() {
        assertEquals(listOf(147_300_000L, 147_325_000L, 147_375_000L, 147_400_000L), pagerWideChannels(147_325_000))
        assertEquals(listOf(169_650_000L, 169_700_000L), pagerWideChannels(169_700_000))
        assertEquals(listOf(439_987_500L), pagerWideChannels(439_987_500))
        assertEquals("a typed channel joins", listOf(147_300_000L, 147_325_000L, 147_375_000L, 147_400_000L, 147_500_000L), pagerWideChannels(147_500_000))
        try {
            Radio.setPagerFreq(147_325_000)
            Radio.setPagerWide(true)
            start(Function.PAGER)
            val narrow = synchronized(fake.calls) { fake.calls.lastOrNull { it.name == "setAnalogNarrow" }?.args?.first() }
            assertEquals("wideband takes the whole band", false, narrow)
        } finally {
            Radio.stop(); idle()
            Radio.setPagerWide(false)
        }
    }

    @Test fun pagerListenSwitchDoesNotMuteTheRadio() {
        start(Function.RADIO)
        fake.clear()
        Radio.setPagerListen(true)
        Radio.setPagerListen(false)
        assertNotEquals("radio muted by the pager switch", true, fake.last("setAudioMuted"))
        Radio.stop(); idle()
        start(Function.PAGER)
        Radio.setPagerListen(true)
        assertEquals(false, fake.last("setAudioMuted"))
        Radio.setPagerListen(false)
        assertEquals(true, fake.last("setAudioMuted"))
    }

    /** A settings change (gain, ppm …) keeps the AFC the function set, whatever the radio's switch says. */
    @Test fun settingsChangeKeepsTheAfcOfTheFunction() {
        Radio.setAfc(true)
        val expected = mapOf(Function.DCF77 to false, Function.VDL2 to false, Function.TETRA to false, Function.TETRAPOL to false, Function.P25 to false, Function.MPT1327 to false, Function.SONDE to true, Function.RADIO to true)
        for ((f, afc) in expected) {
            start(f)
            Radio.updateSettings { it.copy(gain = it.gain) }
            idle()
            assertEquals("$f: AFC after a settings change", afc, fake.last("setAfc"))
            Radio.stop(); idle()
        }
        Radio.setAfc(false)
    }

    /** The Morse decoder is off while DCF77 uses the CW receiver, and on again back in the radio. */
    @Test fun morseDecoderOffUnderDcf77() {
        Radio.setCwDecode(true)
        start(Function.RADIO)
        assertEquals(true, fake.last("setCwDecoder"))
        start(Function.DCF77)
        assertEquals(false, fake.last("setCwDecoder"))
        start(Function.RADIO)
        assertEquals(true, fake.last("setCwDecoder"))
        Radio.setCwDecode(false)
    }

    /**
     * Tone signalling runs only in the radio's NFM: a new frequency stops the decoders at once and
     * starts them anew once it stays; another demodulator, another function and a stop end them,
     * and no process is left behind.
     */
    @Test fun toneSignalsFollowTheRadio() {
        val before = Radio.toneSignals
        val tools = java.util.Collections.synchronizedList(mutableListOf<FakeToneTool>())
        val two = setOf(ToneSystem.DTMF, ToneSystem.ZVEI1)
        // n processes made, and taken over: they come up before the runner commits them
        fun waitFor(n: Int) {
            val end = System.currentTimeMillis() + 5_000
            while ((tools.size < n || Radio.toneSignals.runningSystems() == null) && System.currentTimeMillis() < end) Thread.sleep(5)
            assertEquals(n, tools.size)
        }
        fun allStopped() = synchronized(tools) { tools.all { it.stopped } }
        Radio.toneSignals = ToneSignalRunner { FakeToneTool().also { tools += it } }
        try {
            Radio.setDemod(Demod.NFM)
            start(Function.RADIO)
            Radio.setToneSystems(two)
            waitFor(2)
            val f = Radio.analog.value.freq
            assert(Radio.toneSignals.isRunning(f, two))
            Radio.tune(f + 12_500)
            assert(allStopped()) { "a new frequency stops the decoders at once" }
            waitFor(4)
            assert(Radio.toneSignals.isRunning(f + 12_500, two))
            Radio.setDemod(Demod.AM)
            assert(allStopped()) { "AM: no tone signalling" }
            Thread.sleep(600)
            assertEquals(4, tools.size)
            Radio.setDemod(Demod.NFM)
            waitFor(6)
            start(Function.DCF77)
            assert(allStopped()) { "another function ends them" }
            start(Function.RADIO)
            Radio.setDemod(Demod.NFM)
            waitFor(8)
            Radio.stop(); idle()
            assert(allStopped()) { "a stop ends them" }
            Thread.sleep(600)
            assertEquals(8, tools.size)
            @Suppress("UNCHECKED_CAST")
            assertEquals(0, (fake.last("setPcmTaps") as Array<String>).size)
        } finally {
            Radio.setToneSystems(emptySet())
            Radio.toneSignals = before
        }
    }

    private val scanHost get() = Radio::class.java.getDeclaredField("scanHost").apply { isAccessible = true }.get(Radio) as Scanner.Host

    /**
     * The scanner moving on while the tone decoders are coming up (their start has passed its wait):
     * the start is thrown away, nothing takes the tap and nothing is put down for the channel left.
     */
    @Test fun toneSignalsStartLosesAgainstTheScannerMovingOn() {
        val before = Radio.toneSignals
        val tools = java.util.Collections.synchronizedList(mutableListOf<FakeToneTool>())
        val inStart = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        Radio.toneSignals = ToneSignalRunner {
            FakeToneTool().also { t -> t.beforeStart = { inStart.countDown(); go.await(5, java.util.concurrent.TimeUnit.SECONDS) }; tools += t }
        }
        try {
            Radio.setDemod(Demod.NFM)
            start(Function.RADIO)
            Radio.setToneSystems(setOf(ToneSystem.DTMF))
            assert(inStart.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "the start did not come" }
            scanHost.onWindow(Radio.analog.value.center)
            go.countDown()
            Thread.sleep(500)
            assertEquals(null, Radio.toneSignals.runningSystems())
            assert(synchronized(tools) { tools.all { it.stopped } })
            assert(synchronized(fake.calls) { fake.calls.filter { it.name == "setPcmTaps" }.all { (it.args[0] as Array<*>).isEmpty() } }) { "a tap was set" }
            tools[0].line("DTMF: 1")
            assertEquals(0, Radio.toneSignals.log.value.size)
        } finally {
            go.countDown()
            Radio.setToneSystems(emptySet())
            Radio.toneSignals = before
        }
    }

    /**
     * Scanner: on a channel the decoders start without the 300 ms wait, keep running from channel
     * to channel (no new process), put lines down for the channel heard and none between channels;
     * after the scan they go on for the radio's channel.
     */
    @Test fun toneSignalsFollowTheScanner() {
        val before = Radio.toneSignals
        val tools = java.util.Collections.synchronizedList(mutableListOf<FakeToneTool>())
        // n processes made, and taken over: they come up before the runner commits them
        fun waitFor(n: Int) {
            val end = System.currentTimeMillis() + 5_000
            while ((tools.size < n || Radio.toneSignals.runningSystems() == null) && System.currentTimeMillis() < end) Thread.sleep(5)
            assertEquals(n, tools.size)
        }
        var now = 0L  // the runner's clock: moved past its guard after each new channel
        Radio.toneSignals = ToneSignalRunner({ now }) { FakeToneTool().also { tools += it } }
        try {
            Radio.setDemod(Demod.NFM)
            start(Function.RADIO)
            Radio.setToneSystems(setOf(ToneSystem.ZVEI1))
            waitFor(1)
            Radio.toneRestartMs = 600_000  // a start that waited would not come within this test
            scanHost.onWindow(0)
            scanHost.onListen(ScanChannel(446_006_250, Demod.NFM, 12_500, ""), 0)
            now += 1_000
            tools[0].line("ZVEI1: 12345")
            scanHost.onWindow(0)
            tools[0].line("ZVEI1: 99999")  // between channels: dropped
            scanHost.onListen(ScanChannel(446_018_750, Demod.NFM, 12_500, ""), 0)
            now += 1_000
            tools[0].line("ZVEI1: 54321")
            assertEquals(1, tools.size)
            assertEquals(listOf("54321" to 446_018_750L, "12345" to 446_006_250L), Radio.toneSignals.log.value.map { it.text to it.freqHz })
            // an AM channel ends them, the next NFM channel starts them at once: with the wait of a
            // start by hand set to 10 minutes, they could not come otherwise
            scanHost.onListen(ScanChannel(118_100_000, Demod.AM, 8_333, ""), 0)
            assert(tools[0].stopped)
            scanHost.onListen(ScanChannel(446_031_250, Demod.NFM, 12_500, ""), 0)
            waitFor(2)
            assert(Radio.toneSignals.isRunning(446_031_250, setOf(ToneSystem.ZVEI1)))
            scanHost.onScanStopped()
            assert(Radio.toneSignals.isRunning(Radio.analog.value.freq, setOf(ToneSystem.ZVEI1)))
            assertEquals(2, tools.size)
            Radio.clearToneLog()
        } finally {
            Radio.toneRestartMs = 300
            Radio.setToneSystems(emptySet())
            Radio.toneSignals = before
        }
    }

    /** A call silences the radio; after a stop during the call the next start is audible again. */
    @Test fun volumeComesBackAfterATransientFocusLoss() {
        start(Function.RADIO)
        // the listener of the request the radio holds (what Android calls on a phone call)
        val req = Radio.javaClass.getDeclaredField("focusRequest").apply { isAccessible = true }.get(Radio)!!
        val listener = req.javaClass.getMethod("getOnAudioFocusChangeListener").invoke(req) as AudioManager.OnAudioFocusChangeListener
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(0f, fake.last("setVolume"))
        Radio.stop(); idle()
        start(Function.RADIO)
        assertEquals("silent after the call", 1f, fake.last("setVolume"))
    }

    private fun focusListener(): AudioManager.OnAudioFocusChangeListener {
        val req = Radio.javaClass.getDeclaredField("focusRequest").apply { isAccessible = true }.get(Radio)!!
        return req.javaClass.getMethod("getOnAudioFocusChangeListener").invoke(req) as AudioManager.OnAudioFocusChangeListener
    }

    /** The AudioManager the radio uses (from the application of the first test). */
    private val audio get() = shadowOf(Radio.javaClass.getDeclaredField("audioManager").apply { isAccessible = true }.get(Radio) as AudioManager)

    /** A function started during a call stays silent until the call is over, and is audible then. */
    /** Issue #56: a position entered by hand stays until «Bestimmen» asks for the phone's again. */
    @Test fun manualLocationStays() {
        try {
            Radio.setManualLocation(47.5, 8.7)
            assertEquals(47.5 to 8.7, Radio.lastLocation())
            assertEquals("kept over the next start", 47.5 to 8.7, Radio.lastLocation())
            Radio.lastLocation(fromPhone = true)
            assertEquals(false, Radio.prefs.obsManual)
        } finally { Radio.prefs.obsManual = false }
    }

    /** The user's own quick-select entries: stored, renamed (favourite follows), refused names, deleted. */
    @Test fun userPresets() {
        Radio.userPresets.value.forEach { Radio.deleteUserPreset(it) }
        val p = app.pocketspectra.data.BandPreset(" Relais ", "HB9W", 438_412_500, Demod.NFM, 12_500, 12_500, custom = true)
        assertEquals(true, Radio.saveUserPreset(p))
        assertEquals(listOf("Relais"), Radio.userPresets.value.map { it.nameDe })
        assertEquals("stored", Radio.userPresets.value, Radio.prefs.userPresets)
        assertEquals("a built-in name is refused", false, Radio.saveUserPreset(p.copy(nameDe = "Flugfunk")))
        assertEquals(false, Radio.saveUserPreset(p.copy(nameDe = "  ")))
        app.pocketspectra.ui.DigitalNav.load(Function.IDLE)
        app.pocketspectra.ui.DigitalNav.favorites.value.forEach { app.pocketspectra.ui.DigitalNav.toggleFavorite(it) }
        assertEquals(true, app.pocketspectra.ui.DigitalNav.toggleFavorite("band:Relais"))
        assertEquals(438_412_500L, app.pocketspectra.ui.bandFavorite("band:Relais")?.freq)
        val old = Radio.userPresets.value.single()
        Radio.saveUserPreset(old.copy(nameDe = "Brütten", freq = 438_400_000), old)
        assertEquals(listOf("band:Brütten"), app.pocketspectra.ui.DigitalNav.favorites.value)
        assertEquals(438_400_000L, app.pocketspectra.ui.bandFavorite("band:Brütten")?.freq)
        Radio.saveUserPreset(p.copy(nameDe = "Zweiter"))
        Radio.moveUserPreset(Radio.userPresets.value.last(), -1)
        assertEquals(listOf("Zweiter", "Brütten"), Radio.userPresets.value.map { it.nameDe })
        // the name of another own entry is refused: new or renamed, it would drop that entry
        val zweiter = Radio.userPresets.value.first()
        assertEquals("a new entry with a used name", false, Radio.saveUserPreset(p.copy(nameDe = " Brütten ", freq = 145_500_000)))
        assertEquals("renamed to a used name", false, Radio.saveUserPreset(zweiter.copy(nameDe = "Brütten"), zweiter))
        assertEquals(listOf("Zweiter", "Brütten"), Radio.userPresets.value.map { it.nameDe })
        assertEquals(438_400_000L, Radio.userPresets.value.last().freq)
        assertEquals("an entry keeps its own name", true, Radio.saveUserPreset(zweiter.copy(freq = 145_500_000), zweiter))
        val list = Radio.userPresets.value
        assertEquals(true, Radio.userPresetNameTaken("Brütten", null, list))
        assertEquals(true, Radio.userPresetNameTaken(" Brütten", zweiter, list))
        assertEquals(false, Radio.userPresetNameTaken("Zweiter", zweiter, list))
        assertEquals(false, Radio.userPresetNameTaken("Dritter", null, list))
        Radio.userPresets.value.forEach { Radio.deleteUserPreset(it) }
        assertEquals(emptyList<String>(), app.pocketspectra.ui.DigitalNav.favorites.value)
        assertEquals(emptyList<app.pocketspectra.data.BandPreset>(), Radio.prefs.userPresets)
    }

    @Test fun decoderPresets() {
        Radio.userPresets.value.forEach { Radio.deleteUserPreset(it) }
        val p = app.pocketspectra.data.BandPreset("POCSAG", "", 147_325_000, Demod.NFM, 12_500, custom = true, decoder = "PAGER")
        assertEquals(true, Radio.saveUserPreset(p))
        assertEquals("stored with its decoder", "PAGER", Radio.prefs.userPresets.single().decoder)
        assertEquals("JSON keeps the decoder", p.copy(hf = false), app.pocketspectra.data.presetsFromJson(app.pocketspectra.data.presetsToJson(listOf(p))).single())
        assertEquals("old entries without decoder are analog", null, app.pocketspectra.data.presetsFromJson("""[{"name":"A","freq":145500000}]""").single().decoder)
        assertEquals("no analog band favourite", null, app.pocketspectra.ui.bandFavorite("band:POCSAG"))
        Radio.setPagerFreq(439_987_500)
        app.pocketspectra.ui.applyUserPreset(Radio.userPresets.value.single())
        assertEquals(147_325_000L, Radio.pagerFreq.value)
        assertEquals("PAGER", app.pocketspectra.ui.DigitalNav.mode.value)
        start(Function.PAGER)
        assertEquals("current setting takes the running decoder", "PAGER", app.pocketspectra.ui.currentPreset().decoder)
        assertEquals(147_325_000L, app.pocketspectra.ui.currentPreset().freq)
        Radio.stop(); idle()
        Radio.userPresets.value.forEach { Radio.deleteUserPreset(it) }
    }

    @Test fun startDuringACallStaysSilent() {
        start(Function.RADIO)
        focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        Radio.stop(); idle()
        try {
            audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_DELAYED)
            fake.clear()
            start(Function.RADIO)
            assertEquals("audible during the call", 0f, fake.last("setVolume"))
            focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals(1f, fake.last("setVolume"))
            Radio.stop(); idle()
            // refused: the volume is not turned up
            audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            Radio.startDcf77(); idle()
            fake.clear()
            Radio.setDcf77Listen(true)
            assertNotEquals("volume turned up without the focus", 1f, fake.last("setVolume"))
        } finally {
            audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            Radio.setDcf77Listen(false)
        }
    }

    /** Another app takes the sound for good: a listening data function goes silent and asks again later. */
    @Test fun permanentLossSilencesADataFunction() {
        start(Function.PAGER)
        Radio.setPagerListen(true)
        try {
            assertEquals(true, holdsFocus())
            fake.clear()
            focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            pump(200)
            assertEquals(Function.PAGER, Radio.function.value)
            assertEquals("still playing over the other app", 0f, fake.last("setVolume"))
            assertEquals("focus not asked for again", false, holdsFocus())
            Radio.setPagerListen(false)
            Radio.setPagerListen(true)
            assertEquals(true, holdsFocus())
            assertEquals(1f, fake.last("setVolume"))
        } finally { Radio.setPagerListen(false) }
    }

    /** A notification refresh from a background thread (RDS, DAB) that lands after the service ended posts nothing. */
    @Test fun noNotificationAfterTheServiceEnded() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val running = app.pocketspectra.RadioService::class.java.getDeclaredField("running").apply { isAccessible = true }
        val nm = shadowOf(ctx.getSystemService(android.app.NotificationManager::class.java))
        running.setBoolean(null, true)
        try {
            val t = Thread { app.pocketspectra.RadioService.refresh(ctx) }
            t.start(); t.join()
            // onDestroy on the main thread before the refresh got there
            running.setBoolean(null, false)
            idle()
            assertEquals("notification after the service ended", 0, nm.allNotifications.size)
        } finally { running.setBoolean(null, false) }
    }

    /** Runs the main looper for [ms] while background jobs work. */
    private fun pump(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { idle(); Thread.sleep(10) }
    }

    /**
     * Stop during a slow connect, then connect again: the new attempt waits for the cancelled one,
     * which closes what it opened; the two never open at the same time, and the new connection
     * stays open.
     */
    @Test fun cancelledConnectDoesNotCrossTheNextOne() {
        set(Radio, "_source", SourceConfig(true, "10.0.0.2", 1234))
        set(Radio, "_device", DeviceState.NoDevice)
        val inFlight = java.util.concurrent.atomic.AtomicInteger()
        var overlap = false
        var first = true
        fake.answers["openTcp"] = {
            if (inFlight.incrementAndGet() > 1) overlap = true
            if (first) { first = false; Thread.sleep(900) }
            inFlight.decrementAndGet()
            5
        }
        try {
            Radio.connect()
            pump(400)  // the first attempt is inside its (slow) open
            Radio.stop()
            Radio.connect()
            pump(2_500)
            val calls = synchronized(fake.calls) { fake.calls.map { it.name }.filter { it == "openTcp" || it == "close" } }
            assertEquals(false, overlap)
            assertEquals(2, calls.count { it == "openTcp" })
            val old = calls.indexOf("openTcp")
            assertEquals("the cancelled attempt left its connection open: $calls", true, calls.subList(old, calls.lastIndexOf("openTcp")).contains("close"))
            assertEquals("openTcp", calls.last())
            assertEquals(true, Radio.device.value is DeviceState.Connected)
        } finally {
            fake.answers.remove("openTcp")
            set(Radio, "_source", SourceConfig(false, "", 1234))
        }
    }

    /**
     * Stop after the connection is open but before the main thread has taken it over: the
     * connection is closed again, not left open (the server would stay busy for others).
     */
    @Test fun stopRightAfterTheOpenClosesTheConnection() {
        set(Radio, "_source", SourceConfig(true, "10.0.0.2", 1234))
        set(Radio, "_device", DeviceState.NoDevice)
        val inOpen = java.util.concurrent.atomic.AtomicBoolean(false)
        fake.answers["openTcp"] = { inOpen.set(true); Thread.sleep(200); 5 }
        try {
            fake.clear()
            Radio.connect()
            val end = System.currentTimeMillis() + 3_000
            while (!inOpen.get() && System.currentTimeMillis() < end) { idle(); Thread.sleep(5) }
            assertEquals(true, inOpen.get())
            // the open returns and the hand-over to the main thread is queued, not yet run
            Thread.sleep(500)
            Radio.stop()
            pump(500)
            val calls = synchronized(fake.calls) { fake.calls.map { it.name }.filter { it == "openTcp" || it == "close" } }
            assertEquals("connection left open: $calls", "close", calls.last())
            assertEquals(false, Radio.device.value is DeviceState.Connected)
        } finally {
            fake.answers.remove("openTcp")
            set(Radio, "_source", SourceConfig(false, "", 1234))
        }
    }

    /** Stopping a scan while its coroutine is about to mute: the radio must end up unmuted. */
    @Test fun scanStopIsNotFollowedByALateMute() {
        start(Function.RADIO)
        val release = java.util.concurrent.CountDownLatch(1)
        val inMute = java.util.concurrent.CountDownLatch(1)
        fake.answers["setAudioMuted"] = { a ->
            if (a[0] == true && Looper.myLooper() != Looper.getMainLooper()) { inMute.countDown(); release.await(2, java.util.concurrent.TimeUnit.SECONDS) }
            Unit
        }
        try {
            Radio.startScan(listOf(ScanChannel(145_500_000, app.pocketspectra.data.Demod.NFM, 12_500, "A"), ScanChannel(145_600_000, app.pocketspectra.data.Demod.NFM, 12_500, "B")))
            assertEquals(true, inMute.await(2, java.util.concurrent.TimeUnit.SECONDS))
            Thread { Thread.sleep(300); release.countDown() }.start()
            Radio.stopScan()
            pump(500)
            assertEquals("radio muted after the scan was stopped", false, fake.last("setAudioMuted"))
        } finally { fake.answers.remove("setAudioMuted"); release.countDown() }
    }

    /** The search steps up to the band's end and then starts again at its start, also when it started at the end. */
    @Test fun searchStepsWrapToTheBandStart() {
        assertEquals(390_025_000L, Radio.nextSearchHz(390_000_000, 25_000, 390_000_000, 395_000_000))
        assertEquals(395_000_000L, Radio.nextSearchHz(394_975_000, 25_000, 390_000_000, 395_000_000))
        assertEquals("past the end: the band's start", 390_000_000L, Radio.nextSearchHz(395_000_000, 25_000, 390_000_000, 395_000_000))
        // started at the band's end: a round goes through the band, never the same carrier twice in a row
        var f = 395_000_000L
        val seen = (1..201).map { f = Radio.nextSearchHz(f, 25_000, 390_000_000, 395_000_000); f }
        assertEquals(390_000_000L, seen.first())
        assertEquals(395_000_000L, seen.last())
        assertEquals(201, seen.toSet().size)
    }

    /** Leaving TETRA while its carrier search is in a step: nothing of the search acts on the next function. */
    @Test fun tetraSearchStopsWithTheFunction() {
        start(Function.TETRA)
        val inStep = java.util.concurrent.CountDownLatch(1)
        fake.answers["analogTune"] = { a ->
            if (Looper.myLooper() != Looper.getMainLooper()) { inStep.countDown(); Thread.sleep(300) }
            a[0]
        }
        try {
            Radio.searchTetra(Radio.tetraFreq.value + 1_000_000)
            pump(100)
            inStep.await(1, java.util.concurrent.TimeUnit.SECONDS)
            start(Function.RADIO)
            fake.clear()
            pump(1_000)
            assertEquals("TETRA decoder started after leaving TETRA", 0, fake.count("setTetraDecoder").let { n -> if (fake.last("setTetraDecoder") == true) n else 0 })
            assertEquals("retuned by the search after leaving TETRA", 0, fake.count("analogTune"))
        } finally { fake.answers.remove("analogTune") }
    }

    /** Leaving Tetrapol while its carrier search is in a step: the search neither retunes nor starts its decoder again. */
    @Test fun tetrapolSearchStopsWithTheFunction() {
        start(Function.TETRAPOL)
        val inStep = java.util.concurrent.CountDownLatch(1)
        fake.answers["analogTune"] = { a ->
            if (Looper.myLooper() != Looper.getMainLooper()) { inStep.countDown(); Thread.sleep(300) }
            a[0]
        }
        try {
            Radio.searchTetrapol(Radio.tetrapolFreq.value, Radio.tetrapolFreq.value + 1_000_000)
            pump(100)
            inStep.await(1, java.util.concurrent.TimeUnit.SECONDS)
            start(Function.RADIO)
            fake.clear()
            pump(1_000)
            assertEquals("Tetrapol decoder started after leaving Tetrapol", 0, fake.count("setTetrapolDecoder").let { n -> if (fake.last("setTetrapolDecoder") == true) n else 0 })
            assertEquals("retuned by the search after leaving Tetrapol", 0, fake.count("analogTune"))
            assertEquals(false, Radio.tetrapolSearching.value)
        } finally { fake.answers.remove("analogTune") }
    }

    /** Leaving P25 while its carrier search is in a step: the search neither retunes nor starts its decoder again. */
    @Test fun p25SearchStopsWithTheFunction() {
        start(Function.P25)
        val inStep = java.util.concurrent.CountDownLatch(1)
        fake.answers["analogTune"] = { a ->
            if (Looper.myLooper() != Looper.getMainLooper()) { inStep.countDown(); Thread.sleep(300) }
            a[0]
        }
        try {
            Radio.searchP25(Radio.p25Freq.value, Radio.p25Freq.value + 1_000_000)
            pump(100)
            inStep.await(1, java.util.concurrent.TimeUnit.SECONDS)
            start(Function.RADIO)
            fake.clear()
            pump(1_000)
            assertEquals("P25 decoder started after leaving P25", 0, fake.count("setP25Decoder").let { n -> if (fake.last("setP25Decoder") == true) n else 0 })
            assertEquals("retuned by the search after leaving P25", 0, fake.count("analogTune"))
            assertEquals(false, Radio.p25Searching.value)
        } finally { fake.answers.remove("analogTune") }
    }

    private fun stickOpened() { Radio.javaClass.getDeclaredMethod("onOpened").apply { isAccessible = true }.invoke(Radio); idle() }

    /** A DAB station started before the stick was there plays once the stick is open. */
    @Test fun dabStartWaitsForTheStick() {
        set(Radio, "_device", DeviceState.NoDevice)
        Radio.dabPlay(app.pocketspectra.data.DabStation(0xD3A2, "SWR3", "SWR BW S", "8D", 128))
        idle()
        assertEquals(Function.IDLE, Radio.function.value)
        stickOpened()
        assertEquals(Function.DAB, Radio.function.value)
    }

    /** A start called off with "Stop" does not start when the stick comes later. */
    @Test fun stoppedStartDoesNotComeBackWithTheStick() {
        set(Radio, "_device", DeviceState.NoDevice)
        Radio.startRadio()
        idle()
        Radio.stop()
        stickOpened()
        assertEquals(Function.IDLE, Radio.function.value)
    }

    private fun holdsFocus() = Radio.javaClass.getDeclaredField("focusRequest").apply { isAccessible = true }.get(Radio) != null

    /** Audio focus follows what plays: voice mode changes and the listen switches of the data functions. */
    @Test fun focusFollowsWhatPlays() {
        Radio.setVoiceMode(VoiceMode.DSTAR)
        start(Function.DIGIVOICE)
        assertEquals("D-STAR is silent", false, holdsFocus())
        Radio.setVoiceMode(VoiceMode.DMR)
        assertEquals("DMR speaks", true, holdsFocus())
        Radio.stop(); idle()
        start(Function.PAGER)
        assertEquals(false, holdsFocus())
        Radio.setPagerListen(true)
        assertEquals("listening to the pager", true, holdsFocus())
        Radio.setPagerListen(false)
        assertEquals(false, holdsFocus())
    }

    /**
     * D-12: NXDN48 and NXDN96 start the NXDN decoder at their rate with their channel filter (and
     * only it: DMR and dPMR off), switching to DMR stops it; the channel scan bands follow the raster.
     */
    @Test fun nxdnModesStartTheirDecoder() {
        val before = Radio.voiceMode.value
        try {
            for ((m, baud, filter) in listOf(Triple(VoiceMode.NXDN48, 2400, 8_000), Triple(VoiceMode.NXDN96, 4800, 12_500))) {
                Radio.setVoiceMode(m)
                start(Function.DIGIVOICE)
                assertEquals(baud, fake.last("setNxdnDecoder"))
                assertEquals(false, fake.last("setDmrDecoder"))
                assertEquals(false, fake.last("setDpmrDecoder"))
                val demod = synchronized(fake.calls) { fake.calls.last { it.name == "setDemod" } }
                assertEquals(filter, demod.args[1])
                assertEquals("NXDN speaks", true, holdsFocus())
                val bands = Radio.voiceBands()
                org.junit.Assert.assertTrue(bands.any { it.name == "70 cm" })
                org.junit.Assert.assertTrue("${m.label}: ${bands.map { it.raster }}", bands.all { it.raster == m.raster })
                Radio.stop(); idle()
                assertEquals(0, fake.last("setNxdnDecoder"))
            }
            Radio.setVoiceMode(VoiceMode.DMR)
            start(Function.DIGIVOICE)
            assertEquals(0, fake.last("setNxdnDecoder"))
            assertEquals(true, fake.last("setDmrDecoder"))
            Radio.stop(); idle()
        } finally { Radio.setVoiceMode(before) }
    }

    /** playsSound follows the function, the voice mode and the listen switches (what a media service type must follow). */
    @Test fun playsSoundFollowsWhatPlays() {
        start(Function.PAGER)
        assertEquals(false, Radio.playsSound.value)
        Radio.setPagerListen(true)
        assertEquals(true, Radio.playsSound.value)
        Radio.setPagerListen(false)
        assertEquals(false, Radio.playsSound.value)
        Radio.stop(); idle()
        Radio.setVoiceMode(VoiceMode.DMR)
        start(Function.DIGIVOICE)
        assertEquals(true, Radio.playsSound.value)
        Radio.setVoiceMode(VoiceMode.DSTAR)
        assertEquals(false, Radio.playsSound.value)
        Radio.setVoiceMode(VoiceMode.DMR)
        Radio.stop(); idle()
        assertEquals(false, Radio.playsSound.value)
        start(Function.RADIO)
        assertEquals(true, Radio.playsSound.value)
    }

    /** A satellite pass that is already over is not started (it would be stopped right behind its start). */
    @Test fun passThatIsOverDoesNotStart() {
        Radio.startWx(137_100_000, "NOAA 19", true, System.currentTimeMillis() - 1_000)
        idle()
        assertEquals(Function.IDLE, Radio.function.value)
        Radio.startLrpt(137_900_000, "METEOR-M2 3", System.currentTimeMillis() - 1_000)
        idle()
        assertEquals(Function.IDLE, Radio.function.value)
    }

    /** One failing poll round (a decoder throws) does not end the decoder's loop. */
    @Test fun failingPollRoundDoesNotEndTheLoop() {
        var thrown = false
        fake.answers["tetraPoll"] = { if (!thrown) { thrown = true; throw IllegalStateException("bad record") }; ByteArray(0) }
        try {
            start(Function.TETRA)
            pump(1_300)
            assertEquals(true, fake.count("tetraPoll") >= 2)
        } finally { fake.answers.remove("tetraPoll") }
    }

    /** The same for the Tetrapol network display: a failing round does not end its loop. */
    @Test fun failingTetrapolPollRoundDoesNotEndTheLoop() {
        var thrown = false
        fake.answers["tetrapolPoll"] = { if (!thrown) { thrown = true; throw IllegalStateException("bad record") }; ByteArray(0) }
        try {
            start(Function.TETRAPOL)
            pump(1_300)
            assertEquals(true, fake.count("tetrapolPoll") >= 2)
        } finally { fake.answers.remove("tetrapolPoll") }
    }

    /** The same for the P25 network display. */
    @Test fun failingP25PollRoundDoesNotEndTheLoop() {
        var thrown = false
        fake.answers["p25Poll"] = { if (!thrown) { thrown = true; throw IllegalStateException("bad record") }; ByteArray(0) }
        try {
            start(Function.P25)
            pump(1_300)
            assertEquals(true, fake.count("p25Poll") >= 2)
        } finally { fake.answers.remove("p25Poll") }
    }

    /** The same for the MPT1327 control channel display; leaving it stops the decoder. */
    @Test fun failingMpt1327PollRoundDoesNotEndTheLoop() {
        var thrown = false
        fake.answers["mpt1327Poll"] = { if (!thrown) { thrown = true; throw IllegalStateException("bad record") }; ByteArray(0) }
        try {
            start(Function.MPT1327)
            assertEquals(true, fake.last("setMpt1327Decoder"))
            assertEquals(true, fake.last("setAudioMuted"))
            pump(1_300)
            assertEquals(true, fake.count("mpt1327Poll") >= 2)
            start(Function.RADIO)
            assertEquals(false, fake.last("setMpt1327Decoder"))
            assertEquals(false, fake.last("setAudioMuted"))
        } finally { fake.answers.remove("mpt1327Poll") }
    }

    /**
     * "Fokus": the radio takes the narrow input (240 kS/s) in every mode but WFM, the pager too; the
     * tuner filter is narrowed whatever the switch says; a scan runs on the whole band and goes back
     * to the narrow input when it ends; "Spektrum" gives the whole band back.
     */
    @Test fun focusNarrowsInputAndTunerFilter() {
        fake.answers["sampleRate"] = { if (fake.last("setAnalogNarrow") == true) 240_000 else 1_920_000 }
        val before = Radio.settings.value.tunerFilter
        try {
            Radio.updateSettings { it.copy(tunerFilter = false) }
            Radio.setDemod(Demod.NFM)
            start(Function.RADIO)
            assertEquals(false, fake.last("setAnalogNarrow"))
            Radio.setFocus(true)
            assertEquals(true, fake.last("setAnalogNarrow"))
            assertEquals(true, fake.last("setTunerFilter"))
            assertEquals(240_000, Radio.analog.value.sampleRate)
            Radio.setDemod(Demod.WFM)
            assertEquals("WFM keeps the full input", false, fake.last("setAnalogNarrow"))
            Radio.setDemod(Demod.AM)
            assertEquals(true, fake.last("setAnalogNarrow"))
            Radio.startScan(listOf(ScanChannel(145_500_000, Demod.NFM, 12_500), ScanChannel(145_600_000, Demod.NFM, 12_500)))
            assertEquals("the scan sees the whole band", false, fake.last("setAnalogNarrow"))
            assertEquals("the tuner filter too", true, fake.last("setTunerFilterWhole"))
            Radio.stopScan(); idle()
            assertEquals("back to the narrow input after the scan", true, fake.last("setAnalogNarrow"))
            Radio.stop(); idle()
            start(Function.PAGER)
            assertEquals(true, fake.last("setAnalogNarrow"))
            Radio.setFocus(false)
            assertEquals(false, fake.last("setAnalogNarrow"))
            assertEquals(false, fake.last("setTunerFilter"))
        } finally {
            Radio.setFocus(false)
            Radio.updateSettings { it.copy(tunerFilter = before) }
            fake.answers.remove("sampleRate")
        }
    }

    /**
     * Tuner filter: the switch reaches the engine; the poll loop shows what the engine set and
     * restarts the gain measurement when the width changes (not while it stays); every scanner has
     * the whole band set before it starts, and gives it back when stopped.
     */
    @Test fun tunerFilterFollowsTheSettingTheScannersAndTheGainControl() {
        var width = 900_000
        fake.answers["tunerFilter"] = { intArrayOf(1, width) }
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            Radio.updateSettings { it.copy(tunerFilter = false) }
            assertEquals(false, fake.last("setTunerFilter"))
            Radio.updateSettings { it.copy(tunerFilter = true, gain = -1) }
            assertEquals(true, fake.last("setTunerFilter"))
            start(Function.RADIO)
            pump(400)
            assertEquals(TunerFilter(1, 900_000), Radio.tunerFilter.value)
            assertEquals(false, fake.last("setTunerFilterWhole"))
            val restarts = Radio.autoGainFilterRestarts
            pump(400)
            assertEquals("width unchanged: no restart", restarts, Radio.autoGainFilterRestarts)
            width = 1_950_000
            pump(400)
            assertEquals("width changed: the gain is measured anew", restarts + 1, Radio.autoGainFilterRestarts)
            // each scanner: whole band before its first call into the engine
            for ((what, startScan, stopScan) in listOf(
                Triple("scanner", { Radio.startScan(listOf(ScanChannel(145_000_000, app.pocketspectra.data.Demod.NFM, 12_500), ScanChannel(145_025_000, app.pocketspectra.data.Demod.NFM, 12_500))) }, { Radio.stopScan() }),
                Triple("sonde search", { Radio.startSondeScan() }, { Radio.stopSondeScan() }),
                Triple("voice search", { Radio.startVoiceScan(Radio.voiceBands().first()) }, { Radio.stopVoiceScan() }),
            )) {
                fake.clear()
                startScan()
                val recorded = synchronized(fake.calls) { fake.calls.toList() }
                val calls = recorded.map { it.name }
                val whole = recorded.indexOfFirst { it.name == "setTunerFilterWhole" && it.args.first() == true }
                assert(whole >= 0) { "$what: whole band not set ($calls)" }
                val first = calls.indexOfFirst { it == "setHwFrequency" || it == "peekSpectrum" }
                assert(first < 0 || whole < first) { "$what: whole band only after $first ($calls)" }
                stopScan(); idle()
                pump(300)
                assertEquals("$what: narrow again after the scan", false, fake.last("setTunerFilterWhole"))
            }
            Radio.stop(); idle()
            assertEquals(null, Radio.tunerFilter.value)
        } finally {
            listOf("tunerFilter", "sampleRate").forEach { fake.answers.remove(it) }
            Radio.stop(); idle()
        }
    }

    /**
     * The TETRA, Tetrapol and P25 searches hop across the band: the whole band is set before their
     * first hop and taken back when they end (no write per hop). A scan ended by stopping the
     * function gives the band back before the next function's mode is set.
     */
    @Test fun searchesHaveTheWholeBandAndGiveItBack() {
        fun wholeBefore(first: String): Boolean {
            val recorded = synchronized(fake.calls) { fake.calls.toList() }
            val w = recorded.indexOfFirst { it.name == "setTunerFilterWhole" && it.args.first() == true }
            val f = recorded.indexOfFirst { it.name == first }
            return w >= 0 && (f < 0 || w < f)
        }
        for ((what, startIt, search) in listOf<Triple<String, () -> Unit, () -> Unit>>(
            Triple("TETRA", { Radio.startTetra() }, { Radio.searchTetra(392_500_000) }),
            Triple("Tetrapol", { Radio.startTetrapol() }, { Radio.searchTetrapol(380_000_000, 381_000_000) }),
            Triple("P25", { Radio.startP25() }, { Radio.searchP25(851_000_000, 852_000_000) }),
        )) {
            startIt(); idle()
            fake.clear()
            search()
            pump(100)  // the first hop
            assert(fake.count("analogTune") > 0 && wholeBefore("analogTune")) { "$what: whole band not set before the first hop" }
            Radio.stop(); idle()
            val calls = synchronized(fake.calls) { fake.calls.map { it.name to it.args.firstOrNull() } }
            val off = calls.indexOfLast { it.first == "setTunerFilterWhole" && it.second == false }
            val mode = calls.indexOfLast { it.first == "setMode" }
            assert(off >= 0 && off < mode) { "$what: whole band not given back before the next mode ($calls)" }
        }
        // a scan ended by stopping the radio
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            Radio.startScan(listOf(ScanChannel(145_000_000, app.pocketspectra.data.Demod.NFM, 12_500), ScanChannel(145_025_000, app.pocketspectra.data.Demod.NFM, 12_500)))
            fake.clear()
            Radio.stop()
            assertEquals("scan stopped with the function: band given back at once", false, fake.last("setTunerFilterWhole"))
            idle()
        } finally { fake.answers.remove("sampleRate") }
    }

    /**
     * The searches' temporary skips: the sonde search needs three failed checks (its check takes
     * 3.5 s and a sonde just after launch may not decode yet), the channel search two; a new voice
     * mode checks every channel again (no DMR sync may well be dPMR or M17).
     */
    @Test fun searchSkipsFollowTheSearch() {
        val f = Radio.javaClass.getDeclaredField("sondeActivity").apply { isAccessible = true }
        assertEquals(3, (f.get(Radio) as Scanner.Activity).failsToSkip)
        set(Radio.voiceScanner, "_state", ScanState(skipped = setOf(446_006_250L)))
        val other = VoiceMode.entries.first { it != Radio.voiceMode.value }
        val before = Radio.voiceMode.value
        Radio.setVoiceMode(other)
        assertEquals(emptySet<Long>(), Radio.voiceScanner.state.value.skipped)
        Radio.setVoiceMode(before)
    }

    /** The status line under the switch says what is true for every state. */
    @Test fun tunerFilterTexts() {
        val narrow = app.pocketspectra.ui.tunerFilterText(TunerFilter(1, 900_000))!!
        val auto = app.pocketspectra.ui.tunerFilterText(TunerFilter(0, 1_950_000))!!
        assert(narrow.contains("0,90") && narrow.contains("gedämpft")) { narrow }
        assert(auto.contains("1,95") && auto.contains("automatisch")) { auto }
        for (st in listOf(-1, -2, -3, -4, -6)) assertNotEquals(null, app.pocketspectra.ui.tunerFilterText(TunerFilter(st, 0)))
        assertEquals(null, app.pocketspectra.ui.tunerFilterText(TunerFilter(-5, 0)))
        assert(!app.pocketspectra.ui.tunerFilterText(TunerFilter(-6, 0))!!.contains("MHz")) { "unknown width shown as a width" }
    }

    /**
     * The SNR of AIS, ACARS, 433 MHz and LRPT from the spectrum: with a narrowed tuner filter the
     * noise floor comes from inside it (outside, the filter has lowered the noise), and the DC
     * spike in the centre bins is no signal.
     */
    @Test fun spectrumSnrStaysInsideTheTunerFilter() {
        var id = 0
        var dc = false
        fake.answers["peekSpectrum"] = { a ->
            val out = a[0] as FloatArray
            val n = out.size
            for (i in out.indices) {
                val fromCentre = kotlin.math.abs(i - n / 2) * 960_000.0 / n
                out[i] = if (fromCentre < 175_000) -100f else -140f  // a 350 kHz filter at 0.96 MS/s
            }
            out[n / 2 + 100] = -60f        // a signal 40 dB over the noise inside the filter
            if (dc) out[n / 2] = -20f      // the DC spike, far over everything
            ++id
        }
        fake.answers["sampleRate"] = { 960_000 }
        fake.answers["tunerFilter"] = { intArrayOf(1, 350_000) }
        try {
            start(Function.ACARS)
            pump(500)
            assertEquals(40f, Radio.snr.value)
            dc = true
            pump(3_300)  // the held value of the last frames runs out
            assertEquals("the DC spike is no signal", 40f, Radio.snr.value)
        } finally { listOf("peekSpectrum", "sampleRate", "tunerFilter").forEach { fake.answers.remove(it) } }
    }

    /** D-11: the own range of the channel search is kept per voice mode; one that cannot be searched is not stored. */
    @Test fun ownVoiceRangeIsStoredPerMode() {
        val before = Radio.voiceMode.value
        try {
            Radio.setVoiceMode(VoiceMode.DMR)
            val dmr = VoiceRange(430_000_000, 430_500_000, 12_500)
            Radio.setVoiceRange(dmr)
            Radio.setVoiceMode(VoiceMode.DPMR)
            val dpmr = VoiceRange(430_006_250, 430_100_000, 6_250)
            Radio.setVoiceRange(dpmr)
            Radio.setVoiceRange(VoiceRange(430_500_000, 430_000_000, 6_250))  // end below start: ignored
            assertEquals(dpmr, Radio.voiceRange())
            Radio.setVoiceMode(VoiceMode.DMR)
            assertEquals(dmr, Radio.voiceRange())
            assertEquals("430000000,430500000,12500", Radio.prefs.voiceRange("DMR"))
            assertEquals("430006250,430100000,6250", Radio.prefs.voiceRange("DPMR"))
        } finally { Radio.setVoiceMode(before) }
    }

    /**
     * D-11: a search over an own range is the channel search itself: it visits the range's
     * channels from one stick centre (41 channels of 12.5 kHz fit one window), checks the busy
     * one for sync words and lists it as found.
     */
    @Test fun ownVoiceRangeSearchFindsAStationInIt() {
        val station = 430_250_000L
        val rate = 1_920_000
        val frame = java.util.concurrent.atomic.AtomicInteger()
        val syncs = java.util.concurrent.atomic.AtomicLong()
        fake.answers["sampleRate"] = { rate }
        // a station at [station], noise elsewhere, seen from wherever the stick is tuned
        fake.answers["peekSpectrum"] = { a ->
            val out = a[0] as FloatArray
            val n = out.size
            val center = fake.last("setHwFrequency") as? Long ?: 0L
            val k = ((station - center) / (rate.toDouble() / n) + n / 2).toInt()
            for (i in out.indices) out[i] = if (kotlin.math.abs(i - k) <= 3) -60f else -100f
            frame.incrementAndGet()
        }
        // sync words only on the station's channel
        fake.answers["voiceSyncs"] = { if (fake.last("analogTune") == station) syncs.incrementAndGet() else syncs.get() }
        val before = Radio.voiceMode.value
        try {
            Radio.setVoiceMode(VoiceMode.DMR)
            start(Function.DIGIVOICE)
            val r = VoiceRange(430_000_000, 430_500_000, 12_500)
            fake.clear()
            Radio.startVoiceScan(Radio.voiceRangeBand(r))
            val end = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < end && Radio.voiceScanner.state.value.hits.none { it.freq == station }) pump(50)
            val st = Radio.voiceScanner.state.value
            assertEquals("found in the own range", listOf(station), st.hits.filter { !it.unverified }.map { it.freq })
            assertEquals(41, st.channels)
            assertEquals(1, st.windows)
            val calls = synchronized(fake.calls) { fake.calls.toList() }
            val channels = VoiceRange.channels(r.from, r.to, r.raster).toSet()
            assert(calls.filter { it.name == "analogTune" }.all { it.args.first() in channels }) { "tuned outside the range" }
            assertEquals("one stick centre for the whole range", 1, calls.filter { it.name == "setHwFrequency" }.map { it.args.first() }.distinct().size)
        } finally {
            Radio.stopVoiceScan(); idle()
            listOf("sampleRate", "peekSpectrum", "voiceSyncs").forEach { fake.answers.remove(it) }
            Radio.setVoiceMode(before)
        }
    }

    /** An 8.33 kHz step stored by an older version (8330 Hz) is read as the grid step of the menu. */
    @Test fun storedOldAirBandStepIsTheGridStep() {
        val prefs = app.pocketspectra.data.Prefs(ApplicationProvider.getApplicationContext())
        val before = prefs.step
        try {
            prefs.step = 8_330
            assertEquals(app.pocketspectra.ui.STEPS.single { it in 8_000..8_500 }, prefs.step)
        } finally { prefs.step = before }
    }

    /** The 8.33 kHz step of the step menu stays on the air band's channel grid. */
    @Test fun airBandStepStaysOnTheGrid() {
        val step = app.pocketspectra.ui.STEPS.single { it in 8_000..8_500 }
        Radio.tune(118_000_000)
        repeat(3) { Radio.tuneBy(step.toLong()) }
        assertEquals(118_025_000L, Radio.analog.value.freq)
    }

    /** The ± buttons of RTTY and TETRA cannot take the frequency below zero (DWD long wave 147.3 kHz). */
    @Test fun frequencyButtonsStayInRange() {
        Radio.setRtty(Radio.rttySettings.value.copy(freq = 147_300 - 1_000_000))
        assertEquals(MIN_FREQ_HZ, Radio.rttySettings.value.freq)
        Radio.setTetraFreq(-25_000)
        assertEquals(MIN_FREQ_HZ, Radio.tetraFreq.value)
        Radio.setTetraFreq(392_500_000)
    }

    companion object {
        private var ready = false
        private val realClock = Radio.gainClock
    }


    /** Lines marked by hand belong to the stick they were marked on, not to the next one. */
    @Test fun markedLinesBelongToTheirStick() {
        fake.answers["info"] = { "Stick A" }
        fake.answers["spurMark"] = { doubleArrayOf(0.0, 145_012_500.0, 2_000.0, 20.0) }
        try {
            stickOpened()
            assertEquals(true, Radio.markSpur(145_012_500, 5_000).ok)
            assertEquals(1, Radio.manualSpurs().size)
            // the engine still holds the line of stick A when stick B opens
            fake.answers["info"] = { "Stick B" }
            fake.answers["spurManualList"] = { doubleArrayOf(145_012_500.0, 2_000.0) }
            fake.clear()
            stickOpened()
            assertEquals(0, Radio.manualSpurs().size)
            assertEquals(145_012_500.0, fake.last("spurManualRemove"))
            assertEquals(0, fake.count("spurManualAdd"))
            // back to stick A: its line comes back
            fake.answers["info"] = { "Stick A" }
            fake.answers["spurManualList"] = { DoubleArray(0) }
            stickOpened()
            assertEquals(145_012_500.0, fake.last("spurManualAdd"))
            Radio.removeManualSpur(145_012_500.0)
        } finally { listOf("info", "spurMark", "spurManualList").forEach { fake.answers.remove(it) } }
    }

    /** The engine refuses the tuned station's carrier (code 6): nothing is stored, nothing to undo. */
    @Test fun carrierOfTheTunedStationIsNotStored() {
        fake.answers["info"] = { "Stick A" }
        fake.answers["spurMark"] = { doubleArrayOf(6.0, 145_012_500.0, 0.0, 40.0) }
        try {
            stickOpened()
            val r = Radio.markSpur(145_012_500, 5_000)
            assertEquals(false, r.ok)
            assertEquals(6, r.code)
            assertEquals(0, Radio.manualSpurs().size)
        } finally { listOf("info", "spurMark").forEach { fake.answers.remove(it) } }
    }

    /** Marking a line does not touch the switch of the automatic search; "Rückgängig" removes just the mark. */
    @Test fun markAndUndoLeaveTheSwitchAlone() {
        fake.answers["info"] = { "Stick A" }
        fake.answers["spurMark"] = { doubleArrayOf(0.0, 145_012_500.0, 2_000.0, 20.0) }
        try {
            stickOpened()
            for (on in listOf(false, true)) {
                Radio.updateSettings { it.copy(spurFilter = on) }
                val r = Radio.markSpur(145_012_500, 5_000)
                assertEquals(true, r.ok)
                assertEquals(on, Radio.settings.value.spurFilter)
                assertEquals(1, Radio.manualSpurs().size)
                Radio.undoSpurMark(r)
                assertEquals(on, Radio.settings.value.spurFilter)
                assertEquals(0, Radio.manualSpurs().size)
                assertEquals(145_012_500.0, fake.last("spurManualRemove"))
            }
        } finally {
            // the switch itself is put back by tearDown, to what it was before the test
            listOf("info", "spurMark").forEach { fake.answers.remove(it) }
        }
    }

    /** The FILTER badge counts what the engine removes in the channel, also with the automatic search off. */
    @Test fun badgeCountsMarkedLinesWithTheSwitchOff() {
        fake.answers["info"] = { "Stick A" }
        try {
            stickOpened()
            Radio.updateSettings { it.copy(spurFilter = false) }
            fake.answers["spursActive"] = { 1 }
            assertEquals(1, Radio.spursInChannel(145_012_500, 12_500))
            fake.answers["spursActive"] = { 0 }
            assertEquals(0, Radio.spursInChannel(145_012_500, 12_500))
        } finally {
            listOf("info", "spursActive").forEach { fake.answers.remove(it) }
        }
    }

    /** The engine's list of lines reaches the screens: origin and state per line. */
    @Test fun spurLinesAreRoutedFromTheEngine() {
        fake.answers["spurLines"] = { doubleArrayOf(432_000_000.0, 300.0, -60.0, 0.0, 0.0, 145_012_500.0, 2_000.0, -55.0, 1.0, 1.0) }
        try {
            assertEquals(
                listOf(
                    Radio.SpurLine(432_000_000.0, 300.0, -60.0, manual = false, filtered = false),
                    Radio.SpurLine(145_012_500.0, 2_000.0, -55.0, manual = true, filtered = true),
                ),
                Radio.spurLines(),
            )
        } finally { fake.answers.remove("spurLines") }
    }

    /** A recording plays without the lines marked on the stick used before it. */
    @Test fun playbackDropsTheMarkedLinesOfTheStick() {
        fake.answers["info"] = { "Stick A" }
        fake.answers["spurMark"] = { doubleArrayOf(0.0, 145_012_500.0, 2_000.0, 20.0) }
        val dir = java.nio.file.Files.createTempDirectory("rec").toFile()
        val rec = app.pocketspectra.data.Recording(java.io.File(dir, "PS_RADIO_145000000_2048000_145012500.cu8").apply { writeBytes(ByteArray(4096)) })
        try {
            stickOpened()
            assertEquals(true, Radio.markSpur(145_012_500, 5_000).ok)
            fake.answers["spurManualList"] = { doubleArrayOf(145_012_500.0, 2_000.0) }
            fake.clear()
            Radio.playRecording(rec)
            pump(500)
            assertEquals(rec, Radio.playback.value)
            assertEquals("line of stick A active during playback", 145_012_500.0, fake.last("spurManualRemove"))
        } finally {
            Radio.stopPlayback(); idle()
            fake.answers["spurManualList"] = { DoubleArray(0) }
            fake.answers["info"] = { "Stick A" }
            stickOpened()
            Radio.removeManualSpur(145_012_500.0)
            listOf("info", "spurMark", "spurManualList").forEach { fake.answers.remove(it) }
            dir.deleteRecursively()
        }
    }

    private fun waitFor(ms: Long, what: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!what() && System.currentTimeMillis() < end) { idle(); Thread.sleep(5) }
    }

    /** The engine's answer of a factory calibration: one fixed line at 145.5 MHz, one 230 kHz above the centre. */
    private val calResult = doubleArrayOf(
        2270.0, 3.0, 2.0, -95.0, 0.0,
        145_500_000.0, 900.0, -62.0, 21.0, 0.0, 2.0, 2.0,
        230_000.0, 500.0, -80.0, 12.0, 1.0, 2000.0, 2270.0,
    )

    /**
     * Werksabgleich: the stick steps across its range at the highest gain in MODE_CAL, the result is
     * stored for this stick and handed to the engine (notches for fixed lines, the table for placing
     * the stick centre); the switch takes it away and back; another stick has none of it.
     */
    @Test fun factoryCalibrationIsStoredPerStickAndUsed() {
        fake.answers["info"] = { "Stick A" }
        fake.answers["calTune"] = { true }
        fake.answers["calWindowDone"] = { true }
        fake.answers["calStep"] = { 768_000.0 }
        fake.answers["calFinish"] = { calResult }
        fake.answers["gains"] = { intArrayOf(0, 100, 496) }
        try {
            stickOpened()
            Radio.deleteFactoryCal()
            Radio.setFactoryCalOn(true)
            fake.clear()
            Radio.startFactoryCal()
            waitFor(20_000) { !Radio.factoryCalState.value.running }
            assertEquals(null, Radio.factoryCalState.value.error)
            assertEquals(NativeSdr.MODE_CAL, synchronized(fake.calls) { fake.calls.first { it.name == "setMode" }.args[0] })
            assertEquals(496, synchronized(fake.calls) { fake.calls.first { it.name == "setGain" }.args[0] })  // the highest step: the calibration ran with it
            assertEquals((1_766_000_000L - 24_400_000L) / 768_000L + 1, fake.count("calTune").toLong())
            assertEquals(NativeSdr.MODE_IDLE, fake.last("setMode"))
            val c = Radio.factoryCal.value!!
            assertEquals(1, c.fixed.size)
            assertEquals(1, c.moving.size)
            val notches = fake.last("spurFactorySet") as DoubleArray
            assertEquals(listOf(145_500_000.0, 900.0, -62.0), notches.toList())
            val table = synchronized(fake.calls) { fake.calls.last { it.name == "setFactoryTable" }.args }
            assertEquals(listOf(145_500_000.0, 21.0), (table[0] as DoubleArray).toList())
            assertEquals(listOf(230_000.0), (table[1] as DoubleArray).toList())
            // switched off: nothing in the engine, the measurement kept
            Radio.setFactoryCalOn(false)
            assertEquals(0, (fake.last("spurFactorySet") as DoubleArray).size)
            assertEquals(1, Radio.factoryCal.value!!.fixed.size)
            Radio.setFactoryCalOn(true)
            // another stick: none of it
            fake.answers["info"] = { "Stick B" }
            stickOpened()
            assertEquals(null, Radio.factoryCal.value)
            assertEquals(0, (fake.last("spurFactorySet") as DoubleArray).size)
            // back to stick A, after a restart of the app as well: stored
            fake.answers["info"] = { "Stick A" }
            stickOpened()
            assertEquals(listOf(145_500_000.0, 900.0, -62.0), (fake.last("spurFactorySet") as DoubleArray).toList())
        } finally {
            Radio.deleteFactoryCal()
            listOf("info", "calTune", "calWindowDone", "calStep", "calFinish", "gains").forEach { fake.answers.remove(it) }
        }
    }

    /** A function started during the factory calibration ends it first: nothing stored, the function gets the stick. */
    @Test fun startingAFunctionEndsTheFactoryCalibration() {
        fake.answers["info"] = { "Stick A" }
        fake.answers["calTune"] = { true }
        fake.answers["calStep"] = { 768_000.0 }
        fake.answers["calFinish"] = { calResult }
        try {
            stickOpened()
            Radio.deleteFactoryCal()
            Radio.startFactoryCal()
            waitFor(2_000) { fake.count("calTune") > 0 }
            assertEquals(true, Radio.factoryCalState.value.running)
            start(Function.RADIO)
            assertEquals(false, Radio.factoryCalState.value.running)
            assertEquals(NativeSdr.MODE_ANALOG, fake.last("setMode"))
            assertEquals(null, Radio.factoryCal.value)
            assertEquals(0, fake.count("calFinish"))
        } finally {
            Radio.cancelFactoryCal(wait = true)
            listOf("info", "calTune", "calStep", "calFinish").forEach { fake.answers.remove(it) }
        }
    }

    /** Over rtl_tcp or during a playback the factory calibration does not start. */
    @Test fun factoryCalibrationNeedsAStickOnThePhone() {
        fake.answers["info"] = { "Stick A" }
        try {
            stickOpened()
            assertEquals(null, Radio.factoryCalBlocked())
            set(Radio, "_device", DeviceState.NoDevice)
            assertNotNull(Radio.factoryCalBlocked())
            Radio.startFactoryCal()
            assertEquals(false, Radio.factoryCalState.value.running)
        } finally {
            set(Radio, "_device", DeviceState.Connected("fake", listOf(0, 100)))
            fake.answers.remove("info")
        }
    }

    /** Stored factory calibrations survive the round trip; damaged ones are not taken. */
    @Test fun factoryCalibrationJson() {
        val c = Radio.FactoryCal.fromEngine(calResult, 1_700_000_000_000L)!!
        assertEquals(c, Radio.FactoryCal.fromJson(c.toJson()))
        assertEquals(null, Radio.FactoryCal.fromJson("{kaputt"))
        assertEquals(null, Radio.FactoryCal.fromJson(null))
    }

}

/**
 * Stands in for the native engine ([Engine.impl]) on the JVM: records every call with its
 * arguments (in the order the calls return) and answers with zeros (arrays of eight zeros, empty byte arrays and strings).
 * [last] gives the value the engine was last set to, e.g. last("setAudioMuted").
 */
class FakeEngine {
    data class Call(val name: String, val args: List<Any?>)

    val calls = java.util.Collections.synchronizedList(mutableListOf<Call>())
    /** Answers for single functions, e.g. answers["openTcp"] = { 5 }. */
    val answers = mutableMapOf<String, (List<Any?>) -> Any?>()

    val api: EngineApi = Proxy.newProxyInstance(EngineApi::class.java.classLoader, arrayOf(EngineApi::class.java)) { _, m, a ->
        val args = a?.toList().orEmpty()
        // recorded when the call returns: an answer that blocks shows where it really lands
        answers[m.name]?.let { ans -> return@newProxyInstance ans(args).also { calls += Call(m.name, args) } }
        calls += Call(m.name, args)
        when (m.returnType) {
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            Boolean::class.javaPrimitiveType -> false
            IntArray::class.java -> IntArray(8)
            LongArray::class.java -> LongArray(8)
            FloatArray::class.java -> FloatArray(8)
            DoubleArray::class.java -> DoubleArray(8)
            ByteArray::class.java -> ByteArray(0)
            String::class.java -> ""
            else -> null
        }
    } as EngineApi

    fun clear() = calls.clear()

    /** First argument of the last call of [name], null if it was not called. */
    fun last(name: String): Any? = synchronized(calls) { calls.lastOrNull { it.name == name }?.args?.firstOrNull() }

    fun count(name: String) = synchronized(calls) { calls.count { it.name == name } }

    /** #97: the reconnect resets the USB stick only after a failed reopen or right after a recent reconnect, and not endlessly. */
    @Test fun usbResetLadder() {
        assertEquals(false, Radio.usbResetDue(initial = true, resetFirst = true, attempt = 5, resets = 0))
        assertEquals(false, Radio.usbResetDue(initial = false, resetFirst = false, attempt = 1, resets = 0))  // plain reopen first
        assertEquals(true, Radio.usbResetDue(initial = false, resetFirst = false, attempt = 2, resets = 0))
        assertEquals(true, Radio.usbResetDue(initial = false, resetFirst = true, attempt = 1, resets = 0))  // failed again soon
        assertEquals(false, Radio.usbResetDue(initial = false, resetFirst = false, attempt = 9, resets = Radio.MAX_USB_RESETS))
    }
}
