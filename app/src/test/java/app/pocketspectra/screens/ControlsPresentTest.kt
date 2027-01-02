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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The controls the user relies on are reachable in the real app layout (phone, portrait).
 * Every check carries the number of its feature in docs/FUNKTIONSLISTE.md ("ui:V-05" there);
 * FeatureListTest keeps both in step. Runs in one theme (Standard, dark): a theme changes colours
 * and shapes only, and ThemeEquivalenceTest holds every other theme, light and dark, to the same
 * controls as this one on every main screen. (It ran once per theme before: ten times the time.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class ControlsPresentTest {
    @get:Rule(order = 0) val activity = ComposeActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    companion object {
        private var ready = false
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
        app.pocketspectra.ui.BandNav.analog.value = false
        app.pocketspectra.ui.BandNav.digital.value = false
        Radio.prefs.adsbView = 0  // every test starts from the same state
        set(Radio, "_device", DeviceState.Connected("RTL-SDR Blog V4", listOf(0, 90, 200, 496)))
        set(Radio, "_function", fn)
        set(Radio, "_analog", AnalogState(145_500_000, demod, bandwidth, 12_500, -60f))
        set(Radio.scanner, "_state", ScanState())
        // the theme another test class may have left is not this test's
        app.pocketspectra.ui.AppTheme.style = app.pocketspectra.ui.ThemeStyle.STANDARD
        app.pocketspectra.ui.AppTheme.mode = app.pocketspectra.ui.ThemeMode.DARK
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

    /** Digital: opens the overview by frequency and chooses the decoder [name] there. */
    private fun decoder(name: String) {
        compose.onNode(hasContentDescription("Alle nach Frequenz anzeigen")).performClick()
        compose.waitForIdle()
        click(name)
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
        // the range tuned to with its bands; the button opens all of them by frequency
        see("V-16", "2-m-Band")
        see("V-16", "Alle nach Frequenz anzeigen", icon = true)
        see("V-11", "Ton aufnehmen", icon = true)
        see("E-10", "Störung")
        click("Störung"); see("E-10", "Noch kein Spektrum")   // no native code here: the answer for "no data"
        click("OK")
        click("Scanner")
        for (src in listOf("Spektrum", "Speicher", "Band", "Bereich")) see("V-13", src)
        see("V-14", "Von Hand")
        compose.onAllNodesWithText("Auto").fetchSemanticsNodes().let { check(it.isNotEmpty()) { "no Auto chip" } }
        see("V-14", "Nachlauf")
        done()
    }

    @Test fun toneSignalsFeatures() {
        start(Function.RADIO, Demod.NFM, 0)
        Radio.setToneSystems(setOf(app.pocketspectra.sdr.ToneSystem.DTMF))
        try {
            see("V-20", "Tonsignale")
            see("V-20", "Wartet auf Tonfolgen")
            see("V-20", "Liste löschen", icon = true)
            click("DTMF")  // the choice
            for (s in listOf("ZVEI1", "ZVEI2", "ZVEI3", "DZVEI", "PZVEI", "CCIR", "EEA", "EIA", "Doppelton")) see("V-20", s)
            see("V-22", "Ton erst bei Ruf")
            click("Schließen")
            done()
        } finally {
            Radio.setToneSystems(emptySet())
        }
    }

    @Test fun freedvFeatures() {
        start(Function.RADIO, Demod.USB, 0, bandwidth = 2_700)
        see("D-17", "FreeDV")
        set(Radio, "_freedv", app.pocketspectra.sdr.FreedvState(on = true, mode = "RADE V1", snrDb = 3))
        see("D-18", "RADE V1")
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
        see("V-05", "Rauschsperre (Squelch)")  // UKW radio has a squelch too (user wish 28.11.2026)
        see("V-05", "UKW hat einen eigenen Wert")
        see("V-07", "Auto wird bei starkem Nachbarn")
        done()
    }

    @Test fun dmrFeatures() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        set(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.DMR)  // the channel search is for one mode
        see("D-01", "DMR")
        see("D-02", "dPMR")
        see("D-03", "Filter")
        see("D-04", "Rauschsperre (Squelch)")
        see("D-05", "Kanalsuche")
        see("D-06", "Gespräche")
        see("D-07", "D-STAR")
        see("D-08", "YSF")
        see("D-16", "P25")
        see("D-19", "TETRA")
        see("D-09", "M17")
        see("D-12", "NXDN48")
        see("D-12", "NXDN96")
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
        set(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.AUTO)
        done()
    }

    /** D-13: one drop-down for all voice modes, Auto first; what Auto found (D-STAR, which speaks); D-14: systems recognised only; D-15: analogue FM. */
    @Test fun voiceChoiceAndRecognised() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        set(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.AUTO)
        set(Radio, "_voiceFreq", 438_112_500L)
        see("D-13", "Auto")
        see("D-13", "Auto hört auf dem eingestellten Kanal")
        // the drop-down's anchor names the choice (its entries are in VoiceChoiceTest: menus open in a popup)
        see("D-13", "Betriebsart: Auto", icon = true)
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DSTAR)
        set(Radio.voice, "_found", app.pocketspectra.sdr.VoiceFound(app.pocketspectra.sdr.VoiceMode.DSTAR, null))
        see("D-13", "Auto · D-STAR")
        // D-STAR speaks (#207): no note that its speech is not played
        compose.waitForIdle()
        check(compose.onAllNodes(hasText("wird noch nicht wiedergegeben", substring = true)).fetchSemanticsNodes().isEmpty()) { "not-played note shown for D-STAR" }
        set(Radio.voice, "_found", app.pocketspectra.sdr.VoiceFound(null, app.pocketspectra.sdr.VoiceSystem.TETRA))
        see("D-14", "TETRA · Amateurfunk-Band")
        see("D-14", "Netzanzeige öffnen")
        see("D-14", "gerade kein Gespräch auf diesem Träger")
        set(Radio.voice, "_found", app.pocketspectra.sdr.VoiceFound(null, app.pocketspectra.sdr.VoiceSystem.TETRA_DMO, 17.6f, 2_000))
        see("D-14", "TETRA DMO")
        see("D-14", "17,6 Bursts/s")
        see("D-14", "zuletzt vor 2 s")
        set(Radio.voice, "_found", app.pocketspectra.sdr.VoiceFound(null, app.pocketspectra.sdr.VoiceSystem.P25))
        see("D-14", "P25 erkannt")
        see("D-14", "keine Sprache und kein Verkehr")
        // D-15: a channel with analogue FM only plays as FM, with the tone heard
        see("D-15", "Ohne Digitalfunk spielt Auto den Kanal als analoges FM.")
        set(Radio, "_toneHeard", app.pocketspectra.sdr.ToneHeard(8, 0))
        set(Radio.voice, "_found", app.pocketspectra.sdr.VoiceFound(null, null, fm = true))
        see("D-15", "Auto · FM (analog)")
        see("D-15", "FM (analog) erkannt · CTCSS 88,5 Hz")
        set(Radio, "_toneHeard", app.pocketspectra.sdr.ToneHeard())
        set(Radio.voice, "_found", null)
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
        set(Radio, "_voiceFreq", 438_000_000L)
        done()
    }

    /** D-20: P25 phase 2 names the time slot of a call and the site its scrambling belongs to, or says why nothing can be read. */
    @Test fun p25Phase2ShowsSlotAndSite() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        val now = System.currentTimeMillis()
        val p = app.pocketspectra.sdr.VoiceMode.P25
        set(Radio, "_voiceMode", p)
        set(Radio.voice, "_calls", listOf(
            app.pocketspectra.sdr.VoiceCall(p, now - 3_000, slot = 2, colorCode = 0x3A1, source = "2620001", target = "4711", freq = 855_000_000),
        ))
        set(Radio.voice, "_p25Phase2", app.pocketspectra.sdr.P25Phase2(true, 0xBEE00, 0x4A2, 0x3A1, now))
        compose.waitForIdle()
        see("D-20", "TG 4711")
        see("D-20", "Zeitschlitz 2")
        see("D-20", "P25 Phase 2")
        see("D-20", "WACN BEE00")
        see("D-20", "System 4A2")
        set(Radio.voice, "_p25Phase2", app.pocketspectra.sdr.P25Phase2(false, 0, 0, 0, now))
        compose.waitForIdle()
        see("D-20", "Signal erkannt, noch nicht lesbar")
        set(Radio.voice, "_calls", emptyList<app.pocketspectra.sdr.VoiceCall>())
        set(Radio.voice, "_p25Phase2", null)
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
        done()
    }

    /** D-12: NXDN shows who talks with the RAN, encrypted calls marked; a control channel shows its site. */
    @Test fun nxdnShowsCallAndSite() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        val now = System.currentTimeMillis()
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.NXDN48)
        set(Radio.voice, "_calls", listOf(
            app.pocketspectra.sdr.VoiceCall(app.pocketspectra.sdr.VoiceMode.NXDN48, now - 3_000, colorCode = 17, source = "4321", target = "77", freq = 438_206_250),
            app.pocketspectra.sdr.VoiceCall(app.pocketspectra.sdr.VoiceMode.NXDN48, now - 90_000, now - 80_000, colorCode = 1, source = "65000", target = "3", group = false, encrypted = true),
            app.pocketspectra.sdr.VoiceCall(app.pocketspectra.sdr.VoiceMode.NXDN96, now - 190_000, now - 180_000, colorCode = 17, source = "10", target = "20", info = "EFR"),
        ))
        set(Radio.voice, "_nxdnSite", app.pocketspectra.sdr.NxdnSite(56, 2, 1234, 56, now))
        compose.waitForIdle()
        see("D-12", "TG 77")
        see("D-12", "RAN 17")
        see("D-12", "Steuerkanal")
        see("D-12", "System 1234")
        see("D-12", "VERSCHLÜSSELT")
        // full rate voice is played: named, not marked as without speech
        see("D-12", "EFR")
        check(compose.onAllNodes(hasText("ohne Sprache", substring = true)).fetchSemanticsNodes().isEmpty()) { "full rate call marked as without speech" }
        set(Radio.voice, "_calls", emptyList<app.pocketspectra.sdr.VoiceCall>())
        set(Radio.voice, "_nxdnSite", null)
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
        done()
    }

    /** Analog → range button: every quick-select band under its frequency range, a choice goes back to the radio. */
    @Test fun analogBandsByFrequency() {
        start(Function.IDLE, Demod.NFM, 0)
        compose.onNode(hasContentDescription("Alle nach Frequenz anzeigen")).performClick()
        compose.waitForIdle()
        for (t in listOf("LW / MW", "Kurzwelle", "VHF", "UHF")) see("V-16", t)
        app.pocketspectra.data.BAND_PRESETS.forEach { see("V-16", it.name) }
        see("V-16", "Eigene Einträge: Extras")
        see("V-16", "Als Favorit unten anzeigen", icon = true)
        // the entry's own action, without the receiver it would start (its spectrum never comes to rest)
        val before = app.pocketspectra.sdr.Engine.impl
        app.pocketspectra.sdr.Engine.impl = app.pocketspectra.sdr.FakeEngine().api
        compose.mainClock.autoAdvance = false
        try {
            compose.onAllNodes(hasText("PMR446") and hasClickAction())[0].performScrollTo().performClick()
            compose.runOnUiThread { Radio.stop() }
        } finally { app.pocketspectra.sdr.Engine.impl = before; compose.mainClock.autoAdvance = true }
        check(!app.pocketspectra.ui.BandNav.analog.value) { "the overview stayed open" }
        set(Radio, "_function", Function.IDLE)
        set(Radio, "_analog", AnalogState(446_006_250, Demod.NFM, 12_500, 12_500, -60f))
        compose.waitForIdle()
        see("V-16", "Rauschsperre (Squelch)")
        see("V-16", "70-cm-Band")   // the row now shows UHF
        done()
    }

    /** Digital: the range button and a second tap on the tab open all decoders by frequency. */
    @Test fun decodersByFrequency() {
        start(Function.IDLE, Demod.WFM, 1)
        compose.onNode(hasContentDescription("Alle nach Frequenz anzeigen")).performClick()
        compose.waitForIdle()
        for (t in listOf("Sprechfunk digital", "LW / MW", "Kurzwelle", "VHF", "UHF", "L-Band", "VHF und UHF")) see("G-13", t)
        app.pocketspectra.ui.DIGITAL_MODES.forEach { see("G-13", it.title) }
        click("VDL2")
        check(app.pocketspectra.ui.DigitalNav.mode.value == "VDL2")
        check(!app.pocketspectra.ui.BandNav.digital.value) { "the overview stayed open" }
        see("G-13", "ACARS")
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
        set(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.DMR)  // the channel search is for one mode
        set(Radio.voiceScanner, "_state", ScanState(skipped = setOf(144_000_000L, 145_000_000L)))
        see("V-14", "2 Kanäle vorübergehend übersprungen")
        click("Freigeben")
        check(Radio.voiceScanner.state.value.skipped.isEmpty()) { "channel search: not released" }
        set(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.AUTO)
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
        see("G-29", "ändern")  // Sensoren: any frequency, the usual bands are chips below
        see("G-29", "Als Favorit unten anzeigen", icon = true)
        decoder("Pager"); see("G-01", "Pager")
        see("G-02", "Bekannte Kanäle")
        see("G-28", "Spektrum erscheint")
        see("E-13", "Ganzes Spektrum", icon = true)
        decoder("SSTV"); see("G-03", "SSTV"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("Fax"); see("G-21", "Wetterfax"); see("G-21", "DWD"); see("G-21", "Northwood"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("RTTY"); see("G-22", "Polarität"); see("G-22", "Nach Leerzeichen Buchstaben"); see("G-22", "Pause", icon = true); see("E-13", "Ganzes Spektrum", icon = true)
        see("G-23", "Deutscher Wetterdienst"); see("G-23", "10100,8 kHz"); see("G-23", "20 m")
        decoder("PSK31"); see("G-40", "20 m"); see("G-40", "PSK63"); see("G-40", "Pause", icon = true); see("G-40", "Mithören"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("Olivia"); see("G-43", "20 m"); see("G-43", "16/500"); see("G-43", "Contestia"); see("G-43", "Pause", icon = true); see("G-43", "Mithören")
        decoder("Hellschreiber"); see("G-44", "20 m"); see("G-44", "Feld-Hell"); see("G-44", "Umkehren"); see("G-44", "Pause", icon = true); see("G-44", "Mithören")
        decoder("MFSK"); see("G-47", "Shortwave Radiogram"); see("G-47", "20 m"); see("G-47", "MFSK32"); see("G-47", "Pause", icon = true); see("G-47", "Mithören"); see("G-47", "Empfangene Bilder")
        decoder("DominoEX"); see("G-48", "20 m"); see("G-48", "Thor"); see("G-48", "DominoEX FEC"); see("G-48", "Tempo"); see("G-48", "16"); see("G-48", "Pause", icon = true); see("G-48", "Mithören")
        decoder("MT63"); see("G-49", "20 m"); see("G-49", "2000 Hz"); see("G-49", "Kurz"); see("G-49", "Pause", icon = true); see("G-49", "Mithören"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("NAVTEX"); see("G-41", "518 kHz"); see("G-41", "490 kHz"); see("G-41", "Nachrichten"); see("G-41", "Kurzwelle (Seesicherheit)"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("Satelliten"); see("G-04", "Standort"); see("G-07", "Beim Überflug"); see("G-05", "NOAA"); see("G-06", "Meteor")
        decoder("Sat-Telemetrie"); see("G-45", "FUNcube-1 (AO-73)"); see("G-45", "9600 Bd"); see("G-45", "Empfang starten"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("AIS"); see("G-08", "Schiffe"); see("F-10", "Zum eigenen Standort", icon = true)
        decoder("ACARS"); see("G-09", "ACARS"); see("G-29", "fest")
        noFocusButton("ACARS")  // four channels at once: the whole band
        decoder("APRS"); see("G-10", "APRS"); see("G-19", "9600 Bd"); see("G-19", "432,500"); see("G-19", "27,235 (CB 24)"); see("G-20", "Pakete"); see("G-20", "Stationen"); see("F-10", "Zum eigenen Standort", icon = true)  // APRS starts with the spectrum (and its Fokus button) closed
        decoder("Sonden"); see("G-11", "Radiosonden"); see("G-14", "Suchen"); see("F-10", "Zum eigenen Standort", icon = true); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("VDL2"); see("G-12", "VDL2"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("FT8"); see("G-16", "FT8 / FT4"); see("G-50", "Q65"); see("G-51", "MSK144"); see("G-52", "FST4W"); see("G-17", "20 m"); see("G-18", "Stationen ("); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("DCF77"); see("G-24", "Zeitzeichen der PTB"); see("G-24", "Mithören")
        decoder("TETRA"); see("G-25", "TETRA-Netzanzeige"); see("G-25", "Suchen"); see("G-38", "Spektrum"); see("G-38", "Schrittweise"); see("G-28", "Spektrum erscheint"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("Tetrapol"); see("G-26", "Tetrapol-Netzanzeige"); see("G-26", "Kanalraster"); see("G-26", "±1 MHz"); see("G-26", "Suchen"); see("G-28", "Spektrum erscheint"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("P25"); see("G-27", "P25-Netzanzeige"); see("G-27", "Kanalraster"); see("G-27", "6,25 kHz"); see("G-27", "Suchen"); see("G-38", "Schrittweise"); see("G-28", "Spektrum erscheint"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("MPT1327"); see("G-32", "MPT1327-Kanalanzeige"); see("G-32", "Liest nur die Art jeder Nachricht"); see("G-28", "Spektrum erscheint"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("HDLC 4800"); see("G-33", "Erkennt Datenfunk mit 4800 bit/s"); see("G-33", "Liest keine Inhalte und keine Adressen"); see("G-28", "Spektrum erscheint"); see("E-13", "Ganzes Spektrum", icon = true)
        decoder("Wireless M-Bus"); see("G-34", "Erkennt Funk-Zähler"); see("G-34", "Zählernummern, Hersteller und Zählerstände liest die App nicht"); see("G-29", "fest")
        decoder("Iridium"); see("G-35", "Erkennt die Bursts der Iridium-Satelliten"); see("G-35", "Liest keine Nachrichten und keine Positionen"); see("G-29", "fest")
        decoder("LoRa"); for (t in listOf("868 MHz (Europa)", "433 MHz (Europa)", "Eigene Frequenz", "Nachrichten", "Geräte", "Karte", "Pakete")) see("G-42", t)
        click("Kanäle"); see("G-42", "Kanal hinzufügen"); see("G-42", "Kanalname oder Kanal-Link"); see("G-42", "Schlüssel"); see("G-42", "Immer dabei: der öffentliche Kanal")
        decoder("DVB-S/S2"); see("G-55", "Breitbandtransponder von QO-100"); see("G-55", "Symbolrate"); see("G-55", "Automatisch"); see("G-55", "LNB-Oszillator"); see("G-55", "Suchbereich"); see("G-55", "Der Stick empfängt auf 741,500 MHz."); see("G-55", "Das Bild erscheint hier.")
        decoder("DVB-T"); see("G-54", "Digitales Antennenfernsehen"); see("G-54", "Kanalbreite"); see("G-54", "UHF-Kanal"); see("G-54", "Kanäle über 2 MHz Breite"); see("G-54", "Das Bild erscheint hier.")
        decoder("DVB-T2"); see("G-56", "Digitales Antennenfernsehen über DVB-T2"); see("G-56", "Kanalbreite"); see("G-56", "UHF-Kanal"); see("G-56", "Kanäle über 2 MHz Breite"); see("G-56", "Das Bild erscheint hier.")
        decoder("Analog-TV"); see("G-53", "Amateurfunk-Fernsehen (ATV)"); see("G-53", "FM (ATV)"); see("G-53", "FM braucht 16 MHz Bandbreite"); see("G-53", "Das Bild erscheint hier.")
        // an RTL stick here: the entry says why DECT needs a HackRF and offers no start
        decoder("DECT-Belegung"); see("G-37", "Nur mit HackRF One oder rad1o"); see("G-29", "fest")
        done()
    }

    /** No "Fokus" button on the screen of [what] (a function that takes the whole band). */
    private fun noFocusButton(what: String) {
        compose.waitForIdle()
        check(compose.onAllNodes(hasContentDescription("Ganzes Spektrum", substring = true)).fetchSemanticsNodes().isEmpty()) { "$what: Fokus button shown" }
    }

    /** E-13: the pager on several channels at once takes the whole band, so it offers no "Fokus"; on one channel it does. */
    @Test fun pagerOnSeveralChannelsHasNoFocusButton() {
        val chip = hasContentDescription("Ganzes Spektrum", substring = true)
        val freq = Radio.pagerFreq.value
        try {
            Radio.setPagerFreq(147_325_000)  // three more known channels within 500 kHz
            Radio.setPagerWide(true)
            start(Function.IDLE, Demod.WFM, 1)
            decoder("Pager")
            see("G-01", "Mehrere Kanäle gleichzeitig")
            check(compose.onAllNodes(chip).fetchSemanticsNodes().isEmpty()) { "Fokus button shown with several channels" }
            Radio.setPagerWide(false)
            compose.waitForIdle()
            check(compose.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty()) { "no Fokus button on one channel" }
            done()
        } finally {
            Radio.setPagerWide(false)
            Radio.setPagerFreq(freq)
        }
    }

    @Test fun extrasFeatures() {
        start(Function.IDLE, Demod.WFM, 4)
        see("X-01", "Bandplan")
        click("Antennen"); see("X-02", "Wellenlänge"); see("X-02", "Dipol"); see("X-02", "J-Pole")
        click("Aufnahmen"); see("X-03", "Aufnahmen")
        click("Anleitung"); see("X-08", "Stick anschließen"); see("X-08", "Probleme und Lösungen")
        done()
    }

    @Test fun settingsFeatures() {
        // the activity offers the rotation (the switch only shows where it is offered)
        app.pocketspectra.ui.ScreenRotation.apply = {}
        start(Function.IDLE, Demod.WFM, 0)
        compose.onAllNodes(hasContentDescription("Einstellungen") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        see("A-01", "Sprache")
        see("A-12", "Darstellung")
        see("E-16", "Auch kopfüber drehen (180°)")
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

    /** D-STAR, System Fusion, P25 and TETRA speak like the other modes: the squelch for the sound is offered, no note that the voice is not decoded. */
    @Test fun dstarAndYsfOfferTheSquelch() {
        start(Function.DIGIVOICE, Demod.NFM, 1)
        for ((c, m) in listOf(app.pocketspectra.sdr.VoiceChoice.DSTAR to app.pocketspectra.sdr.VoiceMode.DSTAR, app.pocketspectra.sdr.VoiceChoice.YSF to app.pocketspectra.sdr.VoiceMode.YSF, app.pocketspectra.sdr.VoiceChoice.P25 to app.pocketspectra.sdr.VoiceMode.P25, app.pocketspectra.sdr.VoiceChoice.TETRA to app.pocketspectra.sdr.VoiceMode.TETRA)) {
            set(Radio, "_voiceChoice", c)
            set(Radio, "_voiceMode", m)
            compose.waitForIdle()
            scrollTo("Rauschsperre (Squelch)")
            check(compose.onAllNodes(hasText("wird noch nicht wiedergegeben", substring = true)).fetchSemanticsNodes().isEmpty()) { "not-played note shown for ${m.label}" }
        }
        set(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.AUTO)
        set(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
    }

    @Test fun adsbShowsSnrInTitle() {
        start(Function.ADSB, Demod.NFM, 3)
        set(Radio, "_snr", 17f)
        see("F-06", "SNR 17 dB")
        done()
    }
}
