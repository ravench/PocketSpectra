// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.Demod
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.lang.reflect.Proxy
import kotlin.math.abs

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
        Function.PSK to { Radio.startPsk() }, Function.OLIVIA to { Radio.startOlivia() }, Function.HELL to { Radio.startHell() }, Function.MFSK to { Radio.startMfsk() }, Function.DOMINO to { Radio.startDomino() }, Function.MT63 to { Radio.startMt63() }, Function.NAVTEX to { Radio.startNavtex() },
        Function.FT8 to { Radio.startFt8() }, Function.APRS to { Radio.startAprs() }, Function.SONDE to { Radio.startSonde() },
        Function.VDL2 to { Radio.startVdl2() }, Function.TETRA to { Radio.startTetra() }, Function.DIGIVOICE to { Radio.startDigitalVoice() },
        Function.AIS to { Radio.startAis() }, Function.ACARS to { Radio.startAcars() }, Function.ISM to { Radio.startIsm() },
        Function.ADSB to { Radio.startAdsb() }, Function.TETRAPOL to { Radio.startTetrapol() },
        Function.P25 to { Radio.startP25() }, Function.MPT1327 to { Radio.startMpt1327() },
        Function.HDLC4800 to { Radio.startHdlc4800() }, Function.SATTLM to { Radio.startSatTlm() },
        Function.WMBUS to { Radio.startWmbus() },
        Function.IRIDIUM to { Radio.startIridium() },
        Function.LORA to { Radio.startLora() },
        Function.TV to { Radio.startTv() },
        Function.DVBS to { Radio.startDvbs() },
        // a channel every stick receives
        Function.DVBT to { Radio.setDvbt(DvbtSettings(436_000_000L, 2_000_000)); Radio.startDvbt() },
        Function.DVBT2 to { Radio.setDvbt2(Dvbt2Settings(436_000_000L, 1_700_000)); Radio.startDvbt2() },
        // only a HackRF reaches the DECT band: the start takes one
        Function.DECT to { set(Radio, "_device", DeviceState.Connected("HackRF One", listOf(0, 100), hackRf = true)); Radio.startDect() },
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

    /**
     * The frequency above the digital decoders, its keypad and a drag in its spectrum tune what
     * is shown: tuning to the shown frequency leaves the decoder where it was. Fax shows the
     * assigned frequency, RTTY, PSK31, Olivia, Hell, MFSK, DominoEX, MT63 and NAVTEX the middle of the signal, as their station lists do;
     * they receive 1.9 kHz and 1 kHz below in USB.
     */
    @Test fun digitalFrameTunesWhatItShows() {
        Radio.setFax(7_880_000L)
        Radio.setRtty(Radio.rttySettings.value.copy(freq = 10_100_800L))
        for (id in listOf("FAX", "RTTY", "PSK", "OLIVIA", "HELL", "MFSK", "DOMINO", "MT63", "NAVTEX", "SSTV", "FT8")) {
            val m = app.pocketspectra.ui.digitalMode(id)!!
            val shown = Radio.frequencyOf(m.main)!!
            m.tune!!(shown)
            assertEquals(id, shown, Radio.frequencyOf(m.main))
        }
        assertEquals(7_880_000L, Radio.faxFreq.value)
        assertEquals(10_100_800L, Radio.rttySettings.value.freq)
        assertEquals(7_880_000L, Radio.frequencyOf(Function.FAX))
        assertEquals(10_100_800L, Radio.frequencyOf(Function.RTTY))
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
    /**
     * A new APRS frequency while it runs (keypad, tapping or dragging in the spectrum) only retunes
     * the receiver: the decoder is not started again (a restart of multimon-ng per drag step lost
     * frames). 1200 Bd on CB uses the 10 kHz raster's width.
     */
    /**
     * A satellite downlink with another decoder than it is meant for (ISS APRS as 9600 Bd): the
     * packet decoder runs at that speed without changing the user's own APRS setting, the receiver
     * follows the Doppler shift computed from the elements, and a frequency set by hand ends it.
     */
    @Test fun satelliteReceptionFollowsTheDoppler() {
        val before = Radio.aprsFreq.value to Radio.prefs.aprsBaud
        try {
            Radio.setManualLocation(47.5, 8.7)
            Radio.prefs.satDoppler = true
            val iss = app.pocketspectra.sat.SATELLITES.first { it.catalog == 25544 }
            val link = iss.links.first { it.decoder == app.pocketspectra.sat.SatDecoder.PACKET_1200 }
            val until = System.currentTimeMillis() + 60_000
            assertEquals(Function.APRS, Radio.startSatellite(iss, link, app.pocketspectra.sat.SatDecoder.PACKET_9600, until))
            idle()
            assertEquals(9600, Radio.aprsBaud.value)
            assertEquals("the APRS screen's own speed stays", before.second, Radio.prefs.aprsBaud)
            waitFor(3_000) { Radio.satTrack.value != null }
            val t = Radio.satTrack.value!!
            val tle = Radio.satellites.tles.value.getValue(25544)
            val want = Radio.dopplerAt(app.pocketspectra.sat.Sgp4(tle), app.pocketspectra.sat.Observer(47.5, 8.7), System.currentTimeMillis(), link.freqHz)
            assertTrue("shift ${t.dopplerHz} Hz", kotlin.math.abs(t.dopplerHz) in 1..4_000)
            assertEquals("the receiver sits on the shifted frequency", (link.freqHz + want).toDouble(), (fake.last("analogTune") as Long).toDouble(), 300.0)
            Radio.setAprsFreq(144_800_000)
            assertEquals("tuned by hand: no longer followed", null, Radio.satTrack.value)
            assertEquals(144_800_000L, fake.last("analogTune"))
        } finally {
            Radio.stop()
            Radio.prefs.obsManual = false
            Radio.setAprsBaud(before.second)
            Radio.setAprsFreq(before.first)
        }
    }

    /**
     * A CW beacon runs in the radio: CW with the Morse decoder on (the user's own switch stays as it
     * was), and the Doppler steps after the first go through analogFollow, which lets the decoder go on.
     */
    @Test fun satelliteCwBeaconKeepsTheMorseDecoder() {
        val before = Radio.prefs.cwDecode
        val demod = Radio.analog.value
        try {
            Radio.setCwDecode(false)
            val iss = app.pocketspectra.sat.SATELLITES.first { it.catalog == 25544 }
            // near its largest value the shift stands still for a while: a place where it moves now
            val sgp = app.pocketspectra.sat.Sgp4(Radio.satellites.tles.value.getValue(25544))
            val now = System.currentTimeMillis()
            fun at(lon: Double, ms: Long) = Radio.dopplerAt(sgp, app.pocketspectra.sat.Observer(47.5, lon), ms, 437_500_000)
            val lon = (-170..170 step 20).map { it.toDouble() }.maxByOrNull { kotlin.math.abs(at(it, now + 10_000) - at(it, now)) }!!
            Radio.setManualLocation(47.5, lon)
            Radio.prefs.satDoppler = true
            val link = app.pocketspectra.sat.SatLink(437_500_000, app.pocketspectra.sat.SatDecoder.CW)
            assertEquals(Function.RADIO, Radio.startSatellite(iss, link))
            idle()
            assertEquals(app.pocketspectra.data.Demod.CW, Radio.analog.value.demod)
            assertTrue("Morse decoder on", Radio.cw.value.on && fake.last("setCwDecoder") == true)
            assertEquals("the user's switch stays", false, Radio.prefs.cwDecode)
            waitFor(3_000) { Radio.satTrack.value != null }
            val end = System.currentTimeMillis() + 20_000
            while (fake.last("analogFollow") == null && System.currentTimeMillis() < end) pump(250)
            val at = fake.last("analogFollow") as Long
            assertTrue("followed to $at", kotlin.math.abs(at - 437_500_000L) < 12_000)
        } finally {
            Radio.stop()
            Radio.prefs.obsManual = false
            Radio.setCwDecode(before)
            Radio.applyPreset(demod.freq, demod.demod, demod.step, demod.bandwidth)
            Radio.stop()
        }
    }

    /**
     * A BPSK downlink runs in the telemetry decoder at its symbol rate without changing the screen's own
     * setting; the Doppler steps after the first go through analogFollow, which lets the decoder go on.
     */
    @Test fun satelliteTelemetryIsFollowed() {
        val before = Radio.prefs.satTlm
        try {
            val iss = app.pocketspectra.sat.SATELLITES.first { it.catalog == 25544 }
            // near its largest value the shift stands still for a while: a place where it moves now
            val sgp = app.pocketspectra.sat.Sgp4(Radio.satellites.tles.value.getValue(25544))
            val now = System.currentTimeMillis()
            fun at(lon: Double, ms: Long) = Radio.dopplerAt(sgp, app.pocketspectra.sat.Observer(47.5, lon), ms, 436_400_000)
            val lon = (-170..170 step 20).map { it.toDouble() }.maxByOrNull { kotlin.math.abs(at(it, now + 10_000) - at(it, now)) }!!
            Radio.setManualLocation(47.5, lon)
            Radio.prefs.satDoppler = true
            val link = app.pocketspectra.sat.SatLink(436_400_000, app.pocketspectra.sat.SatDecoder.BPSK_9600)
            assertEquals(Function.SATTLM, Radio.startSatellite(iss, link))
            idle()
            assertEquals(9600, fake.last("setBpskDecoder"))
            assertEquals("the screen's own setting stays", before, Radio.prefs.satTlm)
            waitFor(3_000) { Radio.satTrack.value != null }
            val end = System.currentTimeMillis() + 20_000
            while (fake.last("analogFollow") == null && System.currentTimeMillis() < end) pump(250)
            val to = fake.last("analogFollow") as Long
            assertTrue("followed to $to", kotlin.math.abs(to - 436_400_000L) < 12_000)
            val starts = fake.count("setBpskDecoder")
            Radio.setSatTlm(SatTlmSettings(436_401_000, 9600))
            assertEquals("tuned by hand: no longer followed", null, Radio.satTrack.value)
            assertEquals(436_401_000L, fake.last("analogTune"))
            assertEquals("no decoder restart while tuning", starts, fake.count("setBpskDecoder"))
            Radio.setSatTlm(SatTlmSettings(145_935_000, 1200))
            assertEquals(1200, fake.last("setBpskDecoder"))
        } finally {
            Radio.stop()
            assertEquals(0, fake.last("setBpskDecoder"))
            Radio.prefs.obsManual = false
            Radio.setSatTlm(before)
        }
    }

    @Test fun aprsRetuneKeepsTheDecoder() {
        val before = Radio.aprsFreq.value to Radio.aprsBaud.value
        try {
            Radio.setAprsBaud(9600)  // the engine's own decoder: its start shows as setPacketDecoder(9600)
            Radio.setAprsFreq(432_500_000)
            start(Function.APRS)
            val starts = fake.count("setPacketDecoder")
            val demods = fake.count("setDemod")
            for (k in 0 until 10) Radio.setAprsFreq(432_500_000L + k * 1_000)
            assertEquals("no decoder restart while tuning", starts, fake.count("setPacketDecoder"))
            assertEquals("the receiver's filters are not rebuilt while the width stays", demods, fake.count("setDemod"))
            assertEquals(432_509_000L, fake.last("analogTune"))
            assertEquals(20_000, fake.calls.last { it.name == "setDemod" }.args[1])
            Radio.setAprsBaud(1200)
            Radio.setAprsFreq(27_235_000)
            assertEquals(27_235_000L, fake.last("analogTune"))
            assertEquals("CB: 10 kHz raster", 10_000, fake.calls.last { it.name == "setDemod" }.args[1])
            val atCb = fake.count("setDemod")
            Radio.setAprsFreq(27_245_000)
            assertEquals("CB 24 -> 25: same width, no rebuild", atCb, fake.count("setDemod"))
            Radio.setAprsFreq(144_800_000)
            assertEquals(12_500, fake.calls.last { it.name == "setDemod" }.args[1])
            assertEquals("out of CB: one rebuild for the new width", atCb + 1, fake.count("setDemod"))
        } finally {
            Radio.stop(); idle()
            Radio.setAprsBaud(before.second)
            Radio.setAprsFreq(before.first)
        }
    }

    @Test fun hfPacketListensInSsbBelowTheTones() {
        val before = Radio.aprsFreq.value to Radio.aprsBaud.value
        try {
            Radio.setAprsChannel(10_149_300, 300)
            assertEquals(300, Radio.prefs.aprsBaud)
            start(Function.APRS)
            assertEquals("the middle of the tones comes out at 1000 Hz", 10_148_300L, fake.last("analogTune"))
            assertEquals(listOf(Demod.USB.id, 1_800), fake.calls.last { it.name == "setDemod" }.args.toList())
            assertEquals(true, fake.last("setAudioTap"))
            assertEquals("FX.25 and IL2P from the engine", 300, fake.last("setPacketDecoder"))
            Radio.setAprsChannel(144_800_000, 1200)
            assertEquals("back on 2 m the audio tap is off", false, fake.last("setAudioTap"))
            assertEquals(144_800_000L, fake.last("analogTune"))
            assertEquals(Demod.NFM.id, fake.calls.last { it.name == "setDemod" }.args[0])
        } finally {
            Radio.stop(); idle()
            Radio.setAprsBaud(before.second)
            Radio.setAprsFreq(before.first)
        }
    }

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
            ticks(1_300)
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
            ticks(900)  // the first round: the reading dropped after the change, 600 ms measured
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
                synchronized(counts) { counts += Radio.dab.value.scanFound }
            }
            Radio.dabScan()
            val hold = Radio::class.java.getDeclaredField("dabScanHold").apply { isAccessible = true }
            val end = System.currentTimeMillis() + 20_000
            // the search starts on another thread: wait for it first (a hold left by an earlier test hid this)
            while (System.currentTimeMillis() < end && !Radio.dab.value.scanning && synchronized(counts) { counts.isEmpty() }) Thread.sleep(1)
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
     * The engine's lowest stick centre for an R820T/R828D (its PLL does not lock below it) reaches
     * the radio screen: the warning shows only with the centre below it, not while direct sampling
     * takes over below 24 MHz, and not when the engine knows no limit (an older answer of two values).
     */
    @Test fun tunerLowestCentre() {
        fake.answers["tunerFilter"] = { intArrayOf(-2, 0, 25_981_500, 25_313_500) }  // rtl_tcp, R820T at 1.92 MS/s
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            start(Function.RADIO)
            pump(400)
            val v = Radio.tunerFilter.value!!
            assertEquals(TunerFilter(-2, 0, 25_981_500, 25_313_500), v)
            assert(v.deadAt(25_700_000, directSampling = false)) { "centre 25.7 MHz is below the limit" }
            assert(!v.deadAt(25_981_500, directSampling = false) && !v.deadAt(27_115_000, directSampling = false)) { "at and above the limit" }
            assert(!v.deadAt(20_000_000, directSampling = true)) { "direct sampling below 24 MHz" }
            assert(v.deadAt(25_000_000, directSampling = true)) { "direct sampling is not used from 24 MHz up" }
            assert(!v.deadAt(0, directSampling = false)) { "no centre yet" }
            assert(!TunerFilter(-2, 0).deadAt(25_700_000, directSampling = false)) { "no limit known" }
            // switching the tuner filter on can move the stick centre in the engine (a higher limit):
            // the screen's centre follows at once, also through Fokus
            val before = Radio.settings.value.tunerFilter
            fake.answers["centerFrequency"] = { 26_206_500L }
            Radio.updateSettings { it.copy(tunerFilter = !before) }
            assertEquals(26_206_500L, Radio.analog.value.center)
            fake.answers["centerFrequency"] = { 25_981_500L }
            fake.answers["analogTune"] = { 25_981_500L }  // Fokus also retunes the radio on its new input
            Radio.setFocus(!Radio.focus.value)
            assertEquals(25_981_500L, Radio.analog.value.center)
            Radio.setFocus(!Radio.focus.value)
            Radio.updateSettings { it.copy(tunerFilter = before) }
        } finally {
            fake.answers.remove("centerFrequency"); fake.answers.remove("analogTune")
            listOf("tunerFilter", "sampleRate").forEach { fake.answers.remove(it) }
            Radio.stop(); idle()
        }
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
     * A stored gain is only where the next start begins, never its result: whatever is stored for
     * the stick (the top step an earlier session ended on, the bottom, a value that is no step of
     * this tuner, the value that means "tuner AGC"), the start measures anew, ends where the
     * station lies at the window, and that replaces the stored value.
     */
    @Test fun badStoredGainIsMeasuredAnewAndReplaced() {
        val station = -48.0  // inside the analog window from 18 to 31 dB
        stickWithBand({ station }, { 145_000_000L })
        deviceKey.set(Radio, "bad-stick")
        Radio.setDemod(Demod.NFM)
        val where = "RADIO:NFM"
        // from below the acquisition aims 1 dB over the lower edge and takes the step under that: up to 3.5 dB under it here
        val window = AutoGain.ANALOG.lowDbfs - 3.5..AutoGain.ANALOG.highDbfs
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
            for (bad in listOf(496, 0, 9_999, -500, Engine.GAIN_AUTO)) {
                Radio.prefs.setAutoGainFor("bad-stick", where, bad)
                fake.clear()
                start(Function.RADIO)
                val first = fake.last("setGain") as Int
                assertEquals("stored $bad: starts at the tuner's step nearest to it", AutoGain.nearest(r820t, bad), first)
                ticks(4_000)
                val g = fake.last("setGain") as Int
                assert(station + g / 10.0 in window) { "stored $bad: ended at $g, the station at ${station + g / 10.0} dBFS" }
                assertEquals("stored $bad: replaced by what was measured", g, Radio.prefs.autoGainFor("bad-stick", where))
                Radio.stop(); idle()
            }
        } finally { clearStick() }
    }

    /**
     * #54 point 1 through Radio's wiring: a quiet channel whose reading sits at the 8-bit ADC's
     * floor (both axes on the codes around the middle) at every gain. The control climbs to the top
     * step as before (the gain a weak signal under the floor needs), but stores nothing: that gain
     * was never measured. A value stored before stays as it was and is only a start point.
     */
    @Test fun gainAtTheAdcFloorIsNotStored() {
        stickWithBand({ -150.0 }, { 145_000_000L })
        val floor = 10 * kotlin.math.log10(2 * (0.5 / 127.5) * (0.5 / 127.5))
        fake.answers["takeLevel"] = {
            val g = (fake.last("setGain") as? Int ?: 0) / 10.0
            doubleArrayOf(0.0, 10 * kotlin.math.log10(Math.pow(10.0, (-150.0 + g) / 10) + Math.pow(10.0, floor / 10)), 300_000.0)
        }
        Radio.setDemod(Demod.NFM)
        val where = "RADIO:NFM"
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
            for (before in listOf(null, 496, 297)) {
                val key = "floor-stick-$before"
                deviceKey.set(Radio, key)
                if (before != null) Radio.prefs.setAutoGainFor(key, where, before)
                fake.clear()
                start(Function.RADIO)
                ticks(60_000)
                assertEquals("stored $before: on the top step", r820t.last(), fake.last("setGain"))
                assertEquals("stored $before: nothing stored", before, Radio.prefs.autoGainFor(key, where))
                Radio.stop(); idle()
            }
        } finally { clearStick() }
    }

    /**
     * The gain measured on a station is stored, and stays stored when the channel then goes quiet
     * and the control climbs on the floor: the next start begins at the station's gain, not at the
     * top step.
     */
    @Test fun storedGainOfAStationIsKeptWhenTheChannelGoesQuiet() {
        var station: Double? = -48.0  // inside the analog window from 18 to 31 dB
        stickWithBand({ -150.0 }, { 145_000_000L })
        val floor = 10 * kotlin.math.log10(2 * (0.5 / 127.5) * (0.5 / 127.5))
        fake.answers["takeLevel"] = {
            val g = (fake.last("setGain") as? Int ?: 0) / 10.0
            val sig = station?.let { Math.pow(10.0, (it + g) / 10) } ?: 0.0
            doubleArrayOf(0.0, 10 * kotlin.math.log10(sig + Math.pow(10.0, floor / 10)), 300_000.0)
        }
        deviceKey.set(Radio, "kept-stick")
        Radio.setDemod(Demod.NFM)
        val where = "RADIO:NFM"
        try {
            Radio.updateSettings { it.copy(gain = Engine.GAIN_AUTO) }
            start(Function.RADIO)
            ticks(30_000)
            val band = fake.last("setGain") as Int
            assertEquals("the station's gain", band, Radio.prefs.autoGainFor("kept-stick", where))
            station = null
            ticks(900_000)
            assertEquals("climbed on the floor", r820t.last(), fake.last("setGain"))
            assertEquals("the station's gain stays stored", band, Radio.prefs.autoGainFor("kept-stick", where))
            Radio.stop(); idle()
            fake.clear()
            start(Function.RADIO)
            assertEquals("the next start begins there", band, fake.last("setGain"))
        } finally { clearStick() }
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
    /**
     * Every function starts and stops cleanly; stopping leaves the receiver unmuted. After any
     * function, the radio plays: not muted, full volume, the user's AFC, no Morse decoder unless chosen.
     */
    @Test fun everyFunctionStartsAndStopsAndLeavesNothingForTheRadio() {
        for (f in starts.keys) {
            start(f)
            Radio.stop(); idle()
            assertEquals(Function.IDLE, Radio.function.value)
            assertNotEquals("$f left the receiver muted", true, fake.last("setAudioMuted"))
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

    /**
     * Wideband pager: a drag in the spectrum (a call per 2.5 kHz step) retunes at once, and the
     * decoders start anew only once, after the frequency rests; back on a channel of the running
     * set they are not restarted at all.
     */
    @Test fun pagerWidebandDragRestartsOnce() {
        try {
            Radio.pagerRestartMs = 300
            Radio.setPagerFreq(147_325_000)
            Radio.setPagerWide(true)
            start(Function.PAGER)
            val set = Radio.pagerChannels.value
            fake.clear()
            for (i in 1..10) Radio.setPagerFreq(147_325_000 + i * 2_500L)
            idle()
            assertEquals("decoders restarted during the drag", 0, fake.count("setPagerChannels"))
            assertEquals("the receiver follows", 10, fake.count("analogTune"))
            Radio.setPagerFreq(147_325_000)  // back where it was: the same channels
            Thread.sleep(600); idle()
            assertEquals("same channels, no restart", 0, fake.count("setPagerChannels"))
            assertEquals(set, Radio.pagerChannels.value)
            fake.clear()
            for (i in 1..10) Radio.setPagerFreq(147_325_000 + i * 2_500L)
            Thread.sleep(800); idle()
            assertEquals("one restart after the drag", 1, fake.count("setDemod"))
            assertEquals(pagerWideChannels(147_350_000), Radio.pagerChannels.value)
        } finally {
            Radio.stop(); idle()
            Radio.pagerRestartMs = 400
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
        val expected = mapOf(Function.DCF77 to false, Function.VDL2 to false, Function.TETRA to false, Function.TETRAPOL to false, Function.P25 to false, Function.MPT1327 to false, Function.HDLC4800 to false, Function.SATTLM to false, Function.SONDE to true, Function.RADIO to true)
        for ((f, afc) in expected) {
            start(f)
            Radio.updateSettings { it.copy(gain = it.gain) }
            idle()
            assertEquals("$f: AFC after a settings change", afc, fake.last("setAfc"))
            Radio.stop(); idle()
        }
        Radio.setAfc(false)
    }

    /** FreeDV follows its switch in the radio and is off while FT8 uses the SSB receiver. */
    @Test fun freedvOffUnderFt8() {
        start(Function.RADIO)
        Radio.setFreedv(true)
        assertEquals(true, fake.last("setFreedvDecoder"))
        start(Function.FT8)
        assertEquals(false, fake.last("setFreedvDecoder"))
        start(Function.RADIO)
        assertEquals(true, fake.last("setFreedvDecoder"))
        Radio.setFreedv(false)
        assertEquals(false, fake.last("setFreedvDecoder"))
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
        fun waitFor(n: Int) = waitTools(tools, n)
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

    /**
     * Selcall/DTMF squelch: with a code set, the NFM speaker is closed until the own call is
     * decoded, then open; another channel closes it again, and it is open (off) in another
     * function, after Stop and without a code. The address is made up.
     */
    @Test fun toneCallSquelchFollowsTheRadio() {
        val before = Radio.toneSignals
        val tools = java.util.Collections.synchronizedList(mutableListOf<FakeToneTool>())
        fun waitFor(n: Int) = waitTools(tools, n)
        fun closed() = fake.last("setCallSquelch") as Boolean
        fake.answers["squelchOpen"] = { true }
        fake.answers["scanDetect"] = { floatArrayOf(1f, 1f, 1f, 0f) }  // a carrier
        Radio.toneSignals = ToneSignalRunner { FakeToneTool().also { tools += it } }
        try {
            Radio.setDemod(Demod.NFM)
            start(Function.RADIO)
            Radio.setToneSystems(setOf(ToneSystem.ZVEI1))
            assertEquals(false, closed())  // no code: the speaker is not touched
            Radio.setToneCall("12245")
            assert(closed()) { "a code closes the speaker" }
            waitFor(1)
            tools[0].line("ZVEI1: 54321")
            assert(closed()) { "another address" }
            assertEquals(ToneCallState.WAITING, Radio.toneCallState.value)
            tools[0].line("ZVEI1: 12E45")
            assert(!closed()) { "the own call opens it" }
            assertEquals(ToneCallState.OPEN, Radio.toneCallState.value)

            val f = Radio.analog.value.freq
            Radio.tune(f + 12_500)
            assert(closed()) { "another channel closes it" }
            assertEquals(ToneCallState.WAITING, Radio.toneCallState.value)
            waitFor(2)
            tools[1].line("ZVEI1: 12E45")
            assert(!closed())

            start(Function.DCF77)
            assert(!closed()) { "only the radio has it" }
            start(Function.RADIO)
            Radio.setDemod(Demod.NFM)
            assert(closed()) { "a new start waits for the call again" }
            Radio.setDemod(Demod.AM)
            assert(!closed()) { "NFM only" }
            Radio.setDemod(Demod.NFM)
            assert(closed())
            Radio.setToneCall("")
            assert(!closed()) { "no code: off" }
            Radio.setToneCall("12245")
            Radio.stop(); idle()
            assert(!closed()) { "Stop leaves it open" }
        } finally {
            Radio.setToneCall("")
            Radio.setToneSystems(emptySet())
            Radio.toneSignals = before
            fake.answers.remove("squelchOpen")
            fake.answers.remove("scanDetect")
        }
    }

    /** Runs [body] in the radio (NFM) with stand-in tone decoders for [systems] and the call code [code]. */
    private fun withCallSquelch(systems: Set<ToneSystem>, code: String, body: (tools: MutableList<FakeToneTool>, waitFor: (Int) -> Unit) -> Unit) {
        val before = Radio.toneSignals
        val tools = java.util.Collections.synchronizedList(mutableListOf<FakeToneTool>())
        fun waitFor(n: Int) = waitTools(tools, n)
        var now = 0L  // the runner's clock: moved past its guard after a new channel
        // restarts of an ended multimon-ng (#112) run at once instead of after 1, 3 and 10 s
        Radio.toneSignals = ToneSignalRunner({ now += 1_000; now }, { _, task -> kotlin.concurrent.thread(isDaemon = true) { task() } }) { FakeToneTool().also { tools += it } }
        try {
            Radio.setDemod(Demod.NFM)
            start(Function.RADIO)
            Radio.setToneSystems(systems)
            Radio.setToneCall(code)
            body(tools, ::waitFor)
        } finally {
            Radio.setToneCall("")
            Radio.setToneSystems(emptySet())
            Radio.toneSignals = before
            Radio.callClock = { System.nanoTime() / 1_000_000 }
            Radio.toneRestartMs = 300
            fake.answers.remove("squelchOpen")
            fake.answers.remove("scanDetect")
        }
    }

    /** Waits until [n] stand-in tone decoders were made and taken over: they come up before the runner commits them. */
    private fun waitTools(tools: List<FakeToneTool>, n: Int) {
        val end = System.currentTimeMillis() + 5_000
        while ((tools.size < n || Radio.toneSignals.runningSystems() == null) && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals(n, tools.size)
    }

    /** Waits (the signal poll runs every 150 ms) until the call squelch is in [want] and the engine got it from the poll. */
    private fun waitCall(want: ToneCallState) {
        val end = System.currentTimeMillis() + 3_000
        while (Radio.toneCallState.value != want && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(want, Radio.toneCallState.value)
        while (fake.last("setCallSquelch") != (want == ToneCallState.WAITING) && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(want == ToneCallState.WAITING, fake.last("setCallSquelch"))
    }

    /**
     * The call squelch does not close the speaker when nothing could open it: only the dual tones
     * chosen, a code none of the chosen systems decodes, or a decoder that failed. Made-up codes.
     */
    @Test fun toneCallSquelchStaysOpenWhenItCannotWork() {
        withCallSquelch(setOf(ToneSystem.DUALTONE), "12345") { _, _ -> waitCall(ToneCallState.NO_MATCH) }
        withCallSquelch(setOf(ToneSystem.ZVEI1), "*12") { _, _ -> waitCall(ToneCallState.NO_MATCH) }
        withCallSquelch(setOf(ToneSystem.DTMF), "E12") { _, _ -> waitCall(ToneCallState.NO_MATCH) }
        withCallSquelch(setOf(ToneSystem.DTMF, ToneSystem.ZVEI1), "*12") { _, _ -> waitCall(ToneCallState.WAITING) }
        withCallSquelch(setOf(ToneSystem.ZVEI1), "12345") { tools, waitFor ->
            waitFor(1)
            waitCall(ToneCallState.WAITING)
            // the error stands only once the restarts are used up
            for (i in 0..TONE_RESTART_DELAYS_MS.size) {
                waitFor(i + 1)
                tools[i].exit("multimon hat sich beendet (Code 139)")
                if (i < TONE_RESTART_DELAYS_MS.size) assertEquals(ToneCallState.WAITING, Radio.toneCallState.value)
            }
            waitCall(ToneCallState.NO_DECODER)
            Radio.setToneSystems(setOf(ToneSystem.ZVEI2))  // new decoders: armed again
            waitFor(TONE_RESTART_DELAYS_MS.size + 2)
            waitCall(ToneCallState.WAITING)
        }
    }

    /**
     * Through the signal poll: the call opens on its channel and closes 2 s after the carrier
     * ended; with the level squelch set its carrier counts (a weak station the detector does not
     * call present stays open); a clear carrier without speech closes it after 30 s.
     */
    @Test fun toneCallSquelchClosesAtTheEndOfTheCarrier() {
        var clk = 0L
        Radio.callClock = { clk }
        var present = true
        var modulated = true
        var level = true
        fake.answers["scanDetect"] = { floatArrayOf(1f, if (present) 1f else 0f, if (modulated) 1f else 0f, 0f) }
        fake.answers["squelchOpen"] = { level }
        val squelchBefore = Radio.analog.value.squelch
        withCallSquelch(setOf(ToneSystem.ZVEI1), "12345") { tools, waitFor ->
            waitFor(1)
            tools[0].line("ZVEI1: 12345")
            waitCall(ToneCallState.OPEN)
            present = false  // squelch off: the detector decides
            clk += CALL_HANG_MS - 100
            Thread.sleep(400)
            assertEquals(ToneCallState.OPEN, Radio.toneCallState.value)
            clk += 200
            waitCall(ToneCallState.WAITING)

            Radio.setSquelch(-60f)  // level squelch set: a weak station it passes keeps it open
            tools[0].line("ZVEI1: 12345")
            waitCall(ToneCallState.OPEN)
            clk += 10_000
            Thread.sleep(400)
            assertEquals(ToneCallState.OPEN, Radio.toneCallState.value)
            level = false
            Thread.sleep(400)
            clk += CALL_HANG_MS
            waitCall(ToneCallState.WAITING)

            level = true; present = true; modulated = false  // a steady carrier without speech
            tools[0].line("ZVEI1: 12345")
            waitCall(ToneCallState.OPEN)
            Thread.sleep(400)
            clk += CALL_IDLE_MS
            waitCall(ToneCallState.WAITING)
        }
        Radio.setSquelch(squelchBefore)
    }

    /** The scanner: moving on closes it, the call on the channel listened to opens it, and it stays open when the scan stops there. */
    @Test fun toneCallSquelchFollowsTheScanner() {
        fake.answers["squelchOpen"] = { true }
        fake.answers["scanDetect"] = { floatArrayOf(1f, 1f, 1f, 0f) }
        withCallSquelch(setOf(ToneSystem.ZVEI1), "12345") { tools, waitFor ->
            waitFor(1)
            Radio.toneRestartMs = 600_000
            scanHost.onWindow(0)
            scanHost.onListen(ScanChannel(446_006_250, Demod.NFM, 12_500, ""), 0)
            waitCall(ToneCallState.WAITING)
            tools[0].line("ZVEI1: 12345")
            waitCall(ToneCallState.OPEN)
            scanHost.onWindow(0)  // the stick moves on
            waitCall(ToneCallState.WAITING)
            scanHost.onListen(ScanChannel(446_006_250, Demod.NFM, 12_500, ""), 0)
            waitCall(ToneCallState.WAITING)  // the same channel again: a new transmission waits for its call
            tools[0].line("ZVEI1: 12345")
            waitCall(ToneCallState.OPEN)
            scanHost.onListen(ScanChannel(446_018_750, Demod.NFM, 12_500, ""), 0)
            waitCall(ToneCallState.WAITING)  // another channel
            tools[0].line("ZVEI1: 12345")
            waitCall(ToneCallState.OPEN)
            scanHost.onScanStopped()  // the scan ends on this channel: the call goes on
            waitCall(ToneCallState.OPEN)
            assertEquals(1, tools.size)
        }
    }

    /** The tone heard in the last run is not shown on the next start: the poll fills it from the new station. */
    @Test fun heardToneIsClearedOnAStart() {
        fake.answers["toneHeard"] = { intArrayOf(-1, 0) }  // the engine: nothing heard yet
        Radio.setDemod(Demod.NFM)
        start(Function.RADIO)
        set(Radio, "_toneHeard", ToneHeard(3, 0))  // 74.4 Hz, heard before
        Radio.stop(); idle()
        assertEquals(ToneHeard(), Radio.toneHeard.value)
        set(Radio, "_toneHeard", ToneHeard(3, 0))
        start(Function.RADIO)
        assertEquals(ToneHeard(), Radio.toneHeard.value)
        fake.answers.remove("toneHeard")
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
        fun waitFor(n: Int) = waitTools(tools, n)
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
        assertEquals("JSON keeps the decoder", p, app.pocketspectra.data.presetsFromJson(app.pocketspectra.data.presetsToJson(listOf(p))).single())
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

    /**
     * Leaving the radio or digital voice while its scanner runs: the scan's end does not tune the
     * function that is being left once more or change its input (a restart of the stream for nothing).
     */
    @Test fun leavingDuringAScanDoesNotRetuneTheOldFunction() {
        fake.answers["sampleRate"] = { 1_920_000 }
        val focusBefore = Radio.focus.value
        try {
            Radio.setDemod(Demod.NFM)
            Radio.setFocus(true)
            start(Function.RADIO)
            Radio.startScan(listOf(ScanChannel(145_500_000, Demod.NFM, 12_500, "A"), ScanChannel(145_600_000, Demod.NFM, 12_500, "B")))
            assertEquals(true, Radio.scanner.running)
            fake.clear()
            Radio.stop(); idle()
            fun narrowed() = synchronized(fake.calls) { fake.calls.count { it.name == "setAnalogNarrow" && it.args[0] == true } }
            assertEquals("radio: input changed for the function left", 0, narrowed())
            assertEquals("radio: tuned once more", 0, fake.count("analogTune"))
            assertEquals("the user's squelch is back", Radio.analog.value.squelch, fake.last("setSquelch"))

            start(Function.DIGIVOICE)
            Radio.startVoiceScan(Radio.VoiceBand("Test", 430_000_000, 431_000_000, 12_500))
            assertEquals(true, Radio.voiceScanner.running)
            fake.clear()
            Radio.stop(); idle()
            assertEquals("digital voice: input changed for the function left", 0, narrowed())
            assertEquals("digital voice: tuned once more", 0, fake.count("analogTune"))
            assertEquals(false, Radio.voiceScanner.running)

            // a scan stopped by hand still goes back to normal listening
            start(Function.DIGIVOICE)
            Radio.startVoiceScan(Radio.VoiceBand("Test", 430_000_000, 431_000_000, 12_500))
            fake.clear()
            Radio.stopVoiceScan()
            assertEquals(1, narrowed())
            assertEquals(1, fake.count("analogTune"))
        } finally {
            fake.answers.remove("sampleRate")
            Radio.setFocus(focusBefore)
        }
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

    /**
     * Leaving [f] while its carrier search ([search]) runs: nothing of the search acts on the next
     * function. It neither retunes nor starts its decoder ([decoder]) again. The search takes each
     * step on the main thread, so a step runs before the function is left or not at all; the test
     * waits until the search has tuned a step (it passed before without the search ever running).
     */
    private fun searchStopsWithTheFunction(f: Function, decoder: String, search: () -> Unit) {
        start(f)
        val tuned = fake.count("analogTune")
        search()
        waitFor(2_000) { fake.count("analogTune") > tuned }
        assertEquals("the search never tuned a step: nothing was tested", true, fake.count("analogTune") > tuned)
        start(Function.RADIO)
        fake.clear()
        pump(1_000)
        assertEquals("$f decoder started after leaving $f", 0, startsOf(decoder))
        assertEquals("retuned by the search after leaving $f", 0, fake.count("analogTune"))
    }

    @Test fun tetraSearchStopsWithTheFunction() =
        searchStopsWithTheFunction(Function.TETRA, "setTetraDecoder") { Radio.searchTetra(Radio.tetraFreq.value + 1_000_000) }

    @Test fun tetrapolSearchStopsWithTheFunction() {
        searchStopsWithTheFunction(Function.TETRAPOL, "setTetrapolDecoder") { Radio.searchTetrapol(Radio.tetrapolFreq.value, Radio.tetrapolFreq.value + 1_000_000) }
        assertEquals(false, Radio.tetrapolSearching.value)
    }

    @Test fun p25SearchStopsWithTheFunction() {
        searchStopsWithTheFunction(Function.P25, "setP25Decoder") { Radio.searchP25(Radio.p25Freq.value, Radio.p25Freq.value + 1_000_000) }
        assertEquals(false, Radio.p25Searching.value)
    }

    /**
     * A Tetrapol decoder record (jni.cpp tetrapolPoll): [cell] valid with a made-up identity (the
     * test base station's: country 18, network 3, base network 7, cell 5/33), else none; [locked],
     * [sysinfos], offset [errHz].
     */
    private fun tetrapolRecord(cell: Boolean, locked: Boolean, sysinfos: Long, errHz: Long): ByteArray =
        listOf(
            if (cell) 1 else 0, 0, 0, 0, 0, if (cell) 18 else -1, if (cell) 3 else -1, 1, 0, -1, if (cell) 7 else 0, 0, if (cell) 5 else 0, if (cell) 33 else 0,
            -1, 0, 0, 0, 0, -1, -1, -1, -1, 0, 0, 0, -1, -1, 41,
            if (locked) 50L else 0L, if (locked) 50L else 0L, sysinfos, 0L, 0L, 0L, 0L, 0L, 0L, 0L, if (locked) 1 else 0, if (sysinfos > 0) 1 else 0, "$errHz",
        ).joinToString("\u001f").toByteArray(Charsets.ISO_8859_1)

    /**
     * The Tetrapol spectrum search through Radio, against the fake engine: the searches' spectrum
     * of each window comes from a synthetic band ([SyntheticBand]: a control channel and a traffic
     * channel off the raster, an unmodulated spur), the decoder's record from what is on the air
     * where the search tuned the receiver. The whole band is set before the first window and given
     * back at the end; every carrier is listed once with what the decoder said, the spur is not;
     * afterwards the decoder stays on the control channel.
     */
    @Test fun tetrapolSpectrumSearchListsTheCarriers() {
        val band = SyntheticBand(seed = 3)
        val control = 380_233_700L
        val traffic = 380_581_200L
        band.carriers += SyntheticBand.Carrier(control, SyntheticBand.Kind.GMSK, 28.0)
        band.carriers += SyntheticBand.Carrier(traffic, SyntheticBand.Kind.GMSK, 14.0)
        band.carriers += SyntheticBand.Carrier(380_700_000, SyntheticBand.Kind.CW, 25.0)
        var centre = 0L
        var tuned = 0L
        var looks = 0
        fake.answers["sampleRate"] = { 1_920_000 }
        fake.answers["setHwFrequency"] = { a -> centre = a[0] as Long; null }
        fake.answers["analogTune"] = { a ->
            tuned = a[0] as Long
            if (abs(tuned - centre) !in SCAN_HOLE_HZ..scanEdgeHz(1_920_000)) centre = tuned - 300_000
            centre
        }
        fake.answers["searchSpectrumBegin"] = { ++looks }
        fake.answers["searchSpectrumRead"] = { a ->
            val (mean, max) = band.searchSpectrum(centre, SearchProfile.SHORT_DWELL_MS, a[0] as Int)
            mean.copyInto(a[1] as FloatArray)
            max.copyInto(a[2] as FloatArray)
            1
        }
        fake.answers["tetrapolPoll"] = { _ ->
            when {
                abs(tuned - control) <= 1_500 -> tetrapolRecord(true, true, 2, control - tuned)
                abs(tuned - traffic) <= 1_500 -> tetrapolRecord(false, true, 0, traffic - tuned)
                else -> tetrapolRecord(false, false, 0, 0)
            }
        }
        val timing = Radio.tetrapolCheckTiming
        Radio.tetrapolCheckTiming = TetrapolCheckTiming(lockMs = 150, bchMs = 300, cellMs = 300, pollMs = 20)
        try {
            start(Function.TETRAPOL)
            Radio.setTetrapolStepSearch(false)
            Radio.tetrapol.clear()
            fake.clear()
            Radio.searchTetrapolChosen(380_000_000, 381_000_000)
            val end = System.currentTimeMillis() + 60_000
            pump(100)
            while (Radio.tetrapolSearching.value && System.currentTimeMillis() < end) pump(50)
            assertEquals("search ended", false, Radio.tetrapolSearching.value)
            val calls = synchronized(fake.calls) { fake.calls.map { it.name to it.args.firstOrNull() } }
            val whole = calls.indexOfFirst { it.first == "setTunerFilterWhole" && it.second == true }
            val firstLook = calls.indexOfFirst { it.first == "setHwFrequency" }
            assert(whole in 0 until firstLook) { "whole band not set before the first window" }
            assertEquals("whole band given back", false, calls.last { it.first == "setTunerFilterWhole" }.second)
            assertEquals("every window looked at once", planSearchWindows(380_000_000, 381_000_000, 1_920_000).size, looks)
            val list = Radio.tetrapolCarriers.value
            assertEquals(list.toString(), listOf(control, traffic), list.map { it.freqHz })
            assertEquals(listOf(CarrierState.CONTROL, CarrierState.IN_SYNC), list.map { it.state })
            assertEquals(7, list[0].info?.bnId)
            assertEquals(33, list[0].info?.bsId)
            assertEquals(true, Radio.tetrapolSearchProgress.value?.done)
            assertEquals("stays on the control channel", control, Radio.tetrapolFreq.value)
            assertEquals("decoder tuned there", control, calls.last { it.first == "analogTune" }.second)
            // the cell was confirmed at the measured centre and again on the listed frequency: one
            // entry in «Gefundene Zellen», at the listed frequency (a tap tunes there)
            pump(TetrapolRunner.POLL_MS + 300)
            assertEquals(listOf(control), Radio.tetrapol.seen.value.map { it.tunedHz })
        } finally {
            Radio.tetrapolCheckTiming = timing
            listOf("sampleRate", "setHwFrequency", "analogTune", "searchSpectrumBegin", "searchSpectrumRead", "tetrapolPoll").forEach { fake.answers.remove(it) }
        }
    }

    /** The step-by-step search stays reachable: with it chosen, the search tunes raster steps and looks at no spectrum. */
    @Test fun tetrapolStepSearchStaysReachable() {
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            start(Function.TETRAPOL)
            Radio.setTetrapolStepSearch(true)
            fake.clear()
            Radio.searchTetrapolChosen(380_000_000, 381_000_000)
            pump(300)
            assert(fake.count("analogTune") > 0) { "no step tuned" }
            assertEquals(0, fake.count("searchSpectrumBegin"))
        } finally {
            Radio.setTetrapolStepSearch(false)
            fake.answers.remove("sampleRate")
        }
    }

    /**
     * Playing back a recording the engine keeps the recording's centre, so the windows of the
     * spectrum search would not move it: the search goes step by step, and the screen shows no
     * list or progress of an earlier spectrum search.
     */
    @Test fun tetrapolSearchDuringPlaybackGoesStepByStep() {
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            start(Function.TETRAPOL)
            set(Radio, "_tetrapolCarriers", listOf(FoundCarrier<TetrapolCell>(380_100_000, 380_100_000, 20f, CarrierState.IN_SYNC)))
            set(Radio, "_tetrapolSearchProgress", CarrierSearchProgress(3, 3, done = true))
            set(Radio, "_playback", app.pocketspectra.data.Recording(java.io.File("PS_TETRAPOL_380000000_1920000_380000000_20261215-120000.cu8")))
            fake.clear()
            Radio.searchTetrapolSpectrum(380_000_000, 381_000_000)
            pump(300)
            assertEquals(0, fake.count("searchSpectrumBegin") + fake.count("setHwFrequency"))
            assert(fake.count("analogTune") > 0) { "no step tuned" }
            assertEquals(false, Radio.tetrapolSearchSpectrum.value)
            assertEquals(emptyList<FoundCarrier<TetrapolCell>>(), Radio.tetrapolCarriers.value)
            assertEquals(null, Radio.tetrapolSearchProgress.value)
        } finally {
            set(Radio, "_playback", null)
            fake.answers.remove("sampleRate")
        }
    }

    /** Leaving Tetrapol while the spectrum search waits for a window: it neither retunes nor starts its decoder again. */
    @Test fun tetrapolSpectrumSearchStopsWithTheFunction() {
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            start(Function.TETRAPOL)
            Radio.searchTetrapolSpectrum(380_000_000, 381_000_000)
            pump(100)
            assert(fake.count("searchSpectrumBegin") > 0) { "no window asked for" }
            start(Function.RADIO)
            fake.clear()
            pump(1_000)
            assertEquals("Tetrapol decoder started after leaving Tetrapol", 0, startsOf("setTetrapolDecoder"))
            assertEquals("retuned by the search after leaving Tetrapol", 0, fake.count("setHwFrequency") + fake.count("analogTune"))
            assertEquals(false, Radio.tetrapolSearching.value)
        } finally { fake.answers.remove("sampleRate") }
    }

    /**
     * A TETRA decoder record (jni.cpp tetraPoll): with [cell] a cell with its SYSINFO (made-up
     * network 901-77, colour code 5, location area 12, main carrier [dlHz]), else none; [locked]
     * with bursts; offset [errHz].
     */
    private fun tetraRecord(cell: Boolean, locked: Boolean, errHz: Long, dlHz: Long = 0): ByteArray {
        val f = MutableList<Any>(48) { 0 }
        f[27] = "----"
        if (cell) { f[0] = 1; f[1] = 901; f[2] = 77; f[3] = 5; f[12] = 1; f[13] = dlHz; f[14] = 12; f[20] = 3; f[21] = 1 }
        if (locked) { f[23] = 100; f[24] = 1 }
        f[25] = "$errHz"
        return f.joinToString("\u001f").toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * A P25 decoder record (jni.cpp p25Poll): [control] a control channel whose site is shown
     * (NAC 293, made-up WACN, system, RFSS 4, site 17), [voice] frames of a voice carrier only
     * (NAC 2A5), else nothing; offset [errHz].
     */
    private fun p25Record(control: Boolean, voice: Boolean, errHz: Long): ByteArray {
        val on = control || voice
        return listOf(
            if (control) 1 else 0, if (control) 0x293 else if (voice) 0x2A5 else -1, if (control) 1 else 0, 0xBEE07, 0x3A1, 0x12, 0x1123, 0x70,
            if (control) 1 else 0, 4, 17, 0x3A1, 0x12, 0x1123, 0x70, 1, 0, 0, 0, 0, 0L,
            if (on) 40L else 0L, if (on) 40L else 0L, 0L, 0L, if (voice) 30L else 0L, if (control) 40L else 0L, 0L, 0L,
            if (control) 120L else 0L, 0L, if (control) 60L else 0L, 0L, 0L, 0L, if (on) 1 else 0, 0, "$errHz",
        ).joinToString("\u001f").toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * The fake engine for a spectrum search over [band]: the stick's centre follows setHwFrequency,
     * the searches' spectrum of each window comes from the band, and [poll] (the decoder's record)
     * from what is on the air where the search tuned the receiver. Returns the number of looks so far.
     */
    private fun spectrumSearchEngine(band: SyntheticBand, poll: String, record: (Long) -> ByteArray): () -> Int {
        var centre = 0L
        var tuned = 0L
        var looks = 0
        fake.answers["sampleRate"] = { 1_920_000 }
        fake.answers["setHwFrequency"] = { a -> centre = a[0] as Long; null }
        fake.answers["analogTune"] = { a ->
            tuned = a[0] as Long
            if (abs(tuned - centre) !in SCAN_HOLE_HZ..scanEdgeHz(1_920_000)) centre = tuned - 300_000
            centre
        }
        fake.answers["searchSpectrumBegin"] = { ++looks }
        fake.answers["searchSpectrumRead"] = { a ->
            val (mean, max) = band.searchSpectrum(centre, SearchProfile.SHORT_DWELL_MS, a[0] as Int)
            mean.copyInto(a[1] as FloatArray)
            max.copyInto(a[2] as FloatArray)
            1
        }
        fake.answers[poll] = { _ -> record(tuned) }
        return { looks }
    }

    private fun removeSpectrumSearchEngine(poll: String) =
        listOf("sampleRate", "setHwFrequency", "analogTune", "searchSpectrumBegin", "searchSpectrumRead", poll).forEach { fake.answers.remove(it) }

    /** Runs the main looper until [searching] is false (at most a minute). */
    private fun waitForSearch(searching: () -> Boolean) {
        val end = System.currentTimeMillis() + 60_000
        pump(100)
        while (searching() && System.currentTimeMillis() < end) pump(50)
        assertEquals("search ended", false, searching())
    }

    /**
     * The TETRA spectrum search through Radio, against the fake engine: a main carrier of a cell
     * and a carrier with bursts but no cell, both on the 6.25 kHz grid but off the 25 kHz steps,
     * and a line. The whole band is set before the first window and given back; both carriers are
     * listed once (the cell with what it broadcasts), the line is not; the decoder stays on the
     * main carrier, and «Gefundene Zellen» has one entry for it.
     */
    @Test fun tetraSpectrumSearchListsTheCarriers() {
        val band = SyntheticBand(seed = 17)
        val main = 425_212_500L
        val other = 425_593_750L
        band.carriers += SyntheticBand.Carrier(main, SyntheticBand.Kind.TETRA, 25.0)
        band.carriers += SyntheticBand.Carrier(other, SyntheticBand.Kind.TETRA, 16.0)
        band.carriers += SyntheticBand.Carrier(425_700_000, SyntheticBand.Kind.CW, 25.0)
        val looks = spectrumSearchEngine(band, "tetraPoll") { tuned ->
            when {
                abs(tuned - main) <= 1_500 -> tetraRecord(true, true, main - tuned, main)
                abs(tuned - other) <= 1_500 -> tetraRecord(false, true, other - tuned)
                else -> tetraRecord(false, false, 0)
            }
        }
        val timing = Radio.tetraCheckTiming
        Radio.tetraCheckTiming = TetraCheckTiming(lockMs = 150, cellMs = 300, infoMs = 300, pollMs = 20)
        try {
            start(Function.TETRA)
            Radio.setTetraStepSearch(false)
            Radio.tetra.clear()
            fake.clear()
            Radio.searchTetraChosen(425_000_000, 426_000_000)
            waitForSearch { Radio.tetraSearching.value }
            val calls = synchronized(fake.calls) { fake.calls.map { it.name to it.args.firstOrNull() } }
            val whole = calls.indexOfFirst { it.first == "setTunerFilterWhole" && it.second == true }
            assert(whole in 0 until calls.indexOfFirst { it.first == "setHwFrequency" }) { "whole band not set before the first window" }
            assertEquals("whole band given back", false, calls.last { it.first == "setTunerFilterWhole" }.second)
            assertEquals("every window looked at once", planSearchWindows(425_000_000, 426_000_000, 1_920_000).size, looks())
            val list = Radio.tetraCarriers.value
            assertEquals(list.toString(), listOf(main, other), list.map { it.freqHz })
            assertEquals(listOf(CarrierState.CONTROL, CarrierState.IN_SYNC), list.map { it.state })
            assertEquals(901, list[0].info?.mcc)
            assertEquals(12, list[0].info?.la)
            assertEquals(true, Radio.tetraSearchProgress.value?.done)
            assertEquals("stays on the main carrier", main, Radio.tetraFreq.value)
            assertEquals("decoder tuned there", main, calls.last { it.first == "analogTune" }.second)
            pump(TetraRunner.POLL_MS + 300)
            assertEquals("one entry for the cell, at the listed frequency", listOf(main), Radio.tetra.seen.value.map { it.tunedHz })
        } finally {
            Radio.tetraCheckTiming = timing
            removeSpectrumSearchEngine("tetraPoll")
        }
    }

    /**
     * The P25 spectrum search through Radio: a control channel and a voice carrier off the raster,
     * a line. Both listed once, the control channel with its site, the voice carrier with nothing
     * but that it is one; the decoder stays on the control channel. With only the voice carrier on
     * the air it goes back to where it was, not onto the voice carrier.
     */
    @Test fun p25SpectrumSearchListsTheCarriers() {
        val band = SyntheticBand(seed = 19)
        val control = 851_316_300L
        val voice = 851_612_500L
        band.carriers += SyntheticBand.Carrier(control, SyntheticBand.Kind.C4FM, 26.0)
        band.carriers += SyntheticBand.Carrier(voice, SyntheticBand.Kind.C4FM, 15.0)
        band.carriers += SyntheticBand.Carrier(851_700_000, SyntheticBand.Kind.CW, 25.0)
        var controlOn = true
        val looks = spectrumSearchEngine(band, "p25Poll") { tuned ->
            when {
                controlOn && abs(tuned - control) <= 1_500 -> p25Record(true, false, control - tuned)
                abs(tuned - voice) <= 1_500 -> p25Record(false, true, voice - tuned)
                else -> p25Record(false, false, 0)
            }
        }
        val timing = Radio.p25CheckTiming
        Radio.p25CheckTiming = P25CheckTiming(lockMs = 150, tsduMs = 300, siteMs = 300, pollMs = 20)
        try {
            Radio.setP25Raster(12_500)
            Radio.setP25Freq(851_000_000)
            start(Function.P25)
            Radio.setP25StepSearch(false)
            Radio.p25.clear()
            fake.clear()
            Radio.searchP25Chosen(851_000_000, 852_000_000)
            waitForSearch { Radio.p25Searching.value }
            assertEquals("every window looked at once", planSearchWindows(851_000_000, 852_000_000, 1_920_000).size, looks())
            val list = Radio.p25Carriers.value
            assertEquals(list.toString(), listOf(control, voice), list.map { it.freqHz })
            assertEquals(listOf(CarrierState.CONTROL, CarrierState.IN_SYNC), list.map { it.state })
            assertEquals(0x293, list[0].info?.nac)
            assertEquals(17, list[0].info?.site)
            assertEquals("nothing of the voice carrier is kept", null, list[1].info)
            assertEquals("stays on the control channel", control, Radio.p25Freq.value)
            pump(P25Runner.POLL_MS + 300)
            assertEquals("one entry for the site, at the listed frequency", listOf(control), Radio.p25.seen.value.map { it.tunedHz })

            // only the voice carrier on the air: back to where it was
            controlOn = false
            band.carriers.removeAt(0)
            Radio.setP25Freq(851_000_000)
            Radio.searchP25Chosen(851_000_000, 852_000_000)
            waitForSearch { Radio.p25Searching.value }
            assertEquals(listOf(CarrierState.IN_SYNC), Radio.p25Carriers.value.map { it.state })
            assertEquals("not onto the voice carrier", 851_000_000L, Radio.p25Freq.value)
        } finally {
            Radio.p25CheckTiming = timing
            removeSpectrumSearchEngine("p25Poll")
            Radio.clearP25Carriers()
        }
    }

    /** The step-by-step searches of TETRA and P25 stay reachable: chosen, they tune raster steps and look at no spectrum. */
    @Test fun tetraAndP25StepSearchStayReachable() {
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            for ((f, search) in listOf<Pair<Function, () -> Unit>>(
                Function.TETRA to { Radio.setTetraStepSearch(true); Radio.searchTetraChosen(392_000_000, 393_000_000) },
                Function.P25 to { Radio.setP25StepSearch(true); Radio.searchP25Chosen(380_000_000, 381_000_000) },
            )) {
                start(f)
                fake.clear()
                search()
                pump(300)
                assert(fake.count("analogTune") > 0) { "$f: no step tuned" }
                assertEquals("$f looked at the spectrum", 0, fake.count("searchSpectrumBegin"))
                assertEquals(false, if (f == Function.TETRA) Radio.tetraSearchSpectrum.value else Radio.p25SearchSpectrum.value)
            }
        } finally {
            Radio.setTetraStepSearch(false)
            Radio.setP25StepSearch(false)
            Radio.setTetraFreq(392_500_000)
            Radio.setP25Freq(380_000_000)
            fake.answers.remove("sampleRate")
        }
    }

    /** During playback of a recording the TETRA and P25 spectrum searches go step by step and drop the list of an earlier one. */
    @Test fun tetraAndP25SearchDuringPlaybackGoStepByStep() {
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            start(Function.TETRA)
            set(Radio, "_playback", app.pocketspectra.data.Recording(java.io.File("PS_TETRA_392000000_1920000_392000000_20261215-120000.cu8")))
            set(Radio, "_tetraCarriers", listOf(FoundCarrier<TetraCell>(392_100_000, 392_100_000, 20f, CarrierState.IN_SYNC)))
            fake.clear()
            Radio.searchTetraSpectrum(392_000_000, 393_000_000)
            pump(300)
            assertEquals(0, fake.count("searchSpectrumBegin") + fake.count("setHwFrequency"))
            assert(fake.count("analogTune") > 0) { "TETRA: no step tuned" }
            assertEquals(false, Radio.tetraSearchSpectrum.value)
            assertEquals(emptyList<FoundCarrier<TetraCell>>(), Radio.tetraCarriers.value)
            set(Radio, "_playback", null)
            start(Function.P25)
            set(Radio, "_playback", app.pocketspectra.data.Recording(java.io.File("PS_P25_380000000_1920000_380000000_20261215-120000.cu8")))
            set(Radio, "_p25Carriers", listOf(FoundCarrier<P25Site>(380_100_000, 380_100_000, 20f, CarrierState.IN_SYNC)))
            fake.clear()
            Radio.searchP25Spectrum(380_000_000, 381_000_000)
            pump(300)
            assertEquals(0, fake.count("searchSpectrumBegin") + fake.count("setHwFrequency"))
            assert(fake.count("analogTune") > 0) { "P25: no step tuned" }
            assertEquals(false, Radio.p25SearchSpectrum.value)
            assertEquals(emptyList<FoundCarrier<P25Site>>(), Radio.p25Carriers.value)
        } finally {
            set(Radio, "_playback", null)
            Radio.setTetraFreq(392_500_000)
            Radio.setP25Freq(380_000_000)
            fake.answers.remove("sampleRate")
        }
    }

    /** Leaving TETRA or P25 while its spectrum search waits for a window: it neither retunes nor starts its decoder again. */
    @Test fun tetraAndP25SpectrumSearchStopWithTheFunction() {
        fake.answers["sampleRate"] = { 1_920_000 }
        try {
            for ((f, decoder) in listOf(Function.TETRA to "setTetraDecoder", Function.P25 to "setP25Decoder")) {
                start(f)
                if (f == Function.TETRA) Radio.searchTetraSpectrum(392_000_000, 393_000_000) else Radio.searchP25Spectrum(380_000_000, 381_000_000)
                pump(100)
                assert(fake.count("searchSpectrumBegin") > 0) { "$f: no window asked for" }
                start(Function.RADIO)
                fake.clear()
                pump(1_000)
                assertEquals("$f decoder started after leaving $f", 0, startsOf(decoder))
                assertEquals("retuned by the search after leaving $f", 0, fake.count("setHwFrequency") + fake.count("analogTune"))
                assertEquals(false, if (f == Function.TETRA) Radio.tetraSearching.value else Radio.p25Searching.value)
            }
        } finally { fake.answers.remove("sampleRate") }
    }

    /** «Stopp» during the TETRA or P25 spectrum search stays on the carrier at the frequency the list names it by. */
    @Test fun tetraAndP25SearchStopStaysOnTheListedFrequency() {
        try {
            start(Function.TETRA)
            // checked at its measured centre 600 Hz off the 6.25 kHz grid: named by the grid
            set(Radio, "_tetraFreq", 425_213_100L)
            set(Radio, "_tetraSearchSpectrum", true)
            set(Radio, "_tetraSearching", true)
            set(Radio, "_tetraSearchProgress", CarrierSearchProgress(1, 3, 425_213_100L))
            Radio.stopTetraSearch()
            assertEquals(425_212_500L, Radio.tetraFreq.value)
            assertEquals(false, Radio.tetraSearching.value)
            start(Function.P25)
            Radio.setP25Raster(12_500)
            // after its check: the frequency of its row
            set(Radio, "_p25Carriers", listOf(FoundCarrier<P25Site>(851_312_500, 851_311_800, 20f, CarrierState.CONTROL)))
            set(Radio, "_p25Freq", 851_311_800L)
            set(Radio, "_p25SearchSpectrum", true)
            set(Radio, "_p25Searching", true)
            set(Radio, "_p25SearchProgress", CarrierSearchProgress(2, 3))
            Radio.stopP25Search()
            assertEquals(851_312_500L, Radio.p25Freq.value)
            assertEquals(false, Radio.p25Searching.value)
        } finally {
            Radio.clearTetraCarriers()
            Radio.clearP25Carriers()
            Radio.setTetraFreq(392_500_000)
            Radio.setP25Freq(380_000_000)
        }
    }

    /** How often the engine was told to switch [decoder] on (a decoder switched on and off again counts). */
    private fun startsOf(decoder: String) = synchronized(fake.calls) { fake.calls.count { it.name == decoder && it.args[0] == true } }

    /** «Suchen» on a cell goes on with the raster step after it; anywhere else the search starts at the range's start. */
    @Test fun searchAfterAFindGoesOnWithTheNextStep() {
        val from = 380_000_000L
        val to = 381_000_000L
        assertEquals(from, Radio.searchStartHz(380_500_000, onCell = false, 12_500, from, to))
        assertEquals(380_512_500L, Radio.searchStartHz(380_500_000, onCell = true, 12_500, from, to))
        assertEquals("tuned beside the raster: the next step of the range's raster", 380_512_500L, Radio.searchStartHz(380_500_900, onCell = true, 12_500, from, to))
        assertEquals("on the last step: round again", from, Radio.searchStartHz(to, onCell = true, 12_500, from, to))
        assertEquals("a cell outside the range", from, Radio.searchStartHz(390_000_000, onCell = true, 12_500, from, to))

        // through Radio: the receiver stands on a Tetrapol cell, the search does not tune that carrier first
        fake.answers["tetrapolPoll"] = { tetrapolRecord(cell = true, locked = true, sysinfos = 2, errHz = 0) }
        try {
            Radio.setTetrapolRaster(12_500)
            Radio.setTetrapolFreq(380_500_000)
            start(Function.TETRAPOL)
            val end = System.currentTimeMillis() + 3_000
            while (!Radio.tetrapol.cell.value.valid && System.currentTimeMillis() < end) pump(20)
            assertEquals(true, Radio.tetrapol.cell.value.valid)
            fake.answers["tetrapolPoll"] = { tetrapolRecord(cell = false, locked = false, sysinfos = 0, errHz = 0) }
            fake.clear()
            Radio.searchTetrapol(from, to)
            pump(200)
            val tuned = synchronized(fake.calls) { fake.calls.filter { it.name == "analogTune" }.map { it.args[0] } }
            assertEquals("first carrier of the search", 380_512_500L, tuned.first())
            Radio.setTetrapolFreq(380_000_000)
        } finally { fake.answers.remove("tetrapolPoll") }
    }

    /**
     * «Stopp» during the Tetrapol spectrum search stays on the carrier at the frequency the list
     * names it by, not at the measured centre the search checks it on.
     */
    @Test fun tetrapolSearchStopStaysOnTheListedFrequency() {
        start(Function.TETRAPOL)
        Radio.setTetrapolRaster(12_500)
        fun searchingOn(hz: Long, checking: Long?) {
            set(Radio, "_tetrapolFreq", hz)
            set(Radio, "_tetrapolSearchSpectrum", true)
            set(Radio, "_tetrapolSearching", true)
            set(Radio, "_tetrapolSearchProgress", CarrierSearchProgress(1, 3, checking))
        }
        try {
            // stopped while a carrier is checked: its raster position
            searchingOn(380_012_900, 380_012_900)
            Radio.stopTetrapolSearch()
            assertEquals(380_012_500L, Radio.tetrapolFreq.value)
            assertEquals(false, Radio.tetrapolSearching.value)
            // stopped after its check: the frequency of its row (here corrected by the decoder's offset)
            set(Radio, "_tetrapolCarriers", listOf(FoundCarrier<TetrapolCell>(380_025_000, 380_024_100, 20f, CarrierState.IN_SYNC)))
            searchingOn(380_024_100, null)
            Radio.stopTetrapolSearch()
            assertEquals(380_025_000L, Radio.tetrapolFreq.value)
            // stopped before the first check: the frequency set before stays as it is
            searchingOn(380_033_300, null)
            Radio.stopTetrapolSearch()
            assertEquals(380_033_300L, Radio.tetrapolFreq.value)
        } finally {
            Radio.clearTetrapolCarriers()
            Radio.setTetrapolFreq(380_000_000)
        }
    }

    /** "Next station" (headset, steering wheel) during the DAB+ channel scan does not end it; a station started by hand does, and the screen shows the scan as over. */
    @Test fun nextStationDuringADabScanLeavesItRunning() {
        val st = app.pocketspectra.data.DabStation(0xD3A2, "SWR3", "SWR BW S", "8D", 128)
        val before = Radio.dab.value
        set(Radio, "_dab", before.copy(stations = listOf(st), favorites = emptySet(), scanning = false, current = null))
        try {
            Radio.dabScan()
            val end = System.currentTimeMillis() + 3_000
            while (!Radio.dab.value.scanning && System.currentTimeMillis() < end) pump(20)
            assertEquals(true, Radio.dab.value.scanning)
            Radio.skipStation(1)
            pump(300)
            assertEquals("scan ended by the key", true, Radio.dab.value.scanning)
            assertEquals(null, Radio.dab.value.current)
            Radio.dabPlay(st)
            pump(300)
            assertEquals("shown as scanning after the scan was cancelled", false, Radio.dab.value.scanning)
            assertEquals(st, Radio.dab.value.current)
        } finally {
            Radio.stop(); idle()
            set(Radio, "_dab", before.copy(scanning = false, current = null))
        }
    }

    private val recoverJob get() = Radio::class.java.getDeclaredField("recoverJob").apply { isAccessible = true }.get(Radio) as kotlinx.coroutines.Job?

    /** A reconnect (here: the stream stalled) with [resume] running, up to where the stick is waited for; then the stick is back. */
    private fun reconnect(resume: Function, beforeOpen: () -> Unit = {}) {
        Radio::class.java.getDeclaredMethod("recover", String::class.java, Function::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(Radio, "Test", resume, false)
        val end = System.currentTimeMillis() + 5_000
        while (Radio.function.value != Function.IDLE && System.currentTimeMillis() < end) pump(20)
        assertEquals(Function.IDLE, Radio.function.value)
        recoverJob?.let { j -> j.cancel(); val until = System.currentTimeMillis() + 5_000; while (!j.isCompleted && System.currentTimeMillis() < until) pump(20) }
        beforeOpen()
        stickOpened()
    }

    /** A DAB+ channel scan interrupted by a reconnect starts again when the stick is back. */
    @Test fun dabScanStartsAgainAfterAReconnect() {
        val before = Radio.dab.value
        set(Radio, "_dab", before.copy(scanning = false, current = null))
        try {
            Radio.dabScan()
            val end = System.currentTimeMillis() + 3_000
            while (!Radio.dab.value.scanning && System.currentTimeMillis() < end) pump(20)
            assertEquals(true, Radio.dab.value.scanning)
            reconnect(Function.DAB)
            assertEquals(Function.DAB, Radio.function.value)
            val again = System.currentTimeMillis() + 3_000
            while (!Radio.dab.value.scanning && System.currentTimeMillis() < again) pump(20)
            assertEquals("scan not resumed", true, Radio.dab.value.scanning)
        } finally {
            Radio.stop(); idle()
            set(Radio, "_dab", before.copy(scanning = false, current = null))
        }
    }

    /** A reconnect after which nothing is resumed lets the audio focus go (it was kept for what would come back). */
    @Test fun reconnectWithoutResumeLetsTheFocusGo() {
        Radio.setDemod(Demod.NFM)
        start(Function.RADIO)
        assertEquals(true, holdsFocus())
        // the start asked for is too old by the time the stick is back
        reconnect(Function.RADIO) { Radio::class.java.getDeclaredField("pendingSince").apply { isAccessible = true }.setLong(Radio, 0L) }
        assertEquals(Function.IDLE, Radio.function.value)
        assertEquals("audio focus still held", false, holdsFocus())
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
        assertEquals("D-STAR speaks", true, holdsFocus())
        Radio.setVoiceMode(VoiceMode.YSF)
        assertEquals("YSF speaks", true, holdsFocus())
        Radio.setVoiceMode(VoiceMode.P25)
        assertEquals("P25 speaks", true, holdsFocus())
        assertEquals("the P25 voice decoder", 3, fake.last("setSignallingDecoder"))
        Radio.setVoiceMode(VoiceMode.TETRA)
        assertEquals("TETRA speaks", true, holdsFocus())
        assertEquals("the TETRA voice decoder", 4, fake.last("setSignallingDecoder"))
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
     * D-12/D-13: NXDN (also from a stored NXDN48 or NXDN96) runs both rates in the engine's automatic
     * choice and only them (DMR, dPMR and the single NXDN decoder off), with 12.5 kHz while it
     * searches; the rate found sets the mode, its channel filter and the scan raster; switching to
     * DMR runs DMR alone again.
     */
    /** What the engine's automatic choice reports from now on (its poll answers the same, so it does not undo it). */
    private fun foundNow(mode: VoiceMode?, sys: VoiceSystem? = null, fm: Boolean = false) {
        fake.answers["voiceAutoPoll"] = { floatArrayOf((mode?.ordinal ?: -1) + 1f, (sys?.ordinal ?: -1) + 1f, 0f, -1f, if (fm) 1f else 0f) }
        Radio.voice.found(VoiceFound(mode, sys, fm = fm))
        // the runner's poll (every 200 ms, on its own thread) may have read the old answer just before and
        // apply it after this: once it has, the same report again puts the new one back
        Thread.sleep(250)
        Radio.voice.found(VoiceFound(mode, sys, fm = fm))
    }

    @Test fun nxdnModesStartTheirDecoder() {
        val before = Radio.voiceMode.value
        try {
            for ((m, filter) in listOf(VoiceMode.NXDN48 to 8_000, VoiceMode.NXDN96 to 12_500)) {
                Radio.setVoiceMode(m)
                assertEquals(VoiceChoice.NXDN, Radio.voiceChoice.value)
                start(Function.DIGIVOICE)
                assertEquals(1 shl VoiceMode.NXDN48.ordinal or (1 shl VoiceMode.NXDN96.ordinal), fake.last("setVoiceAuto"))
                assertEquals(0, fake.last("setNxdnDecoder"))
                assertEquals(false, fake.last("setDmrDecoder"))
                assertEquals(false, fake.last("setDpmrDecoder"))
                fun lastFilter() = synchronized(fake.calls) { fake.calls.last { it.name == "setDemod" } }.args[1]
                assertEquals(12_500, lastFilter())
                assertEquals("NXDN speaks", true, holdsFocus())
                foundNow(m)
                assertEquals(m, Radio.voiceMode.value)
                assertEquals(filter, lastFilter())
                assertEquals(m.label, Radio.voiceTitle())
                val bands = Radio.voiceBands()
                org.junit.Assert.assertTrue(bands.any { it.name == "70 cm" })
                org.junit.Assert.assertTrue("${m.label}: ${bands.map { it.raster }}", bands.all { it.raster == m.raster })
                Radio.stop(); idle()
                assertEquals(0, fake.last("setVoiceAuto"))
                fake.answers.remove("voiceAutoPoll")
            }
            Radio.setVoiceMode(VoiceMode.DMR)
            start(Function.DIGIVOICE)
            assertEquals(0, fake.last("setVoiceAuto"))
            assertEquals(0, fake.last("setNxdnDecoder"))
            assertEquals(true, fake.last("setDmrDecoder"))
            Radio.stop(); idle()
        } finally { Radio.setVoiceMode(before) }
    }

    /**
     * D-13/D-14/D-15: Auto runs every voice mode, the network recognition and the FM fallback, searches
     * with 12.5 kHz, takes the filter and the title of what it found ("Auto · D-STAR"), shows a
     * recognised system by its type, analogue FM with the tone heard (without setting the filter
     * again), and plays sound (a mode it finds may speak); the stored choice is AUTO.
     */
    @Test fun autoRunsAllModesAndFollowsWhatItFound() {
        val before = Radio.voiceMode.value
        try {
            Radio.setVoiceChoice(VoiceChoice.AUTO)
            assertEquals("AUTO", Radio.prefs.voiceMode)
            start(Function.DIGIVOICE)
            assertEquals(0x7FF, fake.last("setVoiceAuto"))  // every mode, TETRA/Tetrapol/P25, FM
            assertEquals(false, fake.last("setDmrDecoder"))
            assertEquals(0, fake.last("setSignallingDecoder"))
            fun lastFilter() = synchronized(fake.calls) { fake.calls.last { it.name == "setDemod" } }.args[1]
            assertEquals(12_500, lastFilter())
            assertEquals(true, Radio.playsSound.value)
            assertEquals("Auto", Radio.voiceTitle())
            foundNow(VoiceMode.DSTAR)
            assertEquals(VoiceMode.DSTAR, Radio.voiceMode.value)
            assertEquals(8_000, lastFilter())
            assertEquals("Auto · D-STAR", Radio.voiceTitle())
            foundNow(null)
            assertEquals(12_500, lastFilter())
            Radio.setVoiceFreq(438_100_000)
            foundNow(null, VoiceSystem.TETRA)
            assertEquals("Auto · TETRA · Amateurfunk-Band", Radio.voiceTitle())
            // D-15: analogue FM only: the title says so, the CTCSS tone heard is shown, and the filter is
            // not set again (that would start the receiver's signal detector afresh and end FM)
            foundNow(null)
            fun demods() = synchronized(fake.calls) { fake.calls.count { it.name == "setDemod" } }
            val demodsBefore = demods()
            fake.answers["toneHeard"] = { intArrayOf(8, 0) }
            foundNow(null, fm = true)
            assertEquals("Auto · FM (analog)", Radio.voiceTitle())
            assertEquals("FM starting sets no filter", demodsBefore, demods())
            waitFor(3_000) { Radio.toneHeard.value == ToneHeard(8, 0) }
            assertEquals(ToneHeard(8, 0), Radio.toneHeard.value)
            foundNow(VoiceMode.DMR)
            assertEquals("Auto · DMR", Radio.voiceTitle())
            Radio.stop(); idle()
            assertEquals(0, fake.last("setVoiceAuto"))
        } finally { fake.answers.remove("voiceAutoPoll"); fake.answers.remove("toneHeard"); Radio.setVoiceMode(before) }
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
        for (m in VoiceMode.entries) {  // every mode speaks, D-STAR and YSF too
            Radio.setVoiceMode(m)
            assertEquals(m.label, true, Radio.playsSound.value)
        }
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

    /**
     * One failing poll round (a decoder throws) does not end the loop of [f]: [poll] is asked again.
     * Waits for that second round, not for a fixed time. [running] checks what the start set,
     * [left] what leaving for the radio sets back.
     */
    private fun pollSurvivesAFailingRound(f: Function, poll: String, running: () -> Unit = {}, left: (() -> Unit)? = null) {
        var thrown = false
        fake.answers[poll] = { if (!thrown) { thrown = true; throw IllegalStateException("bad record") }; ByteArray(0) }
        try {
            start(f)
            running()
            waitFor(3_000) { fake.count(poll) >= 2 }
            assertEquals("$f: polled again after the failed round", true, fake.count(poll) >= 2)
            if (left != null) { start(Function.RADIO); left() }
        } finally { fake.answers.remove(poll) }
    }

    /** No more rounds of [poll] once the function was left. */
    private fun pollingEnded(poll: String) {
        val n = fake.count(poll)
        pump(1_300)
        assertEquals(n, fake.count(poll))
    }

    /** The decoders with a poll loop of their own and nothing else to check: TETRA and the Tetrapol and P25 network displays. */
    @Test fun failingPollRoundDoesNotEndTheLoop() {
        for ((f, poll) in listOf(Function.TETRA to "tetraPoll", Function.TETRAPOL to "tetrapolPoll", Function.P25 to "p25Poll")) {
            pollSurvivesAFailingRound(f, poll)
            Radio.stop(); idle()
        }
    }

    /** The same for the MPT1327 control channel display and the HDLC 4800 recogniser; leaving them stops the decoder. */
    @Test fun failingPollRoundOfTheMutedRecognisers() {
        for ((f, poll, decoder) in listOf(Triple(Function.MPT1327, "mpt1327Poll", "setMpt1327Decoder"), Triple(Function.HDLC4800, "hdlc4800Poll", "setHdlc4800Decoder"))) {
            pollSurvivesAFailingRound(f, poll, running = {
                assertEquals("$f", true, fake.last(decoder))
                assertEquals("$f", true, fake.last("setAudioMuted"))
            }, left = {
                assertEquals("$f", false, fake.last(decoder))
                assertEquals("$f", false, fake.last("setAudioMuted"))
            })
            Radio.stop(); idle()
        }
    }

    /** Wireless M-Bus: its own engine mode at 868.7 MHz (the channel 250 kHz above); a failing poll round does not end the loop; leaving it stops polling. */
    @Test fun wmbusRunsInItsOwnModeAndKeepsPolling() = pollSurvivesAFailingRound(Function.WMBUS, "wmbusPoll", running = {
        assertEquals(NativeSdr.MODE_WMBUS, fake.last("setMode"))
        assertEquals(868_700_000L, fake.last("setHwFrequency"))
    }, left = { pollingEnded("wmbusPoll") })

    /**
     * Wireless M-Bus is never recorded raw: a recording would hold every meter's identity. The
     * start is refused without touching the engine, and a raw recording of the function before is
     * stopped when Wireless M-Bus starts.
     */
    @Test fun wmbusIsNeverRecordedRaw() {
        fake.answers["recordIq"] = { true }
        try {
            start(Function.RADIO)
            assertEquals(true, Radio.startRawRecording())
            assertNotEquals(null, Radio.rec.value.raw)
            start(Function.WMBUS)
            assertEquals(null, Radio.rec.value.raw)
            assertEquals("the recording of the radio was ended", null, fake.last("recordIq"))
            val before = fake.count("recordIq")
            assertEquals(false, Radio.rawRecordingAllowed())
            assertEquals(false, Radio.startRawRecording())
            assertEquals(null, Radio.rec.value.raw)
            assertEquals("no recording asked of the engine", before, fake.count("recordIq"))
            start(Function.RADIO)
            assertEquals(true, Radio.rawRecordingAllowed())
        } finally {
            fake.answers.remove("recordIq")
            Radio.stopRecordings()
        }
    }

    /**
     * DECT band occupancy: only with a HackRF (an RTL stick cannot reach 1.9 GHz: nothing starts);
     * its own engine mode; the five windows tuned in turn, the counters read after each; energy
     * only: no raw or sound recording and no decoder is switched on while it runs, a raw
     * recording of the function before is ended, and none can be started; leaving it stops.
     */
    @Test fun dectHopsOverTheBandAndRecordsNothing() {
        fake.answers["recordIq"] = { true }
        try {
            Radio.startDect(); idle()
            assertEquals("an RTL stick: no DECT", Function.IDLE, Radio.function.value)
            assertEquals(null, fake.last("setMode"))
            start(Function.RADIO)
            assertEquals(true, Radio.startRawRecording())
            fake.clear()
            start(Function.DECT)
            assertEquals(null, Radio.rec.value.raw)
            assertEquals("the recording of the radio was ended", null, fake.last("recordIq"))
            assertEquals(NativeSdr.MODE_DECT, fake.last("setMode"))
            pump(2 * 5 * DectRunner.DWELL_MS + 200)
            val tuned = synchronized(fake.calls) { fake.calls.filter { it.name == "setHwFrequency" }.map { it.args.first() as Long } }
            val windows = (0 until DectRunner.WINDOWS).map { DectRunner.windowHz(it) }
            assertEquals("the windows in turn", windows + windows, tuned.take(10))
            assert(fake.count("dectPoll") >= 9) { "polls: ${fake.count("dectPoll")}" }
            assertEquals(false, Radio.rawRecordingAllowed())
            assertEquals(false, Radio.startRawRecording())
            synchronized(fake.calls) {
                val bad = fake.calls.filter { c ->
                    // a recording started (a stop has no path: the radio's recording ending is that)
                    ((c.name == "recordIq" || c.name == "recordAudio") && c.args.firstOrNull() != null) ||
                        (c.name.endsWith("Decoder") && c.args.firstOrNull() != false && c.args.firstOrNull() != 0)
                }
                assertEquals("no recording, no decoder: $bad", emptyList<Any>(), bad)
            }
            Radio.stop(); idle()
            val n = fake.count("dectPoll")
            pump(2 * DectRunner.DWELL_MS)
            assertEquals(n, fake.count("dectPoll"))
        } finally {
            fake.answers.remove("recordIq")
            Radio.stopRecordings()
        }
    }

    /** DVB-S/S2: the stick goes to the intermediate frequency, below the signal; another oscillator leaves the stick where it is; the last programme's choice is forgotten. */
    @Test fun dvbsTunesBehindTheConverter() {
        fake.answers["dvbsPoll"] = { _ -> "2\u001f2\u001fQPSK 4/5\u001f0\u001f1\u001f0\u001f20\u001f1500000\u001f284000\u001f1.5\u001f9.25\u001f4.57\u001f0\u001f3.2\u001f120\u001f1\u001f3\u001f4000\u001f0\u001f1\u001f-1\u001f2300000".toByteArray() }
        fake.answers["tsPoll"] = { _ -> "4000\u001f0\u001f0\u001f2300000\u001f1\u001f\u001fH.264\u001f1280\u001f720\u001f1\u001f1\u001f25.0\u001fAAC\u001f48000\u001f2\u001f0\u001e1\u001fQO-100 Bake\u001fAMSAT\u001f0\u001fH.264\u001fAAC".toByteArray() }
        try {
            set(Radio, "_device", DeviceState.Connected("R820T", listOf(0, 100)))
            Radio.setDvbs(DvbsSettings())
            start(Function.DVBS)
            assertEquals(NativeSdr.MODE_DVBS, fake.last("setMode"))
            assertEquals("10491.5 MHz behind 9750 MHz, the signal 386 kHz above the centre", 741_114_000L, fake.last("setHwFrequency"))
            assertEquals(listOf(2_400_000, 0, 386_000, 250_000), fake.calls.last { it.name == "dvbsConfig" }.args.toList())
            waitFor(3_000) { Radio.dvbs.stats.value.locked && Radio.ts.info.value.current != null }
            assertEquals("QPSK 4/5", Radio.dvbs.stats.value.mode)
            assertEquals("QO-100 Bake", Radio.ts.info.value.current!!.name)
            Radio.setDvbs(app.pocketspectra.ui.withLo(Radio.dvbsSettings.value, 10_000_000_000L)); idle()
            assertEquals(10_741_500_000L, Radio.dvbsSettings.value.freq)
            assertEquals(741_114_000L, fake.last("setHwFrequency"))
            Radio.setDvbs(DvbsSettings(freq = 10_489_000_000L, loHz = 11_200_000_000L, symbolRate = 5)); idle()
            assertEquals("an oscillator above the signal", 711_000_000L - 64_000L, fake.last("setHwFrequency"))
            assertEquals(DvbsSettings.MIN_RATE, Radio.dvbsSettings.value.symbolRate)
            Radio.stop(); idle()
            val n = fake.count("dvbsPoll") + fake.count("tsPoll"); pump(900)
            assertEquals(n, fake.count("dvbsPoll") + fake.count("tsPoll"))
        } finally {
            listOf("dvbsPoll", "tsPoll").forEach { fake.answers.remove(it) }
            Radio.setDvbs(DvbsSettings())
        }
    }

    /** DVB-T: wide channels only with a HackRF, narrow ones beside the stick's centre; a width the stick cannot do ends the reception. */
    @Test fun dvbtFollowsTheChannelsWidth() {
        fake.answers["dvbtPoll"] = { _ -> "3\u001f8192\u001f8\u001f6\u001f0\u001f1\u001f0\u001f4711\u001f24.6\u001f-1250\u001f3.5\u001f0.0\u001f12000\u001f3\u001f99\u001f0".toByteArray() }
        try {
            set(Radio, "_device", DeviceState.Connected("HackRF One", listOf(0, 100), hackRf = true))
            Radio.setDvbt(DvbtSettings(DvbtSettings.channelHz(36)))
            Radio.startDvbt(); idle()
            assertEquals(NativeSdr.MODE_DVBT, fake.last("setMode"))
            assertEquals(594_000_000L, fake.last("setHwFrequency"))
            assertEquals(listOf(10_000_000, 8_000_000, 0, false), fake.calls.last { it.name == "dvbtConfig" }.args.toList())
            waitFor(3_000) { Radio.dvbt.stats.value.locked }
            assertEquals("64QAM 2/3", Radio.dvbt.stats.value.mode)
            assertEquals(4711, Radio.dvbt.stats.value.cell)
            Radio.setDvbt(Radio.dvbtSettings.value.copy(freq = 436_000_000L, widthHz = 333_000)); idle()
            assertEquals(436_000_000L - 229_000L, fake.last("setHwFrequency"))
            assertEquals(listOf(2_400_000, 333_000, 229_000, false), fake.calls.last { it.name == "dvbtConfig" }.args.toList())
            set(Radio, "_device", DeviceState.Connected("R820T", listOf(0, 100)))
            Radio.setDvbt(Radio.dvbtSettings.value.copy(widthHz = 8_000_000)); idle()
            assertEquals("8 MHz with an RTL stick", Function.IDLE, Radio.function.value)
            Radio.startDvbt(); idle()
            assertEquals(Function.IDLE, Radio.function.value)
            val n = fake.count("dvbtPoll") + fake.count("tsPoll"); pump(900)
            assertEquals(n, fake.count("dvbtPoll") + fake.count("tsPoll"))
        } finally {
            fake.answers.remove("dvbtPoll")
            Radio.setDvbt(DvbtSettings())
        }
    }

    /** DVB-T2: wide channels only with a HackRF, T2-Lite with every stick; the chosen stream holds until another channel is set. */
    @Test fun dvbt2FollowsWidthAndStream() {
        fake.answers["dvbt2Poll"] = { _ -> "3\u001f32768\u001f1/16\u001f2\u001f1\u001f0\u001f0\u001f4711\u001f12290\u001f1\u001f21.4\u001f-1250\u001f3.5\u001f0.0\u001f6.0\u001f12000\u001f3\u001f99\u001f0\u001f22400000\u001f0\u001f0:1:64-QAM:2/3:1:1:0:0:90;1:1:QPSK:1/2:1:1:0:0:9".toByteArray() }
        try {
            set(Radio, "_device", DeviceState.Connected("HackRF One", listOf(0, 100), hackRf = true))
            Radio.setDvbt2(Dvbt2Settings(DvbtSettings.channelHz(36)))
            Radio.startDvbt2(); idle()
            assertEquals(NativeSdr.MODE_DVBT2, fake.last("setMode"))
            assertEquals(594_000_000L, fake.last("setHwFrequency"))
            assertEquals(listOf(10_000_000, 8_000_000, 0, -1), fake.calls.last { it.name == "dvbt2Config" }.args.toList())
            waitFor(3_000) { Radio.dvbt2.stats.value.locked }
            assertEquals("64QAM 2/3", Radio.dvbt2.stats.value.mode)
            Radio.setDvbt2(Radio.dvbt2Settings.value.copy(plp = 1)); idle()
            assertEquals(listOf(10_000_000, 8_000_000, 0, 1), fake.calls.last { it.name == "dvbt2Config" }.args.toList())
            Radio.setDvbt2(Radio.dvbt2Settings.value.copy(freq = 436_000_000L, widthHz = 1_700_000)); idle()
            assertEquals("another channel: its first stream", listOf(2_400_000, 1_700_000, 0, -1), fake.calls.last { it.name == "dvbt2Config" }.args.toList())
            set(Radio, "_device", DeviceState.Connected("R820T", listOf(0, 100)))
            Radio.setDvbt2(Radio.dvbt2Settings.value.copy(widthHz = 8_000_000)); idle()
            assertEquals("8 MHz with an RTL stick", Function.IDLE, Radio.function.value)
            Radio.startDvbt2(); idle()
            assertEquals(Function.IDLE, Radio.function.value)
            val n = fake.count("dvbt2Poll") + fake.count("tsPoll"); pump(900)
            assertEquals(n, fake.count("dvbt2Poll") + fake.count("tsPoll"))
        } finally {
            fake.answers.remove("dvbt2Poll")
            Radio.setDvbt2(Dvbt2Settings())
        }
    }

    /** Television: FM on the signal itself, AM with the vision carrier low in the band; an RTL stick is always tuned for AM; above its range only a HackRF. */
    @Test fun televisionTunesForItsModulation() {
        fake.answers["tvStatus"] = { intArrayOf(625, 1, 1, 1, 0, 314, 9, 5_500_000, 0, 1) }
        try {
            set(Radio, "_device", DeviceState.Connected("HackRF One", listOf(0, 100), hackRf = true))
            Radio.setTv(app.pocketspectra.sdr.TvSettings(5_665_000_000L))
            start(Function.TV)
            assertEquals(NativeSdr.MODE_TV, fake.last("setMode"))
            assertEquals(5_665_000_000L, fake.last("setHwFrequency"))
            waitFor(3_000) { Radio.tv.stats.value.picture }
            assertEquals(app.pocketspectra.sdr.TvColour.PAL, Radio.tv.stats.value.colour)
            assertEquals(31.4f, Radio.tv.stats.value.snrDb, 0.01f)
            Radio.setTv(Radio.tvSettings.value.copy(freq = 1_279_000_000L, fm = false)); idle()
            assertEquals(listOf(false, true), fake.calls.last { it.name == "tvConfig" }.args.toList())
            assertEquals("the vision carrier 2.25 MHz below the centre", 1_281_250_000L, fake.last("setHwFrequency"))
            Radio.stop(); idle()
            val n = fake.count("tvStatus"); pump(600)
            assertEquals(n, fake.count("tvStatus"))
            set(Radio, "_device", DeviceState.Connected("R820T", listOf(0, 100)))
            Radio.setTv(Radio.tvSettings.value.copy(freq = 471_250_000L, fm = true))
            start(Function.TV)
            assertEquals("RTL stick: AM whatever is set", 471_950_000L, fake.last("setHwFrequency"))
        } finally {
            fake.answers.remove("tvStatus")
            Radio.setTv(app.pocketspectra.sdr.TvSettings(1_280_000_000L))
        }
    }

    /** Iridium: its own engine mode at 1625.5 MHz; a failing poll round does not end the loop; leaving it stops polling. */
    @Test fun iridiumRunsInItsOwnModeAndKeepsPolling() = pollSurvivesAFailingRound(Function.IRIDIUM, "iridiumPoll", running = {
        assertEquals(NativeSdr.MODE_IRIDIUM, fake.last("setMode"))
        assertEquals(1_625_500_000L, fake.last("setHwFrequency"))
    }, left = { pollingEnded("iridiumPoll") })

    /**
     * LoRa: its own engine mode around the band's centre with every setting of the band at once; a
     * channel added while it runs brings its own setting, another band retunes, the same config does not.
     */
    @Test fun loraRunsInItsOwnModeAndKeepsPolling() {
        val before = Radio.loraConfig.value
        try {
            Radio.setLora(app.pocketspectra.mesh.LoraConfig())
            pollSurvivesAFailingRound(Function.LORA, "loraPoll", running = {
                assertEquals(NativeSdr.MODE_LORA, fake.last("setMode"))
                assertEquals(869_200_000L, fake.last("setHwFrequency"))
                val plan = fake.last("loraConfig") as String
                assertTrue("Meshtastic LongFast", "869525000,250000,11" in plan.split(";"))
                assertTrue("MeshCore", "869618000,62500,8" in plan.split(";"))
                val c = Radio.loraConfig.value
                val n = fake.count("loraConfig")
                val key = app.pocketspectra.mesh.Bytes(ByteArray(16))
                Radio.setLora(c.copy(channels = listOf(app.pocketspectra.mesh.MeshChannel(app.pocketspectra.mesh.MeshNet.MESHTASTIC, "Verein", key))))
                assertEquals("a key alone changes nothing at the receiver", n, fake.count("loraConfig"))
                val own = app.pocketspectra.mesh.LoraSetting(868_500_000, 125_000, 9)
                Radio.setLora(c.copy(channels = listOf(app.pocketspectra.mesh.MeshChannel(app.pocketspectra.mesh.MeshNet.MESHTASTIC, "Verein", key, own))))
                assertTrue("868500000,125000,9" in (fake.last("loraConfig") as String).split(";"))
                Radio.setLora(c.copy(window = app.pocketspectra.mesh.LoraWindow.EU433))
                assertEquals(433_250_000L, fake.last("setHwFrequency"))
            }, left = { pollingEnded("loraPoll") })
        } finally { Radio.setLora(before) }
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

    /** #97: the reconnect resets the USB stick only after a failed reopen or right after a recent reconnect, and not endlessly. */
    @Test fun usbResetLadder() {
        assertEquals(false, Radio.usbResetDue(initial = true, resetFirst = true, attempt = 5, resets = 0))
        assertEquals(false, Radio.usbResetDue(initial = false, resetFirst = false, attempt = 1, resets = 0))  // plain reopen first
        assertEquals(true, Radio.usbResetDue(initial = false, resetFirst = false, attempt = 2, resets = 0))
        assertEquals(true, Radio.usbResetDue(initial = false, resetFirst = true, attempt = 1, resets = 0))  // failed again soon
        assertEquals(false, Radio.usbResetDue(initial = false, resetFirst = false, attempt = 9, resets = Radio.MAX_USB_RESETS))
    }

    /**
     * The attempts of one reconnect as the loop in Radio.recover makes them, for a stick that never
     * opens: "R" a USB reset, "O" an open. A reset that worked goes round again without an open, a
     * failed one falls through to the open of the same attempt.
     */
    private fun usbAttempts(resetFirst: Boolean, resetWorks: Boolean, attempts: Int = 12): String {
        var first = resetFirst
        var resets = 0
        var afterReset = false
        val order = StringBuilder()
        for (attempt in 1..attempts) {
            if (Radio.usbResetDue(initial = false, resetFirst = first, attempt = attempt, resets = resets, afterReset = afterReset)) {
                first = false
                resets++
                order.append('R')
                if (resetWorks) { afterReset = true; continue }
            }
            afterReset = false
            order.append('O')
        }
        return order.toString()
    }

    /** After a USB reset that worked the stick is opened; it is reset again only when that open failed. */
    @Test fun usbResetThenOpen() {
        assertEquals("ORORORO", usbAttempts(resetFirst = false, resetWorks = true, attempts = 7))
        assertEquals("ROROROO", usbAttempts(resetFirst = true, resetWorks = true, attempts = 7))
        for (first in listOf(false, true)) for (works in listOf(false, true)) {
            val order = usbAttempts(first, works)
            assertFalse("two resets without an open between them: $order", "RR" in order)
        }
        // right after a reset that worked, nothing asks for another one, not even a recent reconnect
        assertEquals(false, Radio.usbResetDue(initial = false, resetFirst = true, attempt = 3, resets = 1, afterReset = true))
    }

    /** However the resets go, one reconnect resets the stick at most [Radio.MAX_USB_RESETS] times. */
    @Test fun usbResetLimitHolds() {
        for (first in listOf(false, true)) for (works in listOf(false, true)) {
            val order = usbAttempts(first, works, attempts = 40)
            assertEquals(order, Radio.MAX_USB_RESETS, order.count { it == 'R' })
            assertTrue(order, order.endsWith("O".repeat(20)))
        }
    }
}

/**
 * Stands in for the native engine ([Engine.impl]) on the JVM: records every call with its
 * arguments (in the order the calls return) and answers with zeros (arrays of eight zeros, empty byte arrays and strings).
 * [last] gives the value the engine was last set to, e.g. last("setAudioMuted").
 */
class FakeEngine {
    data class Call(val name: String, val args: List<Any?>)

    // read by the test while the app's threads still add: iterating must work on a snapshot
    val calls = java.util.concurrent.CopyOnWriteArrayList<Call>()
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
}
