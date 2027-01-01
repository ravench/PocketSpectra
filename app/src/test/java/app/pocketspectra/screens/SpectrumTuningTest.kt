// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.screens

import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Engine
import app.pocketspectra.sdr.EngineApi
import app.pocketspectra.sdr.FakeEngine
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.ui.PocketSpectraTheme
import app.pocketspectra.ui.SPECTRUM_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Tuning from the spectrum of the data functions (FUNKTIONSLISTE G-01, D-10, G-25 to G-27): a tap
 * sets the function's frequency through its own setter, on its raster, and a drag moves it by
 * whole raster steps. The stick runs on a fake engine that tunes where it is asked (centre = the
 * frequency, 1.92 MS/s); the spectrum shows 240 kHz around the channel, so a tap at three
 * quarters of its width lies 60 kHz above the tuned frequency.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class SpectrumTuningTest {
    @get:Rule(order = 0) val activity = ComposeActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val fake = FakeEngine()
    private var engineBefore: EngineApi? = null

    companion object {
        private var ready = false
    }

    private fun set(owner: Any, name: String, value: Any?) {
        val f = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(owner) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Before fun setUp() {
        engineBefore = Engine.impl
        Engine.impl = fake.api
        fake.answers["analogTune"] = { it[0] as Long }
        fake.answers["sampleRate"] = { 1_920_000 }
        if (!ready) {
            app.pocketspectra.Diagnostics.install(ApplicationProvider.getApplicationContext())
            Radio.init(ApplicationProvider.getApplicationContext())
            ready = true
        }
        app.pocketspectra.i18n.I18n.setForTest("de", emptyMap())
        Radio.prefs.onboardingDone = true
        Radio.setFocus(false)
        set(Radio, "_device", DeviceState.Connected("fake", listOf(0, 100)))
        // the spectrum's frame loop would keep the test clock busy for ever: frames only on request
        compose.mainClock.autoAdvance = false
    }

    @After fun tearDown() {
        Radio.stop(); idle()
        Radio.setTetrapolRaster(12_500)
        Radio.setP25Raster(12_500)
        set(Radio.voiceScanner, "_state", app.pocketspectra.sdr.ScanState())
        engineBefore?.let { Engine.impl = it }
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent { PocketSpectraTheme { content() } }
        frames()
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag(SPECTRUM_TAG))
        frames()
    }

    private fun frames() = repeat(3) { compose.mainClock.advanceTimeByFrame() }

    private fun tapAt(fraction: Float) {
        compose.onNodeWithTag(SPECTRUM_TAG).performTouchInput { click(Offset(width * fraction, height * 0.5f)) }
        frames()
    }

    /** Drags to the right by a quarter of the spectrum's width (60 kHz); returns how far the frequency moved. */
    private fun dragRight(freq: () -> Long): Long {
        val before = freq()
        compose.onNodeWithTag(SPECTRUM_TAG).performTouchInput {
            swipe(Offset(width * 0.3f, height * 0.5f), Offset(width * 0.55f, height * 0.5f), durationMillis = 400)
        }
        frames()
        return freq() - before
    }

    @Test fun tetraTapAndDragKeepTheCarrierRaster() {
        Radio.startTetra(); idle()
        Radio.setTetraFreq(392_512_500); idle()
        show { app.pocketspectra.ui.TetraScreen() }
        // 60 kHz above: the next carrier on the 25 kHz raster through 392.5125 MHz, not a multiple of 25 kHz
        tapAt(0.75f)
        assertEquals(392_562_500L, Radio.tetraFreq.value)
        assertEquals(392_562_500L, fake.last("analogTune"))  // retuned through the TETRA start
        val moved = dragRight { Radio.tetraFreq.value }
        assertTrue("moved $moved", moved > 0 && moved % 25_000 == 0L)
    }

    @Test fun tetraTapEndsTheSearch() {
        Radio.startTetra(); idle()
        Radio.setTetraFreq(392_512_500); idle()
        Radio.searchTetra(395_000_000)
        assertTrue(Radio.tetraSearching.value)
        show { app.pocketspectra.ui.TetraScreen() }
        tapAt(0.75f)
        assertFalse("search still running", Radio.tetraSearching.value)
        assertEquals(0L, (Radio.tetraFreq.value - 392_512_500L) % 25_000)
    }

    @Test fun tetrapolTapOnItsRaster() {
        Radio.startTetrapol(); idle()
        Radio.setTetrapolRaster(10_000)
        Radio.setTetrapolFreq(380_012_500); idle()
        show { app.pocketspectra.ui.TetrapolScreen() }
        tapAt(0.75f)
        assertEquals(380_072_500L, Radio.tetrapolFreq.value)
        val moved = dragRight { Radio.tetrapolFreq.value }
        assertTrue("moved $moved", moved > 0 && moved % 10_000 == 0L)
    }

    @Test fun p25TapAndDragOnItsRaster() {
        Radio.startP25(); idle()
        Radio.setP25Raster(6_250)
        Radio.setP25Freq(851_006_250); idle()
        show { app.pocketspectra.ui.P25Screen() }
        tapAt(0.75f)
        assertEquals(851_068_750L, Radio.p25Freq.value)
        val moved = dragRight { Radio.p25Freq.value }
        assertTrue("moved $moved", moved > 0 && moved % 6_250 == 0L)
    }

    @Test fun pagerTapAndDrag() {
        Radio.startPager(); idle()
        Radio.setPagerFreq(439_987_500); idle()
        show { app.pocketspectra.ui.PagerScreen() }
        tapAt(0.75f)
        assertEquals(440_047_500L, Radio.pagerFreq.value)
        val moved = dragRight { Radio.pagerFreq.value }
        assertTrue("moved $moved", moved > 0 && moved % 2_500 == 0L)
    }

    @Test fun digitalVoiceDragOnTheChannelRaster() {
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
        Radio.setVoiceFreq(438_000_000)
        Radio.startDigitalVoice(); idle()
        assertEquals(Function.DIGIVOICE, Radio.function.value)
        show { app.pocketspectra.ui.DigitalVoiceScreen() }
        tapAt(0.75f)
        assertEquals(438_062_500L, Radio.voiceFreq.value)
        val moved = dragRight { Radio.voiceFreq.value }
        assertTrue("moved $moved", moved > 0 && moved % 12_500 == 0L)
    }

    /** During the channel search the stick sees 1.92 MHz and the scanner picks the channel: tap and drag do nothing. */
    @Test fun digitalVoiceGesturesOffDuringTheChannelSearch() {
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
        Radio.setVoiceFreq(438_000_000)
        Radio.startDigitalVoice(); idle()
        set(Radio.voiceScanner, "_state", app.pocketspectra.sdr.ScanState(running = true))
        show { app.pocketspectra.ui.DigitalVoiceScreen() }
        tapAt(0.75f)
        assertEquals(0L, dragRight { Radio.voiceFreq.value })
        assertEquals(438_000_000L, Radio.voiceFreq.value)
    }

    /** Not receiving: no spectrum to tune on, tap and drag leave the frequency. */
    @Test fun nothingHappensWhenNotReceiving() {
        Radio.setTetraFreq(392_512_500); idle()
        assertEquals(Function.IDLE, Radio.function.value)
        show { app.pocketspectra.ui.TetraScreen() }
        tapAt(0.75f)
        assertEquals(0L, dragRight { Radio.tetraFreq.value })
        assertEquals(392_512_500L, Radio.tetraFreq.value)
        assertEquals(0, fake.count("analogTune"))
    }

    /** A pager channel off the 2.5 kHz steps (6.25 kHz raster): a tap on its own marker leaves it. */
    @Test fun pagerTapOnTheMarkerOfAnOffRasterChannel() {
        Radio.startPager(); idle()
        Radio.setPagerFreq(466_006_250); idle()
        show { app.pocketspectra.ui.PagerScreen() }
        tapAt(0.5f)
        assertEquals(466_006_250L, Radio.pagerFreq.value)
    }

    /**
     * The engine delivers a spectrum with one signal 67.5 kHz above the tuned frequency (bin 548 of
     * 1024 at 1.92 MS/s), 50 dB over the noise; a tap 7.5 kHz beside it (60 kHz above) lands on it.
     */
    private fun signalAt(center: () -> Long) {
        fake.answers["getSpectrum"] = { a -> (a[0] as FloatArray).apply { fill(-90f); this[548] = -40f }; true }
        fake.answers["spectrumCenter"] = { center() }
    }

    @Test fun pagerTapBesideASignalLandsOnIt() {
        Radio.startPager(); idle()
        Radio.setPagerFreq(439_987_500); idle()
        signalAt { 439_987_500L }
        show { app.pocketspectra.ui.PagerScreen() }
        frames()
        tapAt(0.75f)
        assertEquals(440_055_000L, Radio.pagerFreq.value)
    }

    @Test fun tetraTapBesideACarrierLandsOnIt() {
        Radio.startTetra(); idle()
        Radio.setTetraFreq(392_500_000); idle()
        signalAt { 392_500_000L }
        show { app.pocketspectra.ui.TetraScreen() }
        frames()
        // the carrier at +67.5 kHz, on the raster of 25 kHz steps through 392.5 MHz: +75 kHz (without it +50 kHz)
        tapAt(0.75f)
        assertEquals(392_575_000L, Radio.tetraFreq.value)
    }

    private fun spectrumActions() =
        compose.onNodeWithTag(SPECTRUM_TAG).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)

    /** What a tap on a signal does, for a screen reader: actions to the next signal above and below, on the function's raster. */
    @Test fun pagerSpectrumActionsTuneToTheNextSignal() {
        Radio.startPager(); idle()
        Radio.setPagerFreq(439_987_500); idle()
        // one signal 67.5 kHz above the tuned frequency (bin 548), one 60 kHz below (bin 480)
        fake.answers["getSpectrum"] = { a -> (a[0] as FloatArray).apply { fill(-90f); this[548] = -40f; this[480] = -45f }; true }
        fake.answers["spectrumCenter"] = { 439_987_500L }
        show { app.pocketspectra.ui.PagerScreen() }
        frames()
        fun run(label: String): Boolean = spectrumActions()!!.first { it.label == label }.action().also { frames() }
        assertEquals(listOf("Nächstes Signal höher", "Nächstes Signal tiefer"), spectrumActions()!!.map { it.label })
        assertTrue(run("Nächstes Signal höher"))
        assertEquals(440_055_000L, Radio.pagerFreq.value)
        // nothing more above: the frequency stays
        assertFalse(run("Nächstes Signal höher"))
        assertEquals(440_055_000L, Radio.pagerFreq.value)
        // below: past the frequency it came from, to the other signal
        assertTrue(run("Nächstes Signal tiefer"))
        assertEquals(439_927_500L, Radio.pagerFreq.value)
        assertFalse(run("Nächstes Signal tiefer"))
    }

    /** TETRA: the action lands on the carrier raster through the tuned carrier, as a tap does. */
    @Test fun tetraSpectrumActionKeepsTheCarrierRaster() {
        Radio.startTetra(); idle()
        Radio.setTetraFreq(392_500_000); idle()
        signalAt { 392_500_000L }
        show { app.pocketspectra.ui.TetraScreen() }
        frames()
        assertTrue(spectrumActions()!!.first { it.label == "Nächstes Signal höher" }.action())
        frames()
        assertEquals(392_575_000L, Radio.tetraFreq.value)
    }

    /** Not receiving: a tap does not tune, so there are no actions either. */
    @Test fun noSpectrumActionsWhenNotReceiving() {
        Radio.setTetraFreq(392_512_500); idle()
        show { app.pocketspectra.ui.TetraScreen() }
        assertNull(spectrumActions())
    }

    /** During the channel search tap and drag are off: no actions. */
    @Test fun noSpectrumActionsDuringTheChannelSearch() {
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
        Radio.setVoiceFreq(438_000_000)
        Radio.startDigitalVoice(); idle()
        set(Radio.voiceScanner, "_state", app.pocketspectra.sdr.ScanState(running = true))
        show { app.pocketspectra.ui.DigitalVoiceScreen() }
        assertNull(spectrumActions())
    }
}
