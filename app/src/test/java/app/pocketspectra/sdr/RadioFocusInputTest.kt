// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * "Fokus" and the stick's input rate, against the fake engine: wherever a function sits on one
 * channel it takes the narrow input (240 kS/s, 1/8 of the USB data), and the full one (1.92 MS/s)
 * while it looks at the band: digital voice, TETRA, Tetrapol and P25 during their searches, the
 * pager on several channels, the sonde search. The decoders of one channel (MPT1327, HDLC 4800,
 * VDL2, APRS, sondes, SSTV, fax, RTTY, PSK31, Olivia, Hell, MFSK, DominoEX, MT63, NAVTEX, FT8) take the narrow input in Fokus. The radio itself is
 * in RadioFunctionTest.focusNarrowsInputAndTunerFilter.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RadioFocusInputTest {
    private val fake = FakeEngine()
    private var engineBefore: EngineApi? = null

    /** What the engine was told last: the narrow input or the full one. */
    @Volatile private var rate = NativeSdr.RATE_ANALOG

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun pump(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { idle(); Thread.sleep(10) }
    }

    private fun set(owner: Any, name: String, value: Any?) {
        val f = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(owner) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
    }

    @Before fun setUp() {
        engineBefore = Engine.impl
        Engine.impl = fake.api
        if (!ready) { Radio.init(ApplicationProvider.getApplicationContext()); ready = true }
        set(Radio, "_device", DeviceState.Connected("fake", listOf(0, 100)))
        rate = NativeSdr.RATE_ANALOG
        fake.answers["setAnalogNarrow"] = { a -> rate = if (a[0] == true) NativeSdr.RATE_NARROW else NativeSdr.RATE_ANALOG; null }
        fake.answers["sampleRate"] = { rate }
        Radio.setFocus(false)
    }

    @After fun tearDown() {
        Radio.stop(); idle()
        Radio.setFocus(false)
        engineBefore?.let { Engine.impl = it }
    }

    /** The input the engine has and the screen was told ([shown]: the rate its spectrum reads). */
    private fun expect(what: String, wantNarrow: Boolean, shown: () -> Int = { Radio.analog.value.sampleRate }) {
        val want = if (wantNarrow) NativeSdr.RATE_NARROW else NativeSdr.RATE_ANALOG
        assertEquals(what, want, rate)
        assertEquals("$what: rate on the screen", want, shown())
    }

    /**
     * Digital voice: a fixed channel takes the narrow input with and without Fokus (one channel
     * is all it needs), the channel search the full one, and the channel it ends on the narrow
     * one again.
     */
    @Test fun digitalVoiceIsNarrowOnAChannelAndWideWhileSearching() {
        for (focus in listOf(false, true)) {
            Radio.setFocus(focus)
            for (mode in listOf(VoiceMode.DMR, VoiceMode.DPMR, VoiceMode.NXDN48, VoiceMode.M17, VoiceMode.DSTAR, VoiceMode.YSF, VoiceMode.P25, VoiceMode.TETRA)) {
                Radio.setVoiceMode(mode)
                Radio.startDigitalVoice(); idle()
                assertEquals(Function.DIGIVOICE, Radio.function.value)
                expect("$mode, Fokus $focus, fixed channel", true) { Radio.voiceRate.value }
                Radio.startVoiceScan(Radio.voiceBands().first())
                expect("$mode, Fokus $focus, channel search", false) { Radio.voiceRate.value }
                Radio.setFocus(!focus)
                expect("$mode, Fokus switched during the search", false) { Radio.voiceRate.value }
                Radio.setFocus(focus)
                Radio.stopVoiceScan(); idle()
                expect("$mode, Fokus $focus, after the search", true) { Radio.voiceRate.value }
                Radio.stop(); idle()
            }
        }
        Radio.setVoiceMode(VoiceMode.DMR)
    }

    private class Net(val f: Function, val start: () -> Unit, val search: () -> Unit, val searching: () -> Boolean, val stop: () -> Unit) {
        var name = f.name
    }

    private val nets = listOf(
        Net(Function.TETRA, { Radio.startTetra() }, { Radio.searchTetra(Radio.tetraFreq.value + 1_000_000) }, { Radio.tetraSearching.value }) { Radio.setTetraFreq(Radio.tetraFreq.value) },
        Net(Function.TETRAPOL, { Radio.setTetrapolStepSearch(true); Radio.startTetrapol() }, { Radio.searchTetrapolChosen(380_000_000, 381_000_000) }, { Radio.tetrapolSearching.value }) { Radio.stopTetrapolSearch() }
            .apply { name = "TETRAPOL step by step" },
        Net(Function.TETRAPOL, { Radio.setTetrapolStepSearch(false); Radio.startTetrapol() }, { Radio.searchTetrapolChosen(380_000_000, 381_000_000) }, { Radio.tetrapolSearching.value }) { Radio.stopTetrapolSearch() }
            .apply { name = "TETRAPOL in the spectrum" },
        Net(Function.P25, { Radio.startP25() }, { Radio.searchP25(380_000_000, 381_000_000) }, { Radio.p25Searching.value }) { Radio.setP25Freq(Radio.p25Freq.value) },
    )

    /**
     * TETRA, Tetrapol and P25: on one carrier the narrow input in Fokus and the full one without;
     * a search has the full input whatever Fokus says, and the carrier it is stopped on the narrow
     * one again in Fokus. Switching Fokus on a carrier takes effect at once, during a search not.
     */
    @Test fun networkDisplaysAreNarrowOnACarrierInFokusAndWideWhileSearching() {
        for (focus in listOf(false, true)) for (n in nets) {
            val what = "${n.name}, Fokus $focus"
            Radio.setFocus(focus)
            n.start(); idle()
            assertEquals(n.f, Radio.function.value)
            expect("$what, one carrier", focus)
            Radio.setFocus(!focus)
            expect("$what, Fokus switched on the carrier", !focus)
            Radio.setFocus(focus)
            expect("$what, and back", focus)
            n.search()
            assertEquals("$what: searching", true, n.searching())
            expect("$what, search", false)
            pump(150)
            expect("$what, search going on", false)
            Radio.setFocus(!focus)
            expect("$what, Fokus switched during the search", false)
            Radio.setFocus(focus)
            n.stop(); pump(50)
            assertEquals("$what: search stopped", false, n.searching())
            expect("$what, after the search", focus)
            Radio.stop(); idle()
        }
    }

    /** In Fokus the Tetrapol spectrum search still runs in the spectrum: it takes the full input itself before it plans its windows. */
    @Test fun tetrapolSpectrumSearchRunsFromTheNarrowInput() {
        assertEquals(true, Radio.tetrapolSpectrumPossible(playing = false, rate = NativeSdr.RATE_ANALOG))
        assertEquals("live at the narrow input: the search widens it", true, Radio.tetrapolSpectrumPossible(playing = false, rate = NativeSdr.RATE_NARROW))
        assertEquals("a recording keeps its rate", false, Radio.tetrapolSpectrumPossible(playing = true, rate = NativeSdr.RATE_NARROW))
        assertEquals(false, Radio.tetrapolSpectrumPossible(playing = false, rate = 960_000))
        Radio.setFocus(true)
        Radio.setTetrapolStepSearch(false)
        Radio.startTetrapol(); idle()
        expect("one carrier", true)
        fake.clear()
        Radio.searchTetrapolChosen(380_000_000, 381_000_000)
        pump(150)
        assertEquals("spectrum search", true, Radio.tetrapolSearchSpectrum.value)
        assert(fake.count("searchSpectrumBegin") > 0) { "no window looked at" }
        expect("spectrum search", false)
        Radio.stopTetrapolSearch(); pump(50)
        expect("after the search", true)
    }

    /** A TETRA search that finds a cell by itself: the decoder goes on (not started anew) at the narrow input in Fokus. */
    @Test fun aSearchThatFindsACarrierGoesNarrowInFokus() {
        // tetraPoll's record (Tetra.kt handle): field 0 = cell valid
        fake.answers["tetraPoll"] = { List(48) { if (it == 0) "1" else "0" }.joinToString("\u001f").toByteArray(Charsets.ISO_8859_1) }
        try {
            for (focus in listOf(true, false)) {
                Radio.setFocus(focus)
                Radio.startTetra(); idle()
                Radio.searchTetra(Radio.tetraFreq.value + 1_000_000)
                expect("Fokus $focus, search", false)
                val end = System.currentTimeMillis() + 5_000
                while (Radio.tetraSearching.value && System.currentTimeMillis() < end) pump(20)
                assertEquals("found", false, Radio.tetraSearching.value)
                assertEquals(true, Radio.tetra.cell.value.valid)
                val calls = synchronized(fake.calls) { fake.calls.map { it.name to it.args.firstOrNull() } }
                val back = calls.indexOfLast { it.first == "setAnalogNarrow" }
                expect("Fokus $focus, on the found carrier", focus)
                if (focus) {
                    assertEquals("decoder left running after the find", -1, calls.drop(back + 1).indexOfFirst { it.first == "setTetraDecoder" })
                    assertEquals("retuned at the narrow input", Radio.tetraFreq.value, calls.drop(back + 1).first { it.first == "analogTune" }.second)
                }
                Radio.stop(); idle()
            }
        } finally { fake.answers.remove("tetraPoll") }
    }

    /**
     * Pager: several channels at once need the whole band, also in Fokus; with the switch on but
     * no other known channel near the frequency the pager sits on one channel and takes the narrow
     * input, as with the switch off.
     */
    @Test fun pagerIsNarrowInFokusUnlessItDecodesSeveralChannels() {
        val freq = Radio.pagerFreq.value
        val restart = Radio.pagerRestartMs
        try {
            Radio.pagerRestartMs = 50
            Radio.setFocus(true)
            Radio.setPagerWide(true)
            Radio.setPagerFreq(147_325_000)  // three more known channels within 500 kHz
            Radio.startPager(); idle()
            assertEquals(4, Radio.pagerChannels.value.size)
            expect("several channels", false)
            Radio.setPagerFreq(439_987_500)  // no other known channel near it
            pump(300)
            assertEquals(1, Radio.pagerChannels.value.size)
            expect("switch on, one channel", true)
            Radio.setPagerFreq(147_325_000)
            pump(300)
            expect("several channels again", false)
            Radio.setPagerWide(false)
            expect("switch off", true)
            Radio.setFocus(false)
            expect("Fokus off", false)
        } finally {
            Radio.pagerRestartMs = restart
            Radio.setPagerWide(false)
            Radio.setPagerFreq(freq)
        }
    }

    /**
     * A decoder of one channel: how it is started and retuned (to the frequency it has: the next tests
     * find them as they were); [shown] is the rate its spectrum reads.
     */
    private class One(val f: Function, val start: () -> Unit, val retune: () -> Unit, val shown: () -> Int)

    private val ones = listOf(
        One(Function.MPT1327, { Radio.startMpt1327() }, { Radio.setMpt1327Freq(Radio.mpt1327Freq.value) }) { Radio.analog.value.sampleRate },
        One(Function.HDLC4800, { Radio.startHdlc4800() }, { Radio.setHdlc4800Freq(Radio.hdlc4800Freq.value) }) { Radio.analog.value.sampleRate },
        // the generic spectrum asks the engine itself
        One(Function.VDL2, { Radio.startVdl2() }, { Radio.setVdl2Freq(Radio.vdl2Freq.value) }) { Engine.sampleRate() },
        One(Function.APRS, { Radio.startAprs() }, { Radio.setAprsFreq(Radio.aprsFreq.value) }) { Engine.sampleRate() },
        One(Function.SATTLM, { Radio.startSatTlm() }, { Radio.setSatTlm(Radio.satTlmSettings.value) }) { Engine.sampleRate() },
        One(Function.SONDE, { Radio.startSonde() }, { Radio.setSondeFreq(Radio.sondeFreq.value) }) { Engine.sampleRate() },
        One(Function.SSTV, { Radio.startSstv() }, { Radio.setSstv(Radio.sstvFreq.value, Radio.sstvDemod.value) }) { Radio.analog.value.sampleRate },
        One(Function.FAX, { Radio.startFax() }, { Radio.setFax(Radio.faxFreq.value) }) { Radio.analog.value.sampleRate },
        // RTTY retunes only on another frequency: 100 Hz up, and back
        One(Function.RTTY, { Radio.startRtty() }, {
            val s = Radio.rttySettings.value
            Radio.setRtty(s.copy(freq = s.freq + 100))
            Radio.setRtty(s)
        }) { Radio.analog.value.sampleRate },
        One(Function.PSK, { Radio.startPsk() }, {
            val s = Radio.pskSettings.value
            Radio.setPsk(s.copy(freq = s.freq + 100))
            Radio.setPsk(s)
        }) { Radio.analog.value.sampleRate },
        One(Function.OLIVIA, { Radio.startOlivia() }, {
            val s = Radio.oliviaSettings.value
            Radio.setOlivia(s.copy(freq = s.freq + 100))
            Radio.setOlivia(s)
        }) { Radio.analog.value.sampleRate },
        One(Function.HELL, { Radio.startHell() }, {
            val s = Radio.hellSettings.value
            Radio.setHell(s.copy(freq = s.freq + 100))
            Radio.setHell(s)
        }) { Radio.analog.value.sampleRate },
        One(Function.MFSK, { Radio.startMfsk() }, {
            val s = Radio.mfskSettings.value
            Radio.setMfsk(s.copy(freq = s.freq + 100))
            Radio.setMfsk(s)
        }) { Radio.analog.value.sampleRate },
        One(Function.DOMINO, { Radio.startDomino() }, {
            val s = Radio.dominoSettings.value
            Radio.setDomino(s.copy(freq = s.freq + 100))
            Radio.setDomino(s)
        }) { Radio.analog.value.sampleRate },
        One(Function.MT63, { Radio.startMt63() }, {
            val s = Radio.mt63Settings.value
            Radio.setMt63(s.copy(freq = s.freq + 100))
            Radio.setMt63(s)
        }) { Radio.analog.value.sampleRate },
        One(Function.NAVTEX, { Radio.startNavtex() }, {
            val f = Radio.navtexFreq.value
            Radio.setNavtex(f + 100)
            Radio.setNavtex(f)
        }) { Radio.analog.value.sampleRate },
        One(Function.FT8, { Radio.startFt8() }, { Radio.setFt8(Radio.ft8Freq.value, Radio.ft8Mode.value) }) { Radio.analog.value.sampleRate },
    )

    /**
     * MPT1327, HDLC 4800, VDL2, APRS, sondes, SSTV, fax, RTTY, PSK31, Olivia, Hell, MFSK, DominoEX, MT63, NAVTEX and FT8 decode one channel: the narrow
     * input in Fokus (also after a retune, and at once when Fokus is switched), the full one without.
     */
    @Test fun oneChannelDecodersAreNarrowInFokus() {
        for (focus in listOf(false, true)) for (o in ones) {
            val what = "${o.f}, Fokus $focus"
            Radio.setFocus(focus)
            o.start(); idle()
            assertEquals(o.f, Radio.function.value)
            expect("$what, started", focus, o.shown)
            o.retune(); idle()
            expect("$what, retuned", focus, o.shown)
            Radio.setFocus(!focus)
            expect("$what, Fokus switched", !focus, o.shown)
            Radio.setFocus(focus)
            expect("$what, and back", focus, o.shown)
            Radio.stop(); idle()
        }
    }

    /** The sonde search looks at 400-406 MHz: the full input while it runs, also in Fokus; the narrow one again when it ends. */
    @Test fun sondeSearchIsWideInFokus() {
        Radio.setFocus(true)
        Radio.startSonde(); idle()
        expect("one channel", true) { Engine.sampleRate() }
        Radio.startSondeScan()
        assertEquals("searching", true, Radio.sondeScanner.running)
        expect("search", false) { Engine.sampleRate() }
        pump(100)
        Radio.setFocus(false)
        Radio.setFocus(true)
        expect("Fokus switched during the search", false) { Engine.sampleRate() }
        Radio.stopSondeScan(); pump(100)
        assertEquals("search stopped", false, Radio.sondeScanner.running)
        expect("after the search", true) { Engine.sampleRate() }
    }

    companion object {
        private var ready = false
    }
}
