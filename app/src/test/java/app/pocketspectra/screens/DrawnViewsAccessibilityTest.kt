// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.sat.LookAngle
import app.pocketspectra.sdr.DectCarrier
import app.pocketspectra.sdr.DectStats
import app.pocketspectra.sdr.Radio
import app.pocketspectra.ui.Accent
import app.pocketspectra.ui.AudioSpectrum
import app.pocketspectra.ui.DectBandBars
import app.pocketspectra.ui.DectScreen
import app.pocketspectra.ui.HISTORY_LINE_TAG
import app.pocketspectra.ui.HistoryGraph
import app.pocketspectra.ui.PocketSpectraTheme
import app.pocketspectra.ui.SkyPlot
import app.pocketspectra.ui.dectBandDescription
import app.pocketspectra.ui.dectCarrierDescription
import app.pocketspectra.ui.dectHistoryDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a screen reader gets from the drawn views of the decoders (#62): the sky plot of a pass,
 * the audio spectrum of RTTY, PSK31 and NAVTEX with its tap as an action, the DECT bars and rows;
 * the TETRA value lines are left out, their values are in the text above them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class DrawnViewsAccessibilityTest {
    @get:Rule(order = 0) val activity = ComposeActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    companion object {
        private var ready = false
    }

    @Before fun setUp() {
        if (!ready) {
            app.pocketspectra.Diagnostics.install(ApplicationProvider.getApplicationContext())
            Radio.init(ApplicationProvider.getApplicationContext())
            ready = true
        }
        app.pocketspectra.i18n.I18n.setForTest("de", emptyMap())
    }

    private fun setFlow(owner: Any, name: String, value: Any?) {
        val f = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(owner) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
    }

    private fun look(az: Double, el: Double) = LookAngle(az, el, 1000.0, 0.0)

    @Test fun skyPlotSaysWhereThePassGoes() {
        var track by mutableStateOf(listOf(look(135.0, 0.0), look(170.0, 40.0), look(200.0, 62.4), look(260.0, 0.0)))
        compose.setContent { PocketSpectraTheme { SkyPlot(track) } }
        compose.onNodeWithContentDescription("Bahn am Himmel von SO über S nach W, höchster Punkt 62°").assertExists()
        // another pass: the description follows
        track = listOf(look(350.0, 0.0), look(80.0, 18.0), look(100.0, 0.0))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Bahn am Himmel von N über O nach O, höchster Punkt 18°").assertExists()
    }

    @Test fun audioSpectrumNamesTheStrongestSignalAndCentresIt() {
        // 90 bins over 1800 Hz: 20 Hz each, bin 55 lies 210 Hz above the middle
        var spectrum by mutableStateOf(FloatArray(90) { 1f }.apply { this[55] = 25f })
        var tapped: Double? = null
        compose.setContent { PocketSpectraTheme { AudioSpectrum(spectrum, null, { tapped = it }) {} } }
        val node = compose.onNodeWithContentDescription("Tonspektrum, stärkstes Signal +210 Hz neben der Mitte")
        val action = node.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals("Stärkstes Signal in die Mitte holen", action.label)
        assertTrue(action.action())
        assertEquals(210.0, tapped!!, 1e-9)
        // the signal moves below the middle
        spectrum = FloatArray(90) { 1f }.apply { this[30] = 20f }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Tonspektrum, stärkstes Signal -290 Hz neben der Mitte").assertExists()
        // nothing over 6 dB: no signal and nothing to centre
        spectrum = FloatArray(90) { 2f }
        compose.waitForIdle()
        val quiet = compose.onNodeWithContentDescription("Tonspektrum, kein Signal").fetchSemanticsNode()
        assertNull(quiet.config.getOrNull(SemanticsActions.CustomActions))
    }

    private fun carriers(busy: List<Float?>, slots: List<Float?> = busy.map { it?.times(24) }) = List(10) { c ->
        DectCarrier(c, frames = 480, slotsPerFrame = slots[c], busyShare = busy[c], levelDbfs = if ((slots[c] ?: 0f) > 0f) -30f - c else null)
    }

    @Test fun dectBandBarsSayHowManyAreBusyAndTheBusiest() {
        val idle = DectStats()
        assertEquals("DECT-Kanäle: noch nicht gemessen", dectBandDescription(idle.carriers))
        assertEquals("DECT-Kanäle: keiner belegt", dectBandDescription(carriers(List(10) { 0f })))
        val busy = carriers(listOf(0.074f, 0.037f, 0f, 0.002f, 0.11f, 0.037f, 0f, 0f, 0.037f, 0f))
        // 0.2 % rounds to 0 %: not counted as busy
        assertEquals("DECT-Kanäle: 5 von 10 belegt, am meisten Kanal 4 mit 11 %", dectBandDescription(busy))

        setFlow(Radio.dect, "_stats", DectStats(carriers = busy, sweeps = 3))
        compose.setContent { PocketSpectraTheme { DectBandBars() } }
        compose.onNodeWithContentDescription("DECT-Kanäle: 5 von 10 belegt, am meisten Kanal 4 mit 11 %").assertExists()
        // the carrier numbers below the bars are part of the picture, not ten single stops
        compose.onNodeWithText("9").assertDoesNotExist()
        // the next sweep: the description follows
        setFlow(Radio.dect, "_stats", DectStats(carriers = carriers(listOf(0f, 0f, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)), sweeps = 4))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("DECT-Kanäle: 1 von 10 belegt, am meisten Kanal 2 mit 50 %").assertExists()
        setFlow(Radio.dect, "_stats", DectStats())
    }

    @Test fun dectRowsAndHistoryNameTheirValues() {
        val c = DectCarrier(3, frames = 480, slotsPerFrame = 1.5f, busyShare = 0.12f, levelDbfs = -40.4f)
        assertEquals("Kanal 3, 1892,160 MHz: Zeitanteil belegt 12 %, 1,5 Slots je Rahmen, Pegel -40 dBFS", dectCarrierDescription(c))
        assertEquals(
            "Kanal 3, 1892,160 MHz: Zeitanteil belegt 0 %, 0,0 Slots je Rahmen, kein Burst im letzten Fenster",
            dectCarrierDescription(DectCarrier(3, frames = 480, slotsPerFrame = 0f, busyShare = 0f)),
        )
        assertEquals("Kanal 3, 1892,160 MHz: noch nicht gemessen", dectCarrierDescription(DectCarrier(3)))
        assertNull(dectHistoryDescription(listOf(7f)))
        assertEquals("Verlauf der belegten Slots je Rahmen: zuletzt 9,0, zwischen 7,0 und 10,0", dectHistoryDescription(listOf(7f, 8f, 10f, 9f)))

        setFlow(Radio.dect, "_stats", DectStats(carriers = carriers(List(10) { 0.1f }).toMutableList().also { it[3] = c }, sweeps = 24, history = listOf(7f, 8f, 10f, 9f)))
        compose.setContent { PocketSpectraTheme { DectScreen() } }
        compose.onNodeWithContentDescription("Verlauf der belegten Slots je Rahmen: zuletzt 9,0, zwischen 7,0 und 10,0").assertExists()
        // a row is one sentence; its single texts are not read on their own
        compose.onNodeWithContentDescription("Kanal 3, 1892,160 MHz: Zeitanteil belegt 12 %, 1,5 Slots je Rahmen, Pegel -40 dBFS").assertExists()
        compose.onNodeWithText("Kanal 3").assertDoesNotExist()
        setFlow(Radio.dect, "_stats", DectStats())
    }

    @Test fun tetraValueLineIsNotAnnounced() {
        compose.setContent {
            PocketSpectraTheme { HistoryGraph("Pegel (dBFS)", listOf(-45f, -40f, -38f), Accent) { String.format(java.util.Locale.ROOT, "%.1f", it) } }
        }
        // label and values in one stop
        val graph = compose.onNodeWithText("Pegel (dBFS)").fetchSemanticsNode()
        assertEquals(listOf("Pegel (dBFS)", "-38.0  (-45.0 – -38.0)"), graph.config[SemanticsProperties.Text].map { it.text })
        // the drawn line: nothing to read, and nothing of it merged into the label
        val line = compose.onNodeWithTag(HISTORY_LINE_TAG, useUnmergedTree = true).fetchSemanticsNode()
        assertNull(line.config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(line.config.getOrNull(SemanticsProperties.Text))
        assertTrue(line.config.isClearingSemantics)
        assertFalse(graph.config.contains(SemanticsProperties.ContentDescription))
    }
}
