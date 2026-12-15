// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.screens

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.data.Demod
import app.pocketspectra.sdr.AnalogState
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.ScanState
import app.pocketspectra.ui.PocketSpectraTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The controls the user relies on are reachable in the real app layout (phone, portrait).
 * Every check carries the number of its feature in docs/FUNKTIONSLISTE.md ("ui:V-05" there);
 * FeatureListTest keeps both in step. Runs once per theme (style x light/dark): a theme changes
 * colours and shapes only, every control must be there in each of them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class ControlsPresentTest(private val style: app.pocketspectra.ui.ThemeStyle, private val dark: Boolean) {
    @get:Rule(order = 0) val activity = ComposeActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    companion object {
        private var ready = false

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-dark={1}")
        fun themes() = app.pocketspectra.ui.ThemeStyle.entries.flatMap { s -> listOf(arrayOf<Any>(s, true), arrayOf<Any>(s, false)) }
    }

    private fun set(owner: Any, name: String, value: Any?) {
        var c: Class<*>? = owner.javaClass
        while (c != null) {
            c.declaredFields.firstOrNull { it.name == name }?.let { f ->
                f.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                (f.get(owner) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
                return
            }
            c = c.superclass
        }
        error("no $name")
    }

    private fun start(fn: Function, demod: Demod, tab: Int, bandwidth: Int = 12_500) {
        if (!ready) {
            app.pocketspectra.Diagnostics.install(ApplicationProvider.getApplicationContext())
            Radio.init(ApplicationProvider.getApplicationContext())
            ready = true
        }
        app.pocketspectra.i18n.I18n.setForTest("de", emptyMap())
        Radio.prefs.onboardingDone = true
        // Digital starts on the first decoder (the choice is stored, one test would leave it for the next)
        if (tab == 1) Radio.prefs.digitalMode = "ISM"
        Radio.prefs.digitalFavorites = emptyList()
        Radio.prefs.lastTab = tab
        Radio.prefs.adsbView = 0  // every run (one per theme) starts from the same state
        set(Radio, "_device", DeviceState.Connected("RTL-SDR Blog V4", listOf(0, 90, 200, 496)))
        set(Radio, "_function", fn)
        set(Radio, "_analog", AnalogState(145_500_000, demod, bandwidth, 12_500, -60f))
        set(Radio.scanner, "_state", ScanState())
        app.pocketspectra.ui.AppTheme.style = style
        app.pocketspectra.ui.AppTheme.mode = if (dark) app.pocketspectra.ui.ThemeMode.DARK else app.pocketspectra.ui.ThemeMode.LIGHT
        compose.setContent { PocketSpectraTheme { app.pocketspectra.App() } }
        compose.waitForIdle()
    }

    /** Scrolls the first container that holds [text] (the Digital tab row scrolls too). */
    private fun scrollTo(text: String) {
        val m = hasText(text, substring = true, ignoreCase = true)
        val scrollers = compose.onAllNodes(hasScrollAction())
        for (i in scrollers.fetchSemanticsNodes().indices) {
            if (runCatching { scrollers[i].performScrollToNode(m) }.isSuccess) return
        }
        error("not found: $text")
    }

    private fun exists(text: String) = check(compose.onAllNodes(hasText(text, substring = true, ignoreCase = true)).fetchSemanticsNodes().isNotEmpty()) { "missing: $text" }

    private val missing = mutableListOf<String>()

    /** Looks for [text] on the screen, scrolling every scrollable container; notes [id] when it is not there. */
    private fun see(id: String, text: String, icon: Boolean = false) {
        val m = if (icon) hasContentDescription(text, substring = true, ignoreCase = true) else hasText(text, substring = true, ignoreCase = true)
        compose.waitForIdle()
        if (compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty()) return
        val scrollers = compose.onAllNodes(hasScrollAction())
        for (i in scrollers.fetchSemanticsNodes().indices) {
            if (runCatching { scrollers[i].performScrollToNode(m) }.isSuccess) return
        }
        missing += "$id: $text"
    }

    private fun click(text: String) {
        val m = hasText(text, substring = true, ignoreCase = true) and hasClickAction()
        if (compose.onAllNodes(m).fetchSemanticsNodes().isEmpty()) {
            val scrollers = compose.onAllNodes(hasScrollAction())
            for (i in scrollers.fetchSemanticsNodes().indices) if (runCatching { scrollers[i].performScrollToNode(m) }.isSuccess) break
        }
        compose.onAllNodes(m)[0].apply { runCatching { performScrollTo() } }.performClick()
        compose.waitForIdle()
    }

    private fun done() = check(missing.isEmpty()) { "missing in the app:\n" + missing.joinToString("\n") }

    @Test fun voiceAnalogFeatures() {
        start(Function.RADIO, Demod.NFM, 0)
        see("V-01", "Tippen zum Eingeben")
        see("V-02", "1×")
        see("E-13", "Ganzes Spektrum", icon = true)
        for (d in listOf("WFM", "NFM", "AM", "AM-Sync", "USB", "LSB", "CW", "DSB")) see("V-03", d)
        see("V-05", "Rauschsperre (Squelch)")
        see("V-06", "CTCSS")
        see("V-06", "DCS")
        see("V-08", "Auto-Feinabstimmung")
        see("V-09", "Rauschunterdrückung")
        see("V-12", "Speicherkanäle")
        see("V-16", "Schnellwahl")
        see("V-11", "Ton aufnehmen", icon = true)
        see("E-10", "Störung")
        click("Störung"); see("E-10", "Noch kein Spektrum")   // no native code here: the answer for "no data"
        click("OK")
        click("Scanner")
        for (src in listOf("Spektrum", "Speicher", "Band", "Bereich")) see("V-13", src)
        see("V-14", "Von Hand")
        see("V-14", "Nachlauf")
        done()
    }

    @Test fun cwFeatures() {
        start(Function.RADIO, Demod.CW, 0, bandwidth = 500)
        see("V-19", "Morse-Decoder")
        see("V-19", "Text löschen", icon = true)
        done()
    }

    @Test fun voiceWfmFeatures() {
        start(Function.RADIO, Demod.WFM, 0, bandwidth = 0)
        see("V-05", "UKW hat einen eigenen Wert")
        see("V-07", "Auto wird bei starkem Nachbarn")
        done()
    }

    @Test fun dmrFeatures() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        see("D-01", "DMR")
        see("D-02", "dPMR")
        see("D-03", "Filter")
        see("D-04", "Rauschsperre (Squelch)")
        see("D-05", "Kanalsuche")
        see("D-06", "Gespräche")
        see("D-07", "D-STAR")
        see("D-08", "YSF")
        see("D-09", "M17")
        see("E-13", "Ganzes Spektrum", icon = true)
        // the own range: its chip, then start, end, raster and the estimate of one pass
        see("D-11", "Eigener Bereich")
        compose.onAllNodes(hasText("Eigener Bereich") and hasClickAction())[0].performScrollTo().performClick()
        compose.waitForIdle()
        see("D-11", "von MHz")
        see("D-11", "bis MHz")
        // the raster chips themselves (other texts on the screen also name 12.5 kHz)
        for (r in listOf("6,25 kHz", "12,5 kHz", "25 kHz")) {
            if (compose.onAllNodes(hasText(r) and hasClickAction()).fetchSemanticsNodes().isEmpty()) missing += "D-11: chip $r"
        }
        see("D-11", "Stick-Fenster")
        done()
    }

    /** Carriers locked with a manual threshold are counted under the scanner too. */
    @Test fun scannerCountsCarriersWithAManualThreshold() {
        start(Function.RADIO, Demod.NFM, 0)
        click("Scanner")
        set(Radio.scanner, "_state", ScanState(auto = false, carriers = setOf(144_000_000L), locked = setOf(144_000_000L)))
        see("V-14", "1 Störträger gesperrt")
        done()
    }

    /** Sonde and channel search: the channels skipped for now are shown, "Freigeben" checks them again. */
    @Test fun sondeSearchShowsSkippedChannels() {
        start(Function.IDLE, Demod.WFM, 1)
        // the decoder row composes only the chips in view: choose it as its chip does
        compose.runOnUiThread { app.pocketspectra.ui.DigitalNav.select("SONDE") }
        compose.waitForIdle()
        set(Radio.sondeScanner, "_state", ScanState(skipped = setOf(403_200_000L)))
        see("V-14", "1 Kanal vorübergehend übersprungen")
        click("Freigeben")
        check(Radio.sondeScanner.state.value.skipped.isEmpty()) { "sonde search: not released" }
        done()
    }

    @Test fun channelSearchShowsSkippedChannels() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        set(Radio.voiceScanner, "_state", ScanState(skipped = setOf(144_000_000L, 145_000_000L)))
        see("V-14", "2 Kanäle vorübergehend übersprungen")
        click("Freigeben")
        check(Radio.voiceScanner.state.value.skipped.isEmpty()) { "channel search: not released" }
        done()
    }

    @Test fun dabFeatures() {
        start(Function.IDLE, Demod.WFM, 2)
        see("B-01", "Suchlauf")
        done()
    }

    @Test fun adsbFeatures() {
        start(Function.IDLE, Demod.WFM, 3)
        see("F-01", "Empfang starten")
        see("F-03", "Flugzeugdetails online nachschlagen?")   // off until answered
        see("F-03", "Einschalten")
        see("F-02", "Karte", icon = true)
        see("F-07", "Karten")
        see("F-10", "Zum eigenen Standort", icon = true)
        see("F-04", "Radar", icon = true)
        compose.onAllNodes(hasContentDescription("Radar") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        see("F-03", "Fotos & Details online")
        done()
    }

    @Test fun ismFeatures() {
        start(Function.IDLE, Demod.WFM, 1)
        see("I-01", "Geräte erkennen")
        see("I-02", "433,92")
        see("I-02", "868,3")
        see("I-03", "Signalanalyse")
        done()
    }

    @Test fun digitalFeatures() {
        start(Function.IDLE, Demod.WFM, 1)
        see("I-01", "Sensoren")
        see("G-29", "fest")  // Sensoren: the bands are chosen below
        see("G-29", "Als Favorit unten anzeigen", icon = true)
        click("Pager"); see("G-01", "Pager")
        see("G-02", "Bekannte Kanäle")
        see("G-28", "Spektrum erscheint")
        see("E-13", "Ganzes Spektrum", icon = true)
        click("SSTV"); see("G-03", "SSTV")
        click("Fax"); see("G-21", "Wetterfax"); see("G-21", "DWD"); see("G-21", "Northwood")
        click("RTTY"); see("G-22", "Polarität"); see("G-22", "Nach Leerzeichen Buchstaben"); see("G-22", "Pause", icon = true)
        see("G-23", "Deutscher Wetterdienst"); see("G-23", "10100,8 kHz"); see("G-23", "20 m")
        click("Satelliten"); see("G-04", "Standort"); see("G-07", "Beim Überflug"); see("G-05", "NOAA"); see("G-06", "Meteor")
        click("AIS"); see("G-08", "Schiffe"); see("F-10", "Zum eigenen Standort", icon = true)
        click("ACARS"); see("G-09", "ACARS")
        click("APRS"); see("G-10", "APRS"); see("G-19", "9600 Bd"); see("G-19", "432,500"); see("G-20", "Pakete"); see("G-20", "Stationen"); see("F-10", "Zum eigenen Standort", icon = true)
        click("Sonden"); see("G-11", "Radiosonden"); see("G-14", "Suchen"); see("F-10", "Zum eigenen Standort", icon = true)
        click("VDL2"); see("G-12", "VDL2")
        click("FT8"); see("G-16", "FT8 / FT4"); see("G-17", "20 m"); see("G-18", "Stationen (")
        click("DCF77"); see("G-24", "Zeitzeichen der PTB"); see("G-24", "Mithören")
        click("TETRA"); see("G-25", "TETRA-Netzanzeige"); see("G-25", "Suchen"); see("G-28", "Spektrum erscheint")
        click("Tetrapol"); see("G-26", "Tetrapol-Netzanzeige"); see("G-26", "Kanalraster"); see("G-26", "±1 MHz"); see("G-26", "Suchen"); see("G-28", "Spektrum erscheint")
        click("P25"); see("G-27", "P25-Netzanzeige"); see("G-27", "Kanalraster"); see("G-27", "6,25 kHz"); see("G-27", "Suchen"); see("G-28", "Spektrum erscheint")
        click("MPT1327"); see("G-32", "MPT1327-Kanalanzeige"); see("G-32", "Liest nur die Art jeder Nachricht"); see("G-28", "Spektrum erscheint")
        done()
    }

    @Test fun extrasFeatures() {
        start(Function.IDLE, Demod.WFM, 4)
        see("X-01", "Bandplan")
        click("Antennen"); see("X-02", "Wellenlänge"); see("X-02", "Dipol"); see("X-02", "J-Pole")
        click("Aufnahmen"); see("X-03", "Aufnahmen")
        done()
    }

    @Test fun settingsFeatures() {
        start(Function.IDLE, Demod.WFM, 0)
        compose.onAllNodes(hasContentDescription("Einstellungen") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        see("A-01", "Sprache")
        see("A-12", "Darstellung")
        for (t in listOf("Standard", "Kontrast", "Feuilleton", "Magazin", "Terminal", "System", "Hell", "Dunkel")) see("A-12", t)
        see("A-03", "Netzwerk (rtl_tcp)")
        see("E-01", "Verstärkung")
        see("E-11", "Gain-Regelung"); see("E-11", "Stick"); see("E-11", "App")
        see("E-02", "Frequenzkorrektur")
        see("E-03", "Automatisch kalibrieren")
        see("E-04", "Deemphasis")
        see("E-12", "Tunerfilter eng stellen")
        see("E-09", "Störlinien automatisch erkennen")
        see("E-10", "Eigene Störsignale")
        see("E-14", "Werksabgleich starten")
        see("E-05", "Bias-T")
        see("E-06", "Direct Sampling")
        see("E-08", "Kachelserver")
        see("E-07", "DAB+-Senderliste")
        see("A-08", "Fehlerbericht teilen")
        see("A-09", "Über")
        see("A-01", "Einführung")
        compose.onAllNodes(hasText("Über Pocket Spectra", substring = true) and hasClickAction())[0]
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)   // below the visible part of the sheet
        compose.waitForIdle()
        see("A-09", "Internetzugriffe")
        for (host in listOf("tile.openstreetmap.org", "celestrak.org", "adsbdb.com", "Fotoserver", "download.mapsforge.org", "Projektseiten")) see("A-09", host)
        see("A-09", "docs/RECHTSLAGE.md")
        done()
    }

    @Test fun analogNfmHasSquelchAndScannerAuto() {
        start(Function.RADIO, Demod.NFM, 0)
        scrollTo("Rauschsperre (Squelch)")
        exists("Rauschsperre (Squelch)")
        scrollTo("Squelch-Typ")
        compose.onAllNodesWithText("Scanner")[0].performClick()
        compose.waitForIdle()
        scrollTo("Von Hand")
        exists("Von Hand")
        compose.onAllNodesWithText("Auto").fetchSemanticsNodes().let { check(it.isNotEmpty()) { "no Auto chip" } }
    }

    /** UKW radio (WFM) has a squelch too (user wish 28.11.2026) */
    @Test fun analogWfmHasSquelch() {
        start(Function.RADIO, Demod.WFM, 0)
        scrollTo("Rauschsperre (Squelch)")
        exists("Rauschsperre (Squelch)")
        exists("UKW hat einen eigenen Wert")
    }

    /** D-STAR and System Fusion are read without voice: the screen says so instead of offering a squelch for the sound. */
    @Test fun signallingModesSayNoVoice() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        for (m in listOf(app.pocketspectra.sdr.VoiceMode.DSTAR, app.pocketspectra.sdr.VoiceMode.YSF)) {
            set(Radio, "_voiceMode", m)
            compose.waitForIdle()
            scrollTo("Keine Sprache, Ton stumm")
            exists("${m.label}: Rufzeichen")
            check(compose.onAllNodes(hasText("Rauschsperre (Squelch)", substring = true)).fetchSemanticsNodes().isEmpty()) { "squelch shown for ${m.label}" }
        }
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
    }

    @Test fun dmrHasSquelch() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        compose.waitForIdle()
        scrollTo("Rauschsperre (Squelch)")
        exists("Rauschsperre (Squelch)")
    }

    @Test fun adsbShowsSnrInTitle() {
        start(Function.ADSB, Demod.NFM, 3)
        set(Radio, "_snr", 17f)
        see("F-06", "SNR 17 dB")
        done()
    }
}
