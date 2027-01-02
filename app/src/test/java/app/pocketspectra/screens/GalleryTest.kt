// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.data.DabStation
import app.pocketspectra.data.Demod
import app.pocketspectra.data.Memory
import app.pocketspectra.sdr.AcarsMessage
import app.pocketspectra.sdr.Aircraft
import app.pocketspectra.sdr.AnalogState
import app.pocketspectra.sdr.DabUiState
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.IsmDevice
import app.pocketspectra.sdr.PagerMessage
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.RdsState
import app.pocketspectra.sdr.ScanChannel
import app.pocketspectra.sdr.ScanHit
import app.pocketspectra.sdr.ScanState
import app.pocketspectra.sdr.Ship
import app.pocketspectra.sdr.SignalCapture
import app.pocketspectra.sdr.SignalState
import app.pocketspectra.ui.Bg
import app.pocketspectra.ui.PocketSpectraTheme
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every screen and sub-menu with sample data, at the size of a typical phone with enlarged
 * text (360 dp wide, font scale 1.15), for the visual review. Output: app/build/gallery.
 * Run: ./gradlew :app:testStoreDebugUnitTest --tests '*Gallery*' -Proborazzi.test.record=true
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class GalleryBase(private val dir: String, private val fontScale: Float) {
    @get:Rule(order = 0) val activity = ComposeActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    companion object {
        private var ready = false
        fun init() {
            if (ready) return
            app.pocketspectra.Diagnostics.install(ApplicationProvider.getApplicationContext())
            Radio.init(ApplicationProvider.getApplicationContext())
            ready = true
        }
    }

    private fun setFlow(owner: Any, name: String, value: Any?) {
        var c: Class<*>? = owner.javaClass
        while (c != null) {
            val f = c.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                (f.get(if (java.lang.reflect.Modifier.isStatic(f.modifiers)) null else owner) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
                return
            }
            c = c.superclass
        }
        error("no field $name in ${owner.javaClass}")
    }

    private fun demo(fn: Function = Function.IDLE) {
        init()
        lang("de")
        Radio.prefs.onboardingDone = true
        val now = System.currentTimeMillis()
        setFlow(Radio, "_device", DeviceState.Connected("RTL-SDR Blog V4", listOf(0, 90, 200, 496)))
        setFlow(Radio, "_source", app.pocketspectra.sdr.SourceConfig(false, "", 1234))
        // reset everything single tests change (all tests share the Radio object)
        setFlow(Radio, "_netLink", null)
        setFlow(Radio, "_ismAnalyze", false)
        setFlow(Radio, "_playback", null)
        setFlow(Radio, "_rec", app.pocketspectra.sdr.RecState())
        setFlow(Radio, "_function", fn)
        setFlow(Radio, "_snr", if (fn == Function.IDLE) null else 23f)
        setFlow(Radio.voiceScanner, "_state", app.pocketspectra.sdr.ScanState())
        setFlow(Radio.sondeScanner, "_state", app.pocketspectra.sdr.ScanState())
        setFlow(Radio, "_tone", app.pocketspectra.sdr.ToneSetting())
        setFlow(Radio, "_voiceBw", 0)
        setFlow(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DMR)
        // the screens of one mode show it chosen; the Auto screens set Auto themselves
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.DMR)
        setFlow(Radio.voice, "_found", null)
        setFlow(Radio.voice, "_nxdnSite", null)
        setFlow(Radio.voice, "_p25Phase2", null)
        setFlow(Radio, "_toneHeard", app.pocketspectra.sdr.ToneHeard())
        setFlow(Radio, "_cw", app.pocketspectra.sdr.CwState())
        setFlow(Radio, "_toneSystems", emptySet<app.pocketspectra.sdr.ToneSystem>())
        setFlow(Radio.toneSignals, "_log", emptyList<app.pocketspectra.sdr.ToneEntry>())
        setFlow(Radio, "_analog", AnalogState(100_400_000, Demod.WFM, 0, 100_000, -100f))
        setFlow(Radio, "_signal", SignalState(-42f, stereo = true, wfmWidth = 200_000, stereoShare = 1f))
        setFlow(Radio, "_calibration", app.pocketspectra.sdr.CalState(true, -2, System.currentTimeMillis(), listOf("SRF 1", "SRF 3", "DAB 12C")))
        setFlow(
            Radio, "_rds",
            RdsState(synced = true, quality = 0.97f, pi = 0xD312, pty = 10, tp = true, ps = "SWR3", rt = "Coldplay – Viva La Vida", blocks = 1000),
        )
        setFlow(
            Radio, "_memories",
            listOf(
                Memory(1, "SWR3", 100_400_000, Demod.WFM, 180_000),
                Memory(2, "Tower Stuttgart", 118_800_000, Demod.AM, 8_330, "Flugfunk"),
                Memory(3, "Relais DB0SR", 145_650_000, Demod.NFM, 12_500, "Amateurfunk"),
            ),
        )
        val stations = listOf(
            DabStation(0xD3A1, "SWR1 BW", "SWR BW S", "8D", 96),
            DabStation(0xD3A2, "SWR3", "SWR BW S", "8D", 128),
            DabStation(0x1001, "Deutschlandfunk", "DR Deutschland", "5C", 96),
            DabStation(0x1002, "DLF Kultur", "DR Deutschland", "5C", 96),
            DabStation(0x1003, "Radio BOB!", "Antenne DE", "5D", 72),
        )
        setFlow(Radio, "_dab", DabUiState(stations = stations, favorites = setOf(0xD3A2), current = if (fn == Function.DAB) stations[1] else null,
            channel = "8D", ensemble = "SWR BW S", dls = "Jetzt: Coldplay – Viva La Vida", audioMode = "HE-AAC v2, 48 kHz Stereo @ 80 kbit/s", snr = 18f, sync = true, signal = 1))
        setFlow(Radio.adsb, "_aircraft", listOf(
            Aircraft("3c6444", "DLH4AB", 36000, false, 452.0, 87.0, 0, "1000", 48.9, 9.3, 0.4, 0.4, -8.0, 812, "A3", 12.4, 45.0),
            Aircraft("4ca7b1", "RYR82TK", 11250, false, 301.0, 250.0, -1600, "2241", 48.7, 9.1, 1.1, 1.1, -14.0, 233, "A3", 25.0, 210.0),
            Aircraft("3c4b26", null, null, false, null, null, null, null, null, null, 3.0, null, -22.0, 12, null),
        ))
        setFlow(Radio.rtl433, "_messages", 23)
        setFlow(Radio.rtl433, "_devices", listOf(
            IsmDevice("a", "Nexus-TH", "135", "1", mapOf("temperature_C" to 21.4, "humidity" to 48, "battery_ok" to 1), now - 600_000, now - 20_000, 34),
            IsmDevice("b", "Bresser-6in1", "4242", null, mapOf("temperature_C" to 7.9, "humidity" to 83, "wind_avg_m_s" to 2.4, "rain_mm" to 12.6), now - 900_000, now - 50_000, 12),
        ))
        setFlow(Radio.rtl433, "_captures", listOf(
            SignalCapture(1, now - 30_000, 433_920_000, "OOK", 25, 41.0, -12.0, 18.0, 2.1, "Funkfernbedienung (PWM, 25 Pulse)"),
        ))
        setFlow(Radio.pager, "_messages", listOf(
            PagerMessage(now - 60_000, 439_987_500, "POCSAG1200", "2504", 3, "Alpha", "DAPNET: Wetter Stuttgart 9 °C, bewölkt"),
            PagerMessage(now - 360_000, 439_987_500, "POCSAG1200", "8", 0, "Numeric", "1234"),
        ))
        setFlow(Radio.ais, "_ships", listOf(
            Ship(211234560, "MS STUTTGART", "DA1234", shipType = 60, lat = 47.66, lon = 9.17, sogKn = 11.2, cogDeg = 120.0, headingDeg = 121,
                status = 0, destination = "FRIEDRICHSHAFEN", lengthM = 56, widthM = 11, lastSeen = now - 20_000, messages = 42, levelDb = 18f, distanceKm = 3.1),
            Ship(211998877, "KARLSRUHE", shipType = 37, lat = 47.6, lon = 9.3, sogKn = 0.1, classB = true, lastSeen = now - 70_000, messages = 7, levelDb = 9f, distanceKm = 8.4),
        ))
        setFlow(Radio.acars, "_messages", listOf(
            AcarsMessage(now - 30_000, 131_525_000, -20, '2', ".D-AIZB", null, "H1", '4', "M12A", "LH01AB", "#DFBREQ POS N48123 E009110,FL360", false, 0),
            AcarsMessage(now - 90_000, 131_725_000, -25, '2', ".EI-FIA", null, "_d", '5', null, null, "", false, 0),
        ))
        setFlow(Radio.scanner, "_state", ScanState())
        setFlow(Radio, "_ppmSuggestion", null)
        Radio.userPresets.value.forEach { Radio.deleteUserPreset(it) }  // from extrasUserPresets or another test class
        Radio.aprs.clear()
        Radio.aprs.clearFrames()
        Radio.aprs.setPaused(false)
        listOf(
            "APRS: DL1ABC-9>APRS,WIDE1-1:!4846.50N/00911.20E>088/036/A=001234 unterwegs nach Ulm",
            "APRS: DB0XYZ-10>APRS:!4848.10N/00910.80E#Digipeater Stuttgart",
            "APRS: DO1WX>APRS:!4844.00N/00914.50E_Wetterstation 9 C",
        ).forEach { Radio.aprs.handleLine(it) }
        Radio.ft8.clear()
        Radio.ft8.home = 48.78 to 9.18
        Radio.ft8.handle("${now - now % 15_000 - 30_000}\n-3|0.2|1432|CQ DL1ABC JN48\n-14|0.1|871|OE3KAB HB9XYZ JN47\n")
        Radio.ft8.handle("${now - now % 15_000 - 15_000}\n4|0.3|652|CQ DX K1ABC FN42\n-9|0.2|1432|HB9XYZ DL1ABC -07\n-17|-0.1|2210|DL1ABC G4ABC RR73\n")
        setFlow(Radio, "_aprsBaud", 1200)
        Radio.sonde.clear()
        Radio.sonde.handle("RS41|T1234567|4210|48.810000|9.350000|14250.0|6.00|8.00|5.10|10|2.9|1")
        Radio.sonde.handle("M20|305-2-12345|88|48.950000|9.050000|5300.0|2.00|-9.00|-12.00||2.6|1")
        Radio.vdl2.clear()
        Radio.vdl2.handle((
            "3C6444\u001f1\u001f10918A\u001f4\u001fI\u001f1\u001fD-AIRA\u001fH1\u001fLH1234\u001f#DFB POS N48123 E009110\u001f-21.5\u001e" +
            "10918A\u001f4\u001f3C6444\u001f1\u001fU\u001f0\u001f\u001f\u001f\u001f\u001f-30.0\u001e"
        ).toByteArray(Charsets.ISO_8859_1))
        setFlow(Radio.voice, "_calls", listOf(
            app.pocketspectra.sdr.VoiceCall(app.pocketspectra.sdr.VoiceMode.DMR, now - 4_000, slot = 2, colorCode = 1, source = "2621234", target = "262", freq = 438_212_500),
            app.pocketspectra.sdr.VoiceCall(app.pocketspectra.sdr.VoiceMode.DMR, now - 120_000, now - 95_000, slot = 1, colorCode = 1, source = "2629876", target = "9"),
            app.pocketspectra.sdr.VoiceCall(app.pocketspectra.sdr.VoiceMode.DPMR, now - 300_000, now - 290_000, target = "0000001", source = "1234567"),
        ))
    }

    private fun shot(name: String, setup: () -> Unit = {}, content: @Composable () -> Unit) {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                PocketSpectraTheme { Box(Modifier.fillMaxSize().background(Bg)) { content() } }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(500)
        setup()
        compose.mainClock.advanceTimeBy(1500)
        captureScreenRoboImage("build/gallery/$dir/$name.png")
    }

    /** Lets the screen's background work arrive (real time, frame by frame) until [done], at most 5 s. */
    private fun untilShown(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < end) { Thread.sleep(10); compose.mainClock.advanceTimeByFrame() }
    }

    private fun app(tab: Int, name: String, fn: Function = Function.IDLE, setup: () -> Unit = {}) {
        demo(fn)
        Radio.prefs.lastTab = tab
        shot(name, setup = setup) { app.pocketspectra.App() }
    }

    @Test fun radio() = app(0, "g01_radio", Function.RADIO)
    @Test fun voiceDmr() = app(1, "g01e_voice_dmr", Function.DIGIVOICE)
    @Test fun radioTone() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(446_006_250, Demod.NFM, 12_500, 12_500, -70f))
        setFlow(Radio, "_tone", app.pocketspectra.sdr.ToneSetting(mode = 1, ctcss = 8))
        setFlow(Radio, "_toneHeard", app.pocketspectra.sdr.ToneHeard(ctcss = 12))
        shot("g01f_radio_ctcss") { app.pocketspectra.ui.ToneSquelchControls() }
    }
    @Test fun radioScan() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(118_800_000, Demod.AM, 8_330, 8_330, -60f))
        setFlow(Radio.scanner, "_state", ScanState(
            running = true, status = "Signal", current = ScanChannel(118_800_000, Demod.AM, 8_330, "Tower Stuttgart"), snr = 21f,
            channels = 2281, windows = 12, sweepMs = 4300, threshold = 7f,
            hits = listOf(ScanHit(118_800_000, "Tower Stuttgart", Demod.AM, 8_330, System.currentTimeMillis(), 24f, 5)),
        ))
        Radio.prefs.lastTab = 0
        shot("g02_radio_scanner") { app.pocketspectra.App() }
    }
    @Test fun radioScannerPanel() = app(0, "g03_radio_scanner_einstellungen", Function.RADIO) {
        setFlow(Radio.scanner, "_state", ScanState(
            falseAlarms = 14, carriers = setOf(145_350_000), locked = setOf(145_350_000),
            hits = listOf(
                ScanHit(145_500_000, "", Demod.NFM, 12_500, System.currentTimeMillis(), 18f, 3),
                ScanHit(145_350_000, "", Demod.NFM, 12_500, System.currentTimeMillis(), 30f, 2, carrier = true),
            ),
        ))
        compose.onNodeWithText("Scanner", substring = true).performClick()
    }
    @Test fun scannerPanelHits() {
        demo(Function.RADIO)
        setFlow(Radio.scanner, "_state", ScanState(
            falseAlarms = 14, carriers = setOf(145_350_000), locked = setOf(145_350_000),
            hits = listOf(
                ScanHit(145_500_000, "", Demod.NFM, 12_500, System.currentTimeMillis(), 18f, 3),
                ScanHit(145_350_000, "", Demod.NFM, 12_500, System.currentTimeMillis(), 30f, 2, carrier = true),
            ),
        ))
        shot("g03b_scanner_treffer") { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { app.pocketspectra.ui.ScannerPanel() } }
    }
    @Test fun memorySheet() { demo(); shot("g04_speicher") { app.pocketspectra.ui.MemorySheet(100_400_000) {} } }
    // AlertDialog + OutlinedTextField never becomes idle under Robolectric at phone sizes (test quirk only)
    @Test fun saveDialog() {
        if (androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().resources.configuration.screenWidthDp < 800) return
        demo(); shot("g05_speichern_dialog") { app.pocketspectra.ui.SaveMemoryDialog(145_500_000, "Allgemein") {} }
    }
    @Test fun keypad() { demo(); shot("g06_frequenz_eingabe") { app.pocketspectra.ui.FrequencyKeypadDialog(100_400_000, {}) {} } }
    @Test fun dab() = app(2, "g07_dab", Function.DAB)
    @Test fun adsb() = app(3, "g08_fluege", Function.ADSB)
    @Test fun ism() = app(1, "g09_433", Function.ISM)
    @Test fun ismAnalyze() {
        demo(Function.ISM)
        setFlow(Radio, "_ismAnalyze", true)
        Radio.prefs.lastTab = 1
        shot("g10_433_analyse") { app.pocketspectra.App() }
    }
    @Test fun pager() = app(1, "g11_digital_pager", Function.PAGER)
    @Test fun sstv() { demo(); shot("g12_sstv") { app.pocketspectra.ui.SstvScreen() } }
    // weather fax coming in: a synthetic chart, the left edge and slant sliders below it
    @Test fun fax() {
        demo(Function.FAX)
        val w = 905
        val h = 420
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val line = (0 until 6).any { k -> kotlin.math.abs(y - (40 + 60 * k + 18 * kotlin.math.sin(x / (50.0 + 12 * k) + k))) < 1.2 }
            val frame = x in 40..42 || x in w - 43..w - 41 || y in 6..8
            val front = kotlin.math.abs(x - 200 - 1.4 * y) < 1.6
            if (line || frame || front) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        setFlow(Radio.fax, "_live", android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap())
        setFlow(Radio.fax, "_status", app.pocketspectra.sdr.FaxStatus(app.pocketspectra.fax.FaxDecoder.RECEIVING, 840))
        setFlow(Radio.fax, "_level", 0.45f)
        shot("g12b_wetterfax") { app.pocketspectra.ui.FaxScreen() }
    }

    // RTTY coming in from the DWD: two tones in the tuning display, a weather report in the text
    @Test fun rtty() {
        demo(Function.RTTY)
        val n = app.pocketspectra.rtty.RttyDecoder.SPEC_BINS
        val spec = FloatArray(n) { i ->
            val hz = (i + 0.5) * app.pocketspectra.rtty.RttyDecoder.SPEC_SPAN / n - 900
            (3 + 25 * kotlin.math.exp(-(hz - 232) * (hz - 232) / 900.0) + 21 * kotlin.math.exp(-(hz + 218) * (hz + 218) / 900.0)).toFloat()
        }
        setFlow(Radio, "_rtty", app.pocketspectra.sdr.RttySettings())
        setFlow(Radio.rtty, "_tuning", app.pocketspectra.sdr.RttyTuning(spec, 775.0, 1232.0, 7.0, reversed = true, quality = 0.95f, open = true))
        setFlow(
            Radio.rtty, "_text",
            "RYRYRYRYRYRYRYRY\nZCZC\nFQEN50 EDZW 301200\nSEEWETTERBERICHT FUER NORD- UND OSTSEE\n" +
                "DEUTSCHE BUCHT: SUEDWEST 5, ZEITWEISE 6, SPAETER WEST 6 BIS 7. SEEGANG 2 METER.\nNNNN\n",
        )
        shot("g12c_rtty") { app.pocketspectra.ui.RttyScreen() }
    }

    // PSK31: three conversations side by side, the middle one tuned and read
    @Test fun psk() {
        demo(Function.PSK)
        val n = app.pocketspectra.rtty.AudioBaseband.SPEC_BINS
        val spec = FloatArray(n) { i ->
            val hz = (i + 0.5) * app.pocketspectra.rtty.AudioBaseband.SPEC_SPAN / n - 900
            fun peak(at: Int, db: Int) = db * kotlin.math.exp(-(hz - at) * (hz - at) / 900.0)
            (3 + peak(0, 24) + peak(-420, 15) + peak(385, 19)).toFloat()
        }
        setFlow(Radio, "_psk", app.pocketspectra.sdr.PskSettings())
        setFlow(Radio.psk, "_tuning", app.pocketspectra.sdr.PskTuning(spec, true, 3.0, 0.93f, true))
        setFlow(
            Radio.psk, "_text",
            "CQ CQ CQ de DL0XYZ DL0XYZ DL0XYZ pse k\nHB9XYZ de DL0XYZ = Guten Tag! UR RST 599 599,\nQTH Musterstadt (JN47), name is Max. 73\n",
        )
        shot("g12d_psk31") { app.pocketspectra.ui.PskScreen() }
    }

    // Olivia 8/250: eight tones, read although hardly above the noise
    @Test fun olivia() {
        demo(Function.OLIVIA)
        val n = app.pocketspectra.rtty.AudioBaseband.SPEC_BINS
        val spec = FloatArray(n) { i ->
            val hz = (i + 0.5) * app.pocketspectra.rtty.AudioBaseband.SPEC_SPAN / n - 900
            (3 + 1.5 * kotlin.math.sin(i * 2.1) + if (kotlin.math.abs(hz - 16) < 125) 9 + 3 * kotlin.math.cos((hz - 16) / 31.25 * 6.283) else 0.0).toFloat()
        }
        setFlow(Radio, "_olivia", app.pocketspectra.sdr.OliviaSettings())
        setFlow(Radio.olivia, "_tuning", app.pocketspectra.sdr.OliviaTuning(spec, 15.6, 0.61f, true))
        setFlow(Radio.olivia, "_text", "CQ CQ de DL0XYZ DL0XYZ pse k\nHB9XYZ de DL0XYZ = Guten Tag! QTH Musterstadt (JN47)\n")
        shot("g12s_olivia") { app.pocketspectra.ui.OliviaScreen() }
    }

    // Hellschreiber: a line and a half of Feld-Hell with a little noise, one letter column by column
    @Test fun hell() {
        demo(Function.HELL)
        val font = mapOf(
            'C' to " ### |#   #|#    |#    |#    |#   #| ### ", 'Q' to " ### |#   #|#   #|#   #|# # #|#  # | ## #",
            'D' to "#### |#   #|#   #|#   #|#   #|#   #|#### ", 'E' to "#####|#    |#    |#### |#    |#    |#####",
            'L' to "#    |#    |#    |#    |#    |#    |#####", '0' to " ### |#   #|#  ##|# # #|##  #|#   #| ### ",
            'X' to "#   #|#   #| # # |  #  | # # |#   #|#   #", 'Y' to "#   #|#   #| # # |  #  |  #  |  #  |  #  ",
            'Z' to "#####|    #|   # |  #  | #   |#    |#####", ' ' to "     |     |     |     |     |     |     ",
        )
        val rows = app.pocketspectra.rtty.HellDecoder.ROWS
        val rnd = java.util.Random(4)
        val cols = "CQ CQ CQ DE DL0XYZ DL0XYZ DL0XYZ CQ CQ DE DL0XYZ".flatMap { c ->
            val r = font.getValue(c).split("|")
            (-1..5).map { x -> ByteArray(rows) { y -> (if (x in 0..4 && r[6 - y / 4][x] == '#') 225 + rnd.nextInt(30) else rnd.nextInt(70)).toByte() } }
        }.fold(ByteArray(9)) { a, b -> a + b }.let { it.copyOf(it.size / rows * rows) }
        val lines = cols.toList().chunked(app.pocketspectra.sdr.HellLine.WIDTH * rows).mapIndexed { i, l -> app.pocketspectra.sdr.HellLine(i + 1L, l.toByteArray()) }
        val n = app.pocketspectra.rtty.AudioBaseband.SPEC_BINS
        val spec = FloatArray(n) { i ->
            val hz = (i + 0.5) * app.pocketspectra.rtty.AudioBaseband.SPEC_SPAN / n - 900
            (3 + 1.5 * kotlin.math.sin(i * 2.1) + 14 * kotlin.math.exp(-hz * hz / 12000) + 10 * kotlin.math.exp(-hz * hz / 200)).toFloat()
        }
        setFlow(Radio, "_hell", app.pocketspectra.sdr.HellSettings())
        setFlow(Radio.hell, "_tuning", app.pocketspectra.sdr.HellTuning(spec, 4.0, true))
        setFlow(Radio.hell, "_lines", lines)
        shot("g12t_hell") { app.pocketspectra.ui.HellScreen() }
    }

    // MFSK: a picture of Shortwave Radiogram coming in, two thirds there
    @Test fun mfsk() {
        demo(Function.MFSK)
        val n = app.pocketspectra.rtty.AudioBaseband.SPEC_BINS
        val spec = FloatArray(n) { i ->
            val hz = (i + 0.5) * app.pocketspectra.rtty.AudioBaseband.SPEC_SPAN / n - 900
            (3 + 1.5 * kotlin.math.sin(i * 2.1) + if (kotlin.math.abs(hz + 12) < 480) 17 + 3 * kotlin.math.cos((hz + 12) / 62.5 * 6.283) else 0.0).toFloat()
        }
        val w = 160
        val h = 120
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val hill = 78 - 26 * kotlin.math.sin(x / 26.0) - 7 * kotlin.math.sin(x / 7.0)
            when {
                y >= 82 -> 0
                (x - 118) * (x - 118) + (y - 24) * (y - 24) < 130 -> 0xFFFFE9A0.toInt()
                y > hill -> android.graphics.Color.rgb(30 + x / 4, 90 + y / 2, 60)
                else -> android.graphics.Color.rgb(90 + y, 140 + y / 2, 225 - y / 3)
            }
        }
        setFlow(Radio, "_mfsk", app.pocketspectra.sdr.MfskSettings(15_771_500L))
        setFlow(Radio.mfsk, "_tuning", app.pocketspectra.sdr.MfskTuning(spec, -12.0, 0.93f, true, 64, 937.5))
        setFlow(Radio.mfsk, "_live", app.pocketspectra.sdr.MfskPicture(android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap(), 82, h))
        setFlow(Radio.mfsk, "_text", "Welcome to the test programme\n\nThis picture shows a hill in the evening\n\nSending Pic:160x120C;")
        shot("g13c_mfsk") { app.pocketspectra.ui.MfskScreen() }
    }

    // Thor 16: 18 tones, the station's second text below
    @Test fun domino() {
        demo(Function.DOMINO)
        val n = app.pocketspectra.rtty.AudioBaseband.SPEC_BINS
        val spec = FloatArray(n) { i ->
            val hz = (i + 0.5) * app.pocketspectra.rtty.AudioBaseband.SPEC_SPAN / n - 900
            (3 + 1.5 * kotlin.math.sin(i * 2.1) + if (kotlin.math.abs(hz - 16) < 140) 12 + 3 * kotlin.math.cos((hz - 16) / 15.6 * 6.283) else 0.0).toFloat()
        }
        setFlow(Radio, "_domino", app.pocketspectra.sdr.DominoSettings(mode = app.pocketspectra.rtty.DominoDecoder.Mode.THOR_16))
        setFlow(Radio.domino, "_tuning", app.pocketspectra.sdr.DominoTuning(spec, 15.6, 0.72f, true, "DL0XYZ JN47 DL0XYZ JN47 "))
        setFlow(Radio.domino, "_text", "CQ CQ de DL0XYZ DL0XYZ pse k\nHB9XYZ de DL0XYZ = Guten Tag! QTH Musterstadt (JN47)\n")
        shot("g13d_domino") { app.pocketspectra.ui.DominoScreen() }
    }

    // MT63 1000 Hz wide: 64 carriers, a flat block in the spectrum
    @Test fun mt63() {
        demo(Function.MT63)
        val n = app.pocketspectra.rtty.AudioBaseband.SPEC_BINS
        val spec = FloatArray(n) { i ->
            val hz = (i + 0.5) * app.pocketspectra.rtty.Mt63Decoder.DISPLAY_SPAN / n - app.pocketspectra.rtty.Mt63Decoder.DISPLAY_SPAN / 2
            (3 + 1.5 * kotlin.math.sin(i * 2.1) + if (kotlin.math.abs(hz - 12) < 500) 14 + 2 * kotlin.math.cos(i * 1.3) else 0.0).toFloat()
        }
        setFlow(Radio, "_mt63", app.pocketspectra.sdr.Mt63Settings())
        setFlow(Radio.mt63, "_tuning", app.pocketspectra.sdr.Mt63Tuning(spec, 12.0, 0.78f, true))
        setFlow(Radio.mt63, "_text", "CQ CQ de DL0XYZ DL0XYZ pse k\nHB9XYZ de DL0XYZ = Guten Tag! QTH Musterstadt (JN47)\n")
        shot("g13e_mt63") { app.pocketspectra.ui.Mt63Screen() }
    }

    // NAVTEX: a warning received whole, a forecast with two unreadable characters and no end
    @Test fun navtex() {
        demo(Function.NAVTEX)
        val n = app.pocketspectra.rtty.AudioBaseband.SPEC_BINS
        val spec = FloatArray(n) { i ->
            val hz = (i + 0.5) * app.pocketspectra.rtty.AudioBaseband.SPEC_SPAN / n - 900
            (3 + 22 * kotlin.math.exp(-(hz - 85) * (hz - 85) / 900.0) + 20 * kotlin.math.exp(-(hz + 85) * (hz + 85) / 900.0)).toFloat()
        }
        setFlow(Radio, "_navtexFreq", 518_000L)
        setFlow(Radio.navtex, "_tuning", app.pocketspectra.sdr.NavtexTuning(spec, true, 2.0, 0.97f, true))
        val t = System.currentTimeMillis() - 15 * 60_000L
        setFlow(
            Radio.navtex, "_messages",
            listOf(
                app.pocketspectra.sdr.NavtexMessage(t, 518_000L, 'S', 'A', "47", "301130 UTC DEC 26\nGERMAN BIGHT. NAVIGATIONAL WARNING NO. 512\nLIGHTBUOY 'E3' 54-04.5N 007-25.8E UNLIT.", true),
                app.pocketspectra.sdr.NavtexMessage(t - 240_000L, 518_000L, 'S', 'E', "12", "WEATHER FORECAST NORTH SEA\nFISHER: SOUTHWEST 6 TO 7, SHO*ER SQUALLS, SEA 3 ME*RE.", false),
            ),
        )
        shot("g12e_navtex") { app.pocketspectra.ui.NavtexScreen() }
    }
    // DCF77 on the day summer time begins: time confirmed, change announced, minute half read, one unclear second
    @Test fun dcf77() {
        demo(Function.DCF77)
        val m = app.pocketspectra.timecode.Dcf77Code.decode(app.pocketspectra.timecode.dcf77Bits(2026, 3, 29, 1, 47, a1 = true), 59)!!
        val cells = app.pocketspectra.timecode.dcf77Bits(2026, 3, 29, 1, 48, a1 = true).copyOf(37)
        val q = FloatArray(37) { if (it == 9) 0.2f else 0.9f }
        setFlow(
            Radio.dcf77, "_state",
            app.pocketspectra.sdr.Dcf77State(
                running = true, carrier = true, offsetHz = -12.0, snrDb = 24.0, locked = true, lowLevel = 0.16, minuteSync = true,
                cells = cells, quality = q, confirmed = m, utcMs = m.utcMillis() + 37_400, wallMs = System.currentTimeMillis(), sinceConfirmed = 0, phoneDiffMs = -300,
            ),
        )
        shot("g12d_dcf77") { app.pocketspectra.ui.Dcf77Screen() }
    }
    // just started on a stick without long wave: hint, no time yet, second clock still searching
    @Test fun dcf77Searching() {
        demo(Function.DCF77)
        setFlow(Radio, "_device", DeviceState.Connected("RTL-SDR Blog V3", listOf(0, 90, 200, 496)))
        setFlow(Radio.dcf77, "_state", app.pocketspectra.sdr.Dcf77State(running = true, carrier = true, offsetHz = 31.0, snrDb = 9.0))
        shot("g12e_dcf77_sucht") { app.pocketspectra.ui.Dcf77Screen() }
    }
    // TETRA network display: the tuned carrier's quality with its history, a cell with its announced
    // parameters and security class, and two cells in the list: one on its main and a secondary
    // carrier, one received only on a secondary carrier (its main carrier marked as not received)
    @Test fun tetra() {
        demo(Function.TETRA)
        val now = System.currentTimeMillis()
        setFlow(Radio.tetra, "_cell", app.pocketspectra.sdr.TetraCell(
            true, 262, 1001, 17, 3, 0, 1, 2, true, 1, 18, 42, true, 392_512_500, 4711, 0xEE2, 2, 5, false, 0x1234,
            band = 3, carrier = 3700, offset = 3, duplex = 0, secondaryCch = 1, accessParam = 7, dlTimeout = 2,
            extServices = true, authRequired = true, class1 = false, class3 = true,
        ))
        setFlow(Radio.tetra, "_stats", app.pocketspectra.sdr.TetraStats(
            12, 240, 3, 2100, true, 140, 0.93f, "BTTT", burstSlots = 2104, syncDue = 12, syncHit = 12, bschBlocks = 13, bschBad = 1, bnchBlocks = 12, bnchBad = 2, evm = 0.046f,
        ))
        setFlow(Radio.tetra, "_quality", List(40) { i ->
            app.pocketspectra.sdr.TetraQuality(
                now - (40 - i) * 2_000L, levelDb = -38f - 3f * kotlin.math.sin(i / 5f), snrDb = 27f + 2f * kotlin.math.cos(i / 4f),
                evm = 0.04f + 0.012f * kotlin.math.sin(i / 3f).let { it * it }, burstRate = 1f, syncRate = if (i == 23) 0.5f else 1f, crcRate = 0f,
            )
        })
        setFlow(Radio.tetra, "_seen", listOf(
            app.pocketspectra.sdr.TetraSeen(262, 1001, 17, 4711, 392_512_500, 392_512_500, true, now - 60_000, now, -38.2f, 0.046f, 1f),
            app.pocketspectra.sdr.TetraSeen(262, 1001, 17, 4711, 392_637_500, 392_512_500, true, now - 240_000, now - 200_000, -51.5f, 0.081f, 1f),
            app.pocketspectra.sdr.TetraSeen(262, 1001, 21, 4702, 391_062_500, 391_037_500, true, now - 600_000, now - 420_000, -63.0f, 0.142f, 0.5f),
        ))
        setFlow(Radio, "_tetraFreq", 392_512_500L)
        shot("g12f_tetra") { app.pocketspectra.ui.TetraScreen() }
    }
    // Tetrapol network display: a cell from D_SYSTEM_INFO and two cells in the list
    @Test fun tetrapol() {
        demo(Function.TETRAPOL)
        val now = System.currentTimeMillis()
        setFlow(Radio.tetrapol, "_cell", app.pocketspectra.sdr.TetrapolCell(
            valid = true, countryCode = 18, network = 3, version = 1, laMode = 2, locId = 21, bnId = 7, rswId = 5, bsId = 33, cellBn = 0x7A3,
            pwrTxAdjust = 6, rxlevAccess = 3, systemTime = 200, minRegClass = 2, minServiceClass = 1, superframeCpt = 1234, simulcast = true, scr = 67,
        ))
        setFlow(Radio.tetrapol, "_stats", app.pocketspectra.sdr.TetrapolStats(1500, 1498, 14, 1, listOf(9, 30, 60, 1380, 0), 56, true, true, -180))
        setFlow(Radio.tetrapol, "_seen", listOf(
            app.pocketspectra.sdr.TetrapolSeen(18, 3, 7, 5, 33, "21", 380_012_500, now - 60_000, now),
            app.pocketspectra.sdr.TetrapolSeen(18, 3, 7, 4, 12, "20", 380_437_500, now - 600_000, now - 420_000),
        ))
        setFlow(Radio, "_tetrapolFreq", 380_012_500L)
        shot("g12g_tetrapol") { app.pocketspectra.ui.TetrapolScreen() }
    }
    // P25 network display: a control channel with its site, channel plan and neighbours
    @Test fun p25() {
        demo(Function.P25)
        val now = System.currentTimeMillis()
        setFlow(Radio.p25, "_site", app.pocketspectra.sdr.P25Site(
            valid = true, nac = 0x293, wacn = 0xBEE07, sysid = 0x3A1, lra = 0x12, channel = 0x1123, ssc = 0x70, rfss = 4, site = 17, netActive = true,
            svcAvail = 0x0C6C00, svcSupp = 0x0C7C00, prio = 1, ccHz = 852_825_000,
            plan = listOf(
                app.pocketspectra.sdr.P25Iden(1, 0x3D, 851_006_250, -45_000_000, 6250, 12500, 1, false),
                app.pocketspectra.sdr.P25Iden(3, 0x33, 406_000_000, 9_000_000, 6250, 12500, 2, true),
            ),
            neighbours = listOf(app.pocketspectra.sdr.P25Neighbour(0x3A1, 4, 21, 0x12, 0x1155, 0x70, 3, 852_756_250)),
        ))
        setFlow(Radio.p25, "_stats", app.pocketspectra.sdr.P25Stats(620, 618, listOf(0, 0, 0, 620, 0, 0), 1860, 3, 1240, listOf(520, 70, 27), true, false, -29))
        setFlow(Radio.p25, "_seen", listOf(app.pocketspectra.sdr.P25Seen(0x293, 0xBEE07, 0x3A1, 4, 17, 852_825_000, now - 60_000, now)))
        setFlow(Radio, "_p25Freq", 852_825_000L)
        shot("g12h_p25") { app.pocketspectra.ui.P25Screen() }
    }
    // MPT1327: a locked control channel with its system identity code and message counts
    @Test fun mpt1327() {
        demo(Function.MPT1327)
        setFlow(Radio.mpt1327, "_stats", app.pocketspectra.sdr.Mpt1327Stats(
            locked = true, channel = app.pocketspectra.sdr.Mpt1327Channel.CONTROL, sys = 0x2B5C, syncs = 1, good = 2412, bad = 9,
            systemCodewords = 1160, dataCodewords = 64, messages = listOf(38, 1012, 41, 22, 0, 31, 12, 0, 6, 0, 0, 3, 0, 0),
        ))
        setFlow(Radio, "_mpt1327Freq", 170_012_500L)
        shot("g12i_mpt1327") { app.pocketspectra.ui.Mpt1327Screen() }
    }
    // HDLC 4800: a recognised channel with a frame every 60 ms, counts only
    @Test fun hdlc4800() {
        demo(Function.HDLC4800)
        setFlow(Radio.hdlc4800, "_stats", app.pocketspectra.sdr.Hdlc4800Stats(
            recognised = true, modulation = app.pocketspectra.sdr.Hdlc4800Modulation.PHASE, frames = 1926, perSecond = 16.1f,
            minOctets = 7, maxOctets = 34, gridMs = 60.0f, snrDb = 31.2f, minSnrDb = 27.0f, maxSnrDb = 35.6f,
            lengths = List(app.pocketspectra.sdr.Hdlc4800Stats.LENGTH_BINS) { when (it) { 7 -> 11L; 10 -> 1755L; 17 -> 78L; 34 -> 74L; else -> 0L } },
        ))
        setFlow(Radio, "_hdlc4800Freq", 424_012_500L)
        shot("g12j_hdlc4800") { app.pocketspectra.ui.Hdlc4800Screen() }
    }
    // BPSK telemetry: the values of a frame received from AO-73, a message and AX.25 frames of others
    @Test fun satTelemetry() {
        demo(Function.SATTLM)
        val frame = java.io.File("../tests/bpsk/ao73.txt").readText().substringAfter("\n=\n").filterNot { it.isWhitespace() }
        fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it) }
        val message = ByteArray(256).also { it[0] = (0xC0 or 17).toByte(); it[1] = 0x10; "Greetings to all radio amateurs from space!".toByteArray().copyInto(it, 56) }
        val r = app.pocketspectra.sdr.SatTlmRunner(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        r.handle("F 0 " + hex(message), 1_790_000_000_000)
        r.handle("F 2 $frame", 1_790_000_005_000)
        setFlow(Radio.satTlm, "_frames", r.frames.value)
        setFlow(Radio.satTlm, "_state", app.pocketspectra.sdr.SatTlmState(0.82f, -340))
        setFlow(Radio, "_satTlm", app.pocketspectra.sdr.SatTlmSettings())
        shot("g12v_sat_telemetrie") { app.pocketspectra.ui.SatTelemetryScreen() }
    }
    // Wireless M-Bus: smart meters recognised, counts only
    @Test fun wmbus() {
        demo(Function.WMBUS)
        setFlow(Radio.wmbus, "_stats", app.pocketspectra.sdr.WmbusStats(
            recognised = true, synced = 183, good = 171, modeT = 164, modeC = 7, perSecond = 0.18f, snrDb = 21.4f, minSnrDb = 9.8f, maxSnrDb = 33.0f,
        ))
        shot("g12k_wmbus") { app.pocketspectra.ui.WmbusScreen() }
    }
    // Iridium: bursts on the 90 ms frame grid, counts only
    @Test fun iridium() {
        demo(Function.IRIDIUM)
        setFlow(Radio.iridium, "_stats", app.pocketspectra.sdr.IridiumStats(
            recognised = true, bursts = 412, onGrid = 396, other = 23, perSecond = 1.37f, channels = 4, gridFit = 0.96f, rasterFit = 0.93f,
            rasterOffsetHz = 12_400f, rasterOffset2Hz = -20_100f, lastLengthMs = 20.3f, lastWidthHz = 32_800f, snrDb = 9.6f, minSnrDb = 4.8f, maxSnrDb = 18.2f,
        ))
        shot("g12l_iridium") { app.pocketspectra.ui.IridiumScreen() }
    }
    // LoRa: Meshtastic and MeshCore at once, the lists as the runner builds them from the engine's records
    private fun loraDemo() {
        demo(Function.LORA)
        fun rec(hex: String, sync: Int, set: String, snr: String) = "${set.replace(',', '\u001f')}\u001f1\u001f$sync\u001f1\u001f$snr\u001f120\u001f$hex"
        val v = app.pocketspectra.mesh.MeshVectors
        val mt = "869525000,250000,11"
        val mc = "869618000,62500,8"
        Radio.lora.clear()
        setFlow(Radio.lora, "_stats", app.pocketspectra.sdr.LoraStats())
        Radio.lora.handle(listOf(
            "31\u001f30\u001f27\u001f2", rec(v.MT_NODE, 0x2B, mt, "-4.2"), rec(v.MT_POSITION, 0x2B, mt, "-4.0"), rec(v.MT_TELEMETRY, 0x2B, mt, "-5.1"),
            rec(v.MC_ADVERT, 0x12, mc, "6.3"), rec(v.MT_TEXT, 0x2B, mt, "-4.4"), rec(v.MC_DIRECT, 0x12, mc, "3.0"), rec(v.MC_PUBLIC, 0x12, mc, "5.8"),
        ).joinToString("\u001e"), 1_790_000_000_000)
    }
    @Test fun lora() { loraDemo(); shot("g12n_lora") { app.pocketspectra.ui.LoraScreen() } }
    @Test fun loraNodes() { loraDemo(); shot("g12o_lora_geraete", { compose.onNodeWithText("Geräte").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.mainClock.advanceTimeByFrame(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }) { app.pocketspectra.ui.LoraScreen() } }
    @Test fun loraPackets() { loraDemo(); shot("g12p_lora_pakete", { compose.onNodeWithText("Pakete").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.mainClock.advanceTimeByFrame(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }) { app.pocketspectra.ui.LoraScreen() } }
    @Test fun loraChannels() { loraDemo(); shot("g12q_lora_kanaele", { compose.onNodeWithText("Kanäle").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.mainClock.advanceTimeByFrame(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }) { app.pocketspectra.ui.LoraScreen() } }
    @Test fun loraMap() { loraDemo(); shot("g12r_lora_karte", { compose.onNodeWithText("Karte").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.mainClock.advanceTimeByFrame(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }) { app.pocketspectra.ui.LoraScreen() } }
    // DECT band occupancy on a rad1o: counts only (busy slots, share of time, level per carrier)
    @Test fun dect() {
        demo(Function.DECT)
        setFlow(Radio, "_device", DeviceState.Connected("rad1o", (0..116 step 2).map { it * 10 }, hackRf = true))
        val busy = listOf(0.074f, 0.037f, 0f, 0.002f, 0.11f, 0.037f, 0f, 0f, 0.037f, 0f)
        val slots = listOf(2f, 1f, 0f, 0f, 3f, 1f, 0f, 0f, 1f, 0f)
        setFlow(Radio.dect, "_stats", app.pocketspectra.sdr.DectStats(
            carriers = List(10) { c ->
                app.pocketspectra.sdr.DectCarrier(c, frames = 480, slotsPerFrame = slots[c], maxSlots = slots[c].toInt() + 1, busyShare = busy[c], busyShareAll = busy[c],
                    levelDbfs = if (slots[c] > 0) -22f - 4 * c else null, floorDbfs = -49f)
            },
            sweeps = 24,
            history = listOf(7f, 8f, 8f, 9f, 8f, 7f, 7f, 8f, 10f, 9f, 8f, 8f),
        ))
        shot("g12m_dect") { app.pocketspectra.ui.DectScreen() }
    }
    // DVB-S2 with an MPEG-2 picture (the phone's decoder draws no picture in a test)
    @Test fun dvbS2() {
        demo(Function.DVBS)
        val bars = intArrayOf(0xFFFFFF, 0xBFBF00, 0x00BFBF, 0x00BF00, 0xBF00BF, 0xBF0000, 0x0000BF, 0x000000)
        val px = IntArray(720 * 576) { i -> val x = i % 720; val y = i / 720; 0xFF000000.toInt() or (if (y < 400) bars[x / 90] else (x / 90 * 36).let { (it shl 16) or (it shl 8) or it }) }
        setFlow(Radio.ts, "_picture", android.graphics.Bitmap.createBitmap(px, 720, 576, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap())
        val a = app.pocketspectra.sdr.TsService(1, "Testbild HD", "Relais", false, "MPEG-2", "AAC")
        setFlow(Radio.ts, "_info", app.pocketspectra.sdr.TsInfo(packets = 9000, bitrate = 1_480_000, service = 1, video = "MPEG-2", width = 720, height = 576, parW = 64, parH = 45, fps = 25f, audio = "AAC", audioRate = 48000, channels = 2, services = listOf(a, a.copy(id = 2, name = "Info"))))
        setFlow(Radio.dvbs, "_stats", app.pocketspectra.sdr.DvbsStats(phase = app.pocketspectra.sdr.DvbsPhase.LOCKED, standard = 2, mode = "8PSK 3/4", pilots = true, rolloff = 20, symbolRate = 666_000, offsetHz = 520_300, merDb = 11.4f, marginDb = 3.5f, frames = 812, kind = 1, bitrate = 1_480_000))
        val r = java.util.Random(3)
        setFlow(Radio.dvbs, "_points", FloatArray(800).also { p -> for (i in 0 until 400) { val w = Math.PI / 4 * (i % 8); p[2 * i] = (Math.cos(w) + 0.1 * r.nextGaussian()).toFloat(); p[2 * i + 1] = (Math.sin(w) + 0.1 * r.nextGaussian()).toFloat() } })
        shot("g13m_dvb_s2") { app.pocketspectra.ui.DvbsScreen() }
    }

    // DVB-T channel with a HackRF; the stream's picture comes from the phone's decoder, not in a test
    @Test fun dvbt() {
        demo(Function.DVBT)
        setFlow(Radio, "_device", DeviceState.Connected("HackRF One", (0..116 step 2).map { it * 10 }, hackRf = true))
        setFlow(Radio, "_dvbtSettings", app.pocketspectra.sdr.DvbtSettings(app.pocketspectra.sdr.DvbtSettings.channelHz(36)))
        val a = app.pocketspectra.sdr.TsService(1, "Testkanal 1", "Testsender", false, "H.264", "AAC")
        setFlow(Radio.ts, "_info", app.pocketspectra.sdr.TsInfo(packets = 90000, bitrate = 19_910_000, service = 1, video = "H.264", width = 1280, height = 720, parW = 1, parH = 1, fps = 50f, audio = "AAC", audioRate = 48000, channels = 2, services = listOf(a, a.copy(id = 2, name = "Testkanal 2"))))
        setFlow(Radio.dvbt, "_stats", app.pocketspectra.sdr.DvbtStats(3, 8192, 8, 6, 0, 1, 0, 4711, 24.6f, -1250, 3.5f, 28f, 90000, 3, 512))
        shot("g13l_dvb_t") { app.pocketspectra.ui.DvbtScreen() }
    }

    // DVB-T2 channel with two streams, with a HackRF
    @Test fun dvbt2() {
        demo(Function.DVBT2)
        setFlow(Radio, "_device", DeviceState.Connected("HackRF One", (0..116 step 2).map { it * 10 }, hackRf = true))
        setFlow(Radio, "_dvbt2Settings", app.pocketspectra.sdr.Dvbt2Settings(app.pocketspectra.sdr.DvbtSettings.channelHz(36)))
        val a = app.pocketspectra.sdr.TsService(1, "Testkanal HD", "Testsender", false, "H.265", "AAC")
        setFlow(Radio.ts, "_info", app.pocketspectra.sdr.TsInfo(packets = 90000, bitrate = 22_400_000, service = 1, video = "H.265", width = 1920, height = 1080, parW = 1, parH = 1, fps = 50f, audio = "AAC", audioRate = 48000, channels = 2, services = listOf(a, a.copy(id = 2, name = "Testkanal 2 HD"))))
        val plps = listOf(app.pocketspectra.sdr.Dvbt2Plp(0, 1, "64QAM", "2/3"), app.pocketspectra.sdr.Dvbt2Plp(1, 2, "QPSK", "1/2"))
        setFlow(Radio.dvbt2, "_stats", app.pocketspectra.sdr.Dvbt2Stats(3, 32768, "1/16", 2, true, cell = 4711, network = 12290, snrDb = 21.4f, offsetHz = -1250, echoUs = 31f, blocks = 90000, bad = 3, bitrate = 22_400_000, plp = 0, plps = plps))
        shot("g13o_dvb_t2") { app.pocketspectra.ui.Dvbt2Screen() }
    }

    // television with a HackRF: colour bars and grey steps, as the test transmitter sends them
    @Test fun television() {
        demo(Function.TV)
        setFlow(Radio, "_device", DeviceState.Connected("HackRF One", (0..116 step 2).map { it * 10 }, hackRf = true))
        val bars = intArrayOf(0xFFFFFF, 0xBFBF00, 0x00BFBF, 0x00BF00, 0xBF00BF, 0xBF0000, 0x0000BF, 0x000000)
        val px = IntArray(720 * 576) { i -> val x = i % 720; val y = i / 720; 0xFF000000.toInt() or (if (y < 400) bars[x / 90] else (x / 90 * 36).let { (it shl 16) or (it shl 8) or it }) }
        val bmp = android.graphics.Bitmap.createBitmap(px, 720, 576, android.graphics.Bitmap.Config.ARGB_8888)
        setFlow(Radio.tv, "_picture", app.pocketspectra.sdr.TvPicture(bmp.asImageBitmap(), 576))
        setFlow(Radio.tv, "_stats", app.pocketspectra.sdr.TvStats(lines = 625, picture = true, colour = app.pocketspectra.sdr.TvColour.PAL, interlaced = true, snrDb = 34f, pictures = 812, soundHz = 5_500_000))
        shot("g13k_analog_tv") { app.pocketspectra.ui.TvScreen() }
    }
    @Test fun satellites() { demo(); shot("g13_satelliten") { app.pocketspectra.ui.SatelliteScreen() } }
    @Test fun ais() { demo(Function.AIS); shot("g14_ais") { app.pocketspectra.ui.AisScreen() } }
    // own-position button while the one current position is being determined, with the dot of the last fix
    @Test fun aisOwnPosition() {
        demo(Function.AIS)
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = ctx.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
        val shadow = org.robolectric.Shadows.shadowOf(lm)
        shadow.setProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER, true)
        shadow.setLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER, android.location.Location(android.location.LocationManager.NETWORK_PROVIDER).apply {
            latitude = 47.63; longitude = 9.22; accuracy = 900f; time = System.currentTimeMillis() - 60_000
        })
        try {
            shot("g14b_ais_standort", setup = { compose.onNodeWithContentDescription("Zum eigenen Standort").performClick() }) { app.pocketspectra.ui.AisScreen() }
            check(compose.onAllNodesWithContentDescription("Standort wird bestimmt …").fetchSemanticsNodes().isNotEmpty()) { "own position: no pending state" }
        } finally {
            app.pocketspectra.ui.OwnPosition.fix.value = null
        }
    }
    @Test fun acars() { demo(Function.ACARS); shot("g15_acars") { app.pocketspectra.ui.AcarsScreen() } }
    @Test fun aprs() { demo(Function.APRS); shot("g15b_aprs") { app.pocketspectra.ui.AprsScreen() } }
    @Test fun aprsInFrame() { demo(Function.APRS); shot("g15b_aprs_rahmen") { app.pocketspectra.ui.DigitalScreen() ; app.pocketspectra.ui.DigitalNav.select("APRS") } }
    // packet monitor at 9600 Bd: APRS, a connection (SABM, UA, I, RR) and NET/ROM
    @Test fun aprsMonitor() {
        demo(Function.APRS)
        setFlow(Radio, "_aprsBaud", 9600)
        setFlow(Radio, "_aprsFreq", 432_500_000L)
        Radio.aprs.clearFrames()
        fun addr(call: String, ssid: Int = 0, flag: Boolean = false, last: Boolean = false) =
            (call.padEnd(6).map { it.code shl 1 } + (0x60 or (if (flag) 0x80 else 0) or (ssid shl 1) or (if (last) 1 else 0))).joinToString("") { "%02X".format(it) }
        fun hex(t: String) = t.toByteArray().joinToString("") { "%02X".format(it) }
        listOf(
            addr("APRS") + addr("DL1ABC", 9) + addr("DB0XYZ", 0, true) + addr("WIDE2", 1, last = true) + "03F0" + hex("!4846.50N/00911.20E>088/036/A=001234 unterwegs nach Ulm"),
            addr("DB0XYZ", 7, true) + addr("DO1WX", last = true) + "3F",
            addr("DO1WX", 0, true) + addr("DB0XYZ", 7, last = true) + "73",
            addr("DO1WX", 0, true) + addr("DB0XYZ", 7, last = true) + "00F0" + hex("Willkommen bei DB0XYZ, Mailbox Stuttgart\r"),
            addr("DB0XYZ", 7) + addr("DO1WX", 0, true, last = true) + "31",
            addr("NODES") + addr("DB0XYZ", 2, last = true) + "03CF" + "FF" + hex("STGT") + "8E0412AA00FE",
        ).forEach { Radio.aprs.handleFrame(it) }
        // the list itself (in the app it is pulled up over the map)
        val frames = Radio.aprs.frames.value
        shot("g15g_aprs_pakete") {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().padding(12.dp)) {
                app.pocketspectra.ui.PacketMonitor(frames, paused = false, active = true, baud = 9600)
            }
        }
    }
    /** Packet monitor at 1200 Bd: plain frames beside FX.25 and IL2P with their corrections. */
    @Test fun aprsPacketsWithFec() {
        demo(Function.APRS)
        Radio.aprs.clearFrames()
        fun addr(call: String, ssid: Int = 0, last: Boolean = false) =
            (call.padEnd(6).map { it.code shl 1 } + (0x60 or (ssid shl 1) or (if (last) 1 else 0))).joinToString("") { "%02X".format(it) }
        fun hex(s: String) = s.toByteArray().joinToString("") { "%02X".format(it) }
        Radio.aprs.handleLine("APRS: DL1ABC-9>APRS,WIDE1-1:!4903.50N/07201.75W-Test 123")
        Radio.aprs.handleFrame(addr("APRS") + addr("HB9XYZ", 7) + addr("WIDE1", 1, last = true) + "03F0" + hex("!4708.25N/00827.10E>FX.25") + " F 5", 1200)
        Radio.aprs.handleFrame(addr("DB0XYZ", 7) + addr("DO1WX", last = true) + "00F0" + hex("Hallo Mailbox\r") + " C 1", 1200)
        Radio.aprs.handleFrame(addr("APRS") + addr("N0CALL", 9, last = true) + "03F0" + hex(">IL2P ohne CRC") + " I 0", 1200)
        val frames = Radio.aprs.frames.value
        shot("g13b_pakete_fehlerkorrektur") {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().padding(12.dp)) {
                app.pocketspectra.ui.PacketMonitor(frames, paused = false, active = true, baud = 1200)
            }
        }
    }
    @Test fun sonde() { demo(Function.SONDE); shot("g15c_sonden") { app.pocketspectra.ui.SondeScreen() } }
    // below the open spectrum the map is reached by scrolling the screen
    @Test fun sondeInFrame() { demo(Function.SONDE); shot("g15c_sonden_rahmen") { app.pocketspectra.ui.DigitalScreen() ; app.pocketspectra.ui.DigitalNav.select("SONDE") } }
    // frequency search running: status line, a sonde found earlier and a carrier it could not decode
    @Test fun sondeSearch() {
        demo(Function.SONDE)
        Radio.sonde.clear()
        val now = System.currentTimeMillis()
        setFlow(
            Radio.sondeScanner, "_state",
            app.pocketspectra.sdr.ScanState(
                running = true, status = "Suche 402,000 MHz – 403,020 MHz", channels = 598, windows = 7, window = 3,
                hits = listOf(
                    app.pocketspectra.sdr.ScanHit(401_500_000, "", Demod.NFM, 15_000, now - 4_000, 14f, 1, unverified = true),
                    app.pocketspectra.sdr.ScanHit(403_000_000, "", Demod.NFM, 15_000, now - 95_000, 21f, 1, offsetHz = 3200),
                ),
            ),
        )
        shot("g15h_sonden_suche") { app.pocketspectra.ui.SondeScreen() }
    }
    @Test fun vdl2() { demo(Function.VDL2); shot("g15d_vdl2") { app.pocketspectra.ui.Vdl2Screen() } }
    @Test fun msk144() {
        demo()  // nothing runs yet: another mode would start the receiver
        val old = Radio.ft8Freq.value
        Radio.setFt8(144_360_000, app.pocketspectra.sdr.Ft8Mode.MSK144)
        demo(Function.FT8)
        Radio.ft8.clear()
        Radio.ft8.mode = app.pocketspectra.sdr.Ft8Mode.MSK144
        val now = System.currentTimeMillis()
        val t = now - now % 15_000 - 45_000
        Radio.ft8.handle("$t\n6|3.4|1502|CQ OE3KAB JN88\n")
        Radio.ft8.handle("${t + 15_000}\n-2|1.2|1548|OE3KAB DL1ABC JN48\n")
        Radio.ft8.handle("${t + 15_000}\n9|11.8|1547|OE3KAB DL1ABC JN48\n3|12.1|1455|CQ SM5ABC JO89\n")
        Radio.ft8.handle("${t + 30_000}\n12|0.7|1501|DL1ABC OE3KAB R+06\n1|8.9|1503|<DL1ABC OE3KAB> R+06\n")
        try {
            shot("g13g_msk144") { app.pocketspectra.ui.Ft8Screen() }
        } finally {
            demo()
            Radio.setFt8(old, app.pocketspectra.sdr.Ft8Mode.FT8)
            Radio.ft8.mode = app.pocketspectra.sdr.Ft8Mode.FT8
        }
    }
    @Test fun ft8() { demo(Function.FT8); shot("g15h_ft8") { app.pocketspectra.ui.Ft8Screen() } }
    @Test fun js8() {
        demo()  // nothing runs yet: another mode would start the receiver
        val old = Radio.ft8Freq.value
        Radio.setFt8(14_078_000, app.pocketspectra.sdr.Ft8Mode.JS8)
        demo(Function.FT8)
        Radio.ft8.clear()
        Radio.ft8.mode = app.pocketspectra.sdr.Ft8Mode.JS8
        // the frames of tests/js8/vectors.txt: a CQ, a heartbeat, a message that is still going on, a report
        val now = System.currentTimeMillis()
        val t = now - now % 30_000 - 60_000
        val frames = listOf(
            "-8|0.1|1012|0|$t|3|28oNoLcavU9e", "-17|0.3|640|4|$t|3|28oNoLcauU9e", "-11|0.1|1480|0|$t|1|QtdONEf2YxO0",
            "-12|0.1|1480|0|${t + 15_000}|0|tYuNFwY6zAqF", "-12|0.1|1481|0|${t + 30_000}|0|sk1wD8PiA6eV", "-3|0.0|1890|2|${t + 36_000}|3|RgGekhUTXTaJ",
        )
        Radio.ft8.handle("$t\n" + frames.joinToString("\n"))
        try {
            shot("g12u_js8") { app.pocketspectra.ui.Ft8Screen() }
        } finally {
            demo()
            Radio.setFt8(old, app.pocketspectra.sdr.Ft8Mode.FT8)
            Radio.ft8.mode = app.pocketspectra.sdr.Ft8Mode.FT8
        }
    }
    @Test fun q65() {
        demo()  // nothing runs yet: another mode would start the receiver
        val old = Radio.ft8Freq.value to Radio.q65.value
        Radio.setFt8(144_116_000, app.pocketspectra.sdr.Ft8Mode.Q65)
        Radio.setQ65(app.pocketspectra.sdr.Q65Setup(60, 'B'))
        demo(Function.FT8)
        Radio.ft8.clear()
        Radio.ft8.mode = app.pocketspectra.sdr.Ft8Mode.Q65
        val now = System.currentTimeMillis()
        val t = now - now % 60_000 - 180_000
        Radio.ft8.handle("$t\n-22|2.5|1012|1|CQ DL1ABC JN48\n")
        Radio.ft8.handle("${t + 60_000}\n-24|2.6|1015|1|DL1ABC HB9XYZ JN47\n-19|0.2|1690|1|CQ OE3KAB JN88\n")
        Radio.ft8.handle("${t + 120_000}\n-28|2.5|1012|3|HB9XYZ DL1ABC -24\n")
        try {
            shot("g13f_q65") { app.pocketspectra.ui.Ft8Screen() }
        } finally {
            demo()
            Radio.setFt8(old.first, app.pocketspectra.sdr.Ft8Mode.FT8)
            Radio.setQ65(old.second)
            Radio.ft8.mode = app.pocketspectra.sdr.Ft8Mode.FT8
        }
    }
    @Test fun fst4() {
        demo()  // nothing runs yet: another mode would start the receiver
        val old = Radio.ft8Freq.value
        val m = app.pocketspectra.sdr.Ft8Mode.FST4W
        Radio.setFt8(474_200, m)
        Radio.setFt8Period(1800)
        demo(Function.FT8)
        Radio.ft8.clear()
        Radio.ft8.mode = m
        val t = m.slotStart(System.currentTimeMillis(), 1800)
        Radio.ft8.handle("${t - 3_600_000}\n-41|0.3|1433|DL0HOT JO60 30\n-29|0.1|1502|HB9XYZ/P 23\n")
        Radio.ft8.handle("${t - 1_800_000}\n-44|0.3|1433|DL0HOT JO60 30\n-37|0.2|1467|G4ABC IO91 37\n-22|0.0|1511|<HB9XYZ/P> JN47EK\n")
        try {
            shot("g13h_fst4") { app.pocketspectra.ui.Ft8Screen() }
        } finally {
            demo()
            Radio.setFt8Period(120)
            Radio.setFt8(old, app.pocketspectra.sdr.Ft8Mode.FT8)
            Radio.ft8.mode = app.pocketspectra.sdr.Ft8Mode.FT8
        }
    }
    @Test fun digitalVoice() { demo(Function.DIGIVOICE); shot("g15e_dmr") { app.pocketspectra.ui.DigitalVoiceScreen() } }
    private fun signallingCalls(now: Long): List<app.pocketspectra.sdr.VoiceCall> {
        val d = app.pocketspectra.sdr.VoiceMode.DSTAR
        val y = app.pocketspectra.sdr.VoiceMode.YSF
        return listOf(
            app.pocketspectra.sdr.VoiceCall(d, now - 6_000, source = "N0CALL/ID51", target = "CQCQCQ", via = listOf("DB0XYZ B", "DB0XYZ G"), text = "Pocket Spectra Test", position = "48.11730, 11.51667", freq = 438_500_000),
            app.pocketspectra.sdr.VoiceCall(d, now - 95_000, now - 80_000, source = "DL9XYZ", target = "N0CALL", group = false, via = listOf("", ""), freq = 145_375_000),
            app.pocketspectra.sdr.VoiceCall(d, now - 200_000, now - 196_000, via = listOf("", ""), freq = 438_500_000),
            app.pocketspectra.sdr.VoiceCall(y, now - 300_000, now - 291_000, source = "N0CALL", target = "ALL", via = listOf("DB0XYZ", "DB0ABC"), info = "V/D 2 · DG-ID 42", freq = 439_000_000),
            app.pocketspectra.sdr.VoiceCall(y, now - 420_000, now - 400_000, source = "DL9XYZ/P", target = "N0CALL", group = false, via = listOf("DB0XYZ", ""), info = "Voice FR", freq = 439_000_000),
        )
    }
    @Test fun digitalVoiceDstar() {
        demo(Function.DIGIVOICE)
        setFlow(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.DSTAR)
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.DSTAR)
        setFlow(Radio, "_voiceFreq", 438_500_000L)
        setFlow(Radio.voice, "_calls", signallingCalls(System.currentTimeMillis()))
        shot("g15h_dstar") { app.pocketspectra.ui.DigitalVoiceScreen() }
    }
    @Test fun digitalVoiceYsf() {
        demo(Function.DIGIVOICE)
        setFlow(Radio, "_voiceMode", app.pocketspectra.sdr.VoiceMode.YSF)
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.YSF)
        setFlow(Radio, "_voiceFreq", 439_000_000L)
        setFlow(Radio.voice, "_calls", signallingCalls(System.currentTimeMillis()).drop(3))
        shot("g15i_ysf") { app.pocketspectra.ui.DigitalVoiceScreen() }
    }
    /** The call cards of D-STAR and System Fusion on their own (on the screen they sit below the fold). */
    @Test fun digitalVoiceSignallingCards() {
        demo(Function.DIGIVOICE)
        val calls = signallingCalls(System.currentTimeMillis())
        shot("g15j_dstar_ysf_liste") {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) { calls.forEach { app.pocketspectra.ui.CallCard(it, highlight = it.running) } }
        }
    }
    // TETRA: a running Direct Mode call, one from a base station and an encrypted one
    @Test fun digitalVoiceTetra() {
        demo(Function.DIGIVOICE)
        val now = System.currentTimeMillis()
        val t = app.pocketspectra.sdr.VoiceMode.TETRA
        setFlow(Radio, "_voiceMode", t)
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.TETRA)
        setFlow(Radio, "_voiceFreq", 433_450_000L)
        val calls = listOf(
            app.pocketspectra.sdr.VoiceCall(t, now - 7_000, source = "2620001", target = "9", info = "Direktmodus · MCC 262 · MNC 1001", freq = 433_450_000),
            app.pocketspectra.sdr.VoiceCall(t, now - 90_000, now - 72_000, slot = 2, info = "Basisstation · MCC 262 · MNC 1001", freq = 438_112_500),
            app.pocketspectra.sdr.VoiceCall(t, now - 200_000, now - 190_000, source = "2620003", target = "9", info = "Direktmodus · MCC 262 · MNC 1001", encrypted = true, freq = 433_450_000),
        )
        setFlow(Radio.voice, "_calls", calls)
        shot("g13a_tetra_sprache") {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) { app.pocketspectra.ui.VoiceChoiceMenu(app.pocketspectra.sdr.VoiceChoice.TETRA, null, 433_450_000L); calls.forEach { app.pocketspectra.ui.CallCard(it, highlight = it.running) } }
        }
    }
    // P25: a running group call, a unit to unit call, an emergency call and an encrypted one
    @Test fun digitalVoiceP25() {
        demo(Function.DIGIVOICE)
        val now = System.currentTimeMillis()
        val p = app.pocketspectra.sdr.VoiceMode.P25
        setFlow(Radio, "_voiceMode", p)
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.P25)
        setFlow(Radio, "_voiceFreq", 439_000_000L)
        val calls = listOf(
            app.pocketspectra.sdr.VoiceCall(p, now - 7_000, source = "2620001", target = "10100", colorCode = 0x293, freq = 439_000_000),
            app.pocketspectra.sdr.VoiceCall(p, now - 90_000, now - 72_000, source = "2620002", target = "2620001", group = false, colorCode = 0x293, freq = 439_000_000),
            app.pocketspectra.sdr.VoiceCall(p, now - 200_000, now - 190_000, source = "2620003", target = "10100", colorCode = 0x293, info = "Notruf", freq = 439_000_000),
            app.pocketspectra.sdr.VoiceCall(p, now - 400_000, now - 380_000, target = "10100", colorCode = 0x293, encrypted = true, freq = 439_000_000),
        )
        setFlow(Radio.voice, "_calls", calls)
        shot("g12x_p25_sprache") {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) { app.pocketspectra.ui.VoiceChoiceMenu(app.pocketspectra.sdr.VoiceChoice.P25, null, 439_000_000L); calls.forEach { app.pocketspectra.ui.CallCard(it, highlight = it.running) } }
        }
    }
    // P25 phase 2: read with the site's values (a call in each time slot, one encrypted), and a signal that cannot be read yet
    @Test fun digitalVoiceP25Phase2() {
        demo(Function.DIGIVOICE)
        val now = System.currentTimeMillis()
        val p = app.pocketspectra.sdr.VoiceMode.P25
        setFlow(Radio, "_voiceMode", p)
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.P25)
        setFlow(Radio, "_voiceFreq", 855_012_500L)
        val calls = listOf(
            app.pocketspectra.sdr.VoiceCall(p, now - 7_000, slot = 1, source = "2620001", target = "10100", colorCode = 0x3A1, freq = 855_012_500),
            app.pocketspectra.sdr.VoiceCall(p, now - 9_000, slot = 2, source = "2620007", target = "10200", colorCode = 0x3A1, encrypted = true, freq = 855_012_500),
            app.pocketspectra.sdr.VoiceCall(p, now - 60_000, now - 48_000, slot = 2, source = "2620003", target = "10100", colorCode = 0x3A1, info = "Notruf", freq = 855_012_500),
        )
        shot("g13i_p25_phase2") {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                app.pocketspectra.ui.VoiceChoiceMenu(app.pocketspectra.sdr.VoiceChoice.P25, null, 855_012_500L)
                app.pocketspectra.ui.P25Phase2Card(app.pocketspectra.sdr.P25Phase2(true, 0xBEE00, 0x4A2, 0x3A1, now))
                calls.forEach { app.pocketspectra.ui.CallCard(it, highlight = it.running) }
                app.pocketspectra.ui.P25Phase2Card(app.pocketspectra.sdr.P25Phase2(false, 0, 0, 0, now))
            }
        }
    }
    // M17: a running voice call with text and position, a repeated stream, a voice + data call, a packet, an encrypted one
    private fun m17Demo() {
        demo(Function.DIGIVOICE)
        val now = System.currentTimeMillis()
        val m = app.pocketspectra.sdr.VoiceMode.M17
        setFlow(Radio, "_voiceMode", m)
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.M17)
        setFlow(Radio, "_voiceFreq", 438_500_000L)
        setFlow(Radio.voice, "_calls", listOf(
            app.pocketspectra.sdr.VoiceCall(m, now - 7_000, source = "N0CALL", target = "@ALL", streamType = 'V', can = 0, text = "Gruesse aus der Testbank", position = "47.37690, 8.54170", freq = 438_500_000),
            app.pocketspectra.sdr.VoiceCall(m, now - 90_000, now - 72_000, source = "DL9XYZ/P", target = "M17-M17 C", via = listOf("DB0XYZ", "M17-M17"), streamType = 'V', can = 3, freq = 438_500_000),
            app.pocketspectra.sdr.VoiceCall(m, now - 200_000, now - 190_000, source = "HB9ABC", target = "#BLN", streamType = 'W', can = 0, signed = true, freq = 438_500_000),
            app.pocketspectra.sdr.VoiceCall(m, now - 260_000, now - 260_000, source = "N0CALL", target = "DL9XYZ", streamType = 'P', can = 0, freq = 438_500_000),
            app.pocketspectra.sdr.VoiceCall(m, now - 400_000, now - 380_000, source = "N0CALL", target = "@ALL", streamType = 'V', can = 0, encrypted = true, freq = 438_500_000),
        ))
    }
    // Auto: a DMR call found ("Auto · DMR"), a TETRA repeater in the 70 cm band and TETRA Direct Mode recognised only
    private fun autoDemo(found: app.pocketspectra.sdr.VoiceFound, freq: Long) {
        demo(Function.DIGIVOICE)
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.AUTO)
        found.mode?.let { setFlow(Radio, "_voiceMode", it) }
        setFlow(Radio, "_voiceFreq", freq)
        setFlow(Radio.voice, "_found", found)
        if (found.system != null) setFlow(Radio.voice, "_calls", emptyList<app.pocketspectra.sdr.VoiceCall>())
    }
    @Test fun digitalVoiceAuto() {
        autoDemo(app.pocketspectra.sdr.VoiceFound(app.pocketspectra.sdr.VoiceMode.DMR, null), 438_212_500L)
        shot("g15n_auto_dmr") { app.pocketspectra.ui.DigitalVoiceScreen() }
    }
    @Test fun digitalVoiceAutoTetra() {
        autoDemo(app.pocketspectra.sdr.VoiceFound(null, app.pocketspectra.sdr.VoiceSystem.TETRA), 438_112_500L)
        shot("g15o_auto_tetra") { app.pocketspectra.ui.DigitalVoiceScreen() }
    }
    @Test fun digitalVoiceAutoDmo() {
        autoDemo(app.pocketspectra.sdr.VoiceFound(null, app.pocketspectra.sdr.VoiceSystem.TETRA_DMO, 17.6f, 1_000), 438_112_500L)
        shot("g15p_auto_dmo") { app.pocketspectra.ui.DigitalVoiceScreen() }
    }
    @Test fun digitalVoiceM17() { m17Demo(); shot("g15k_m17") { app.pocketspectra.ui.DigitalVoiceScreen() } }
    // NXDN48: a running group call with its RAN, an individual encrypted call, a group call not known yet;
    // the site of a control channel (shown on a fixed channel only)
    private fun nxdnDemo() {
        demo(Function.DIGIVOICE)
        val now = System.currentTimeMillis()
        val m = app.pocketspectra.sdr.VoiceMode.NXDN48
        setFlow(Radio, "_voiceMode", m)
        setFlow(Radio, "_voiceChoice", app.pocketspectra.sdr.VoiceChoice.NXDN)
        setFlow(Radio.voice, "_found", app.pocketspectra.sdr.VoiceFound(m, null))
        setFlow(Radio, "_voiceFreq", 438_206_250L)
        setFlow(Radio.voice, "_calls", listOf(
            app.pocketspectra.sdr.VoiceCall(m, now - 5_000, colorCode = 17, source = "4321", target = "77", freq = 438_206_250),
            app.pocketspectra.sdr.VoiceCall(m, now - 120_000, now - 104_000, colorCode = 1, source = "65000", target = "3", group = false, encrypted = true, freq = 438_206_250),
            app.pocketspectra.sdr.VoiceCall(m, now - 300_000, now - 299_000, colorCode = 17, freq = 438_206_250),
        ))
        setFlow(Radio.voice, "_nxdnSite", app.pocketspectra.sdr.NxdnSite(56, 2, 1234, 56, now))
    }
    @Test fun digitalVoiceNxdn() { nxdnDemo(); shot("g15m_nxdn") { app.pocketspectra.ui.DigitalVoiceScreen() } }
    /** The site card and the call cards of NXDN on their own (on the screen they sit below the fold). */
    @Test fun digitalVoiceNxdnCards() {
        nxdnDemo()
        val calls = Radio.voice.calls.value
        val site = Radio.voice.nxdnSite.value!!
        shot("g15n_nxdn_gespraeche") {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                app.pocketspectra.ui.NxdnSiteCard(site)
                calls.forEach { app.pocketspectra.ui.CallCard(it, it.running) }
            }
        }
    }
    // the call list itself (below the controls on a phone)
    @Test fun digitalVoiceM17Calls() {
        m17Demo()
        val calls = Radio.voice.calls.value
        shot("g15l_m17_gespraeche") {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) { calls.forEach { app.pocketspectra.ui.CallCard(it, it.running) } }
        }
    }
    @Test fun digitalVoiceScan() {
        demo(Function.DIGIVOICE)
        val now = System.currentTimeMillis()
        val ch = app.pocketspectra.sdr.ScanChannel(438_212_500, Demod.NFM, 12_500)
        setFlow(Radio, "_voiceFreq", 438_212_500L)
        setFlow(
            Radio.voiceScanner, "_state",
            app.pocketspectra.sdr.ScanState(
                running = true, status = "Empfang", current = ch, channels = 121, windows = 2,
                hits = listOf(
                    app.pocketspectra.sdr.ScanHit(438_212_500, "", Demod.NFM, 12_500, now - 2_000, 24f, 3),
                    app.pocketspectra.sdr.ScanHit(439_000_000, "", Demod.NFM, 12_500, now - 95_000, 12f, 1),
                ),
            ),
        )
        shot("g15g_dmr_kanalsuche") { app.pocketspectra.ui.DigitalVoiceScreen() }
    }
    /** D-11: the channel search with an own range (start, end, raster, channels and duration of one pass). */
    @Test fun digitalVoiceOwnRange() {
        demo(Function.DIGIVOICE)
        setFlow(Radio, "_voiceFreq", 430_000_000L)
        Radio.setVoiceRange(app.pocketspectra.sdr.VoiceRange(430_000_000, 432_000_000, 12_500))
        // the card alone, own range selected (a click and scroll in the lazy list never settles under the paused clock)
        shot("g15l_dmr_eigener_bereich") {
            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                app.pocketspectra.ui.VoiceScanCard(app.pocketspectra.sdr.ScanState(), true, app.pocketspectra.sdr.VoiceMode.DMR, 430_000_000L, ownFirst = true)
            }
        }
    }
    @Test fun digitalTabs() = app(1, "g15f_digital_reiter", Function.VDL2)
    @Test fun digitalByFrequency() = app(1, "g15g_digital_frequenz", Function.VDL2) { app.pocketspectra.ui.BandNav.digital.value = true }
    @Test fun analogByFrequency() = app(0, "g01k_radio_frequenz", Function.RADIO) { app.pocketspectra.ui.BandNav.analog.value = true }
    @Test fun radioAmAfc() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(118_800_000, Demod.AM, 8_330, 8_330, -60f, nr = 2, afc = true))
        setFlow(Radio, "_signal", SignalState(-48f, afcHz = 240f))
        setFlow(Radio, "_ppmSuggestion", app.pocketspectra.sdr.PpmSuggestion(-3, 4))
        Radio.prefs.lastTab = 0
        shot("g01b_radio_am_afc") { app.pocketspectra.App() }
    }
    // USB with FreeDV holding a station
    @Test fun radioFreedv() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(14_236_000, Demod.USB, 2_700, 100, -100f))
        setFlow(Radio, "_signal", SignalState(-78f))
        setFlow(Radio, "_freedv", app.pocketspectra.sdr.FreedvState(on = true, mode = "700D", snrDb = 7, text = "N0CALL JN47 Pocket Spectra Test"))
        Radio.prefs.lastTab = 0
        shot("g12y_radio_freedv") { app.pocketspectra.App() }
    }
    // LSB with RADE, which sends no text
    @Test fun radioRade() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(7_177_000, Demod.LSB, 2_700, 100, -100f))
        setFlow(Radio, "_signal", SignalState(-84f))
        setFlow(Radio, "_freedv", app.pocketspectra.sdr.FreedvState(on = true, mode = "RADE V1", snrDb = 3))
        Radio.prefs.lastTab = 0
        shot("g12z_radio_rade") { app.pocketspectra.App() }
    }
    // CW with the Morse decoder writing
    @Test fun radioCw() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(7_030_000, Demod.CW, 500, 50, -100f))
        setFlow(Radio, "_signal", SignalState(-61f))
        setFlow(Radio, "_cw", app.pocketspectra.sdr.CwState(
            on = true, wpm = 22,
            text = "CQ CQ CQ DE HB9XYZ HB9XYZ PSE K DL1ABC DE HB9XYZ <BT> GM OM TNX FER CALL <BT> UR RST 579 579 <BT> QTH BERN, NAME HANS <BT> PWR 5W ANT DIPOLE. HW? <AR> DL1ABC DE HB9XYZ <KN>",
        ))
        Radio.prefs.lastTab = 0
        shot("g01g_radio_cw") { app.pocketspectra.App() }
    }
    // NFM with tone signalling: DTMF, ZVEI1 and CCIR on, a few decoded sequences
    private fun toneDemo() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(439_987_500, Demod.NFM, 12_500, 12_500, -70f))
        setFlow(Radio, "_signal", SignalState(-58f))
        setFlow(Radio, "_toneSystems", setOf(app.pocketspectra.sdr.ToneSystem.DTMF, app.pocketspectra.sdr.ToneSystem.ZVEI1, app.pocketspectra.sdr.ToneSystem.CCIR))
        val t = System.currentTimeMillis()
        setFlow(Radio.toneSignals, "_log", listOf(
            app.pocketspectra.sdr.ToneEntry(t - 4_000, t - 4_000, 439_987_500, app.pocketspectra.sdr.ToneSystem.ZVEI1, "21E47"),
            app.pocketspectra.sdr.ToneEntry(t - 61_000, t - 58_000, 439_987_500, app.pocketspectra.sdr.ToneSystem.DTMF, "*0815#A12345678901234"),
            app.pocketspectra.sdr.ToneEntry(t - 300_000, t - 300_000, 439_975_000, app.pocketspectra.sdr.ToneSystem.CCIR, "12345"),
        ))
        Radio.prefs.lastTab = 0
    }
    @Test fun radioToneSignals() {
        toneDemo()
        shot("g01h_radio_tonsignale") { app.pocketspectra.ui.ToneSignalsPanel() }
    }
    // the list on a narrow phone at twice the font size: the digits move below, never squeezed to nothing
    @Test fun radioToneSignalsLargeFont() {
        toneDemo()
        shot("g01j_radio_tonsignale_schrift200") {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) {
                Box(Modifier.width(320.dp)) { app.pocketspectra.ui.ToneSignalsPanel() }
            }
        }
    }
    @Test fun radioToneSignalsApp() {
        toneDemo()
        shot("g01i_radio_tonsignale_app") { app.pocketspectra.App() }
    }
    // UKW with a strong neighbour: automatic width narrowed, stereo partly blended to mono
    @Test fun radioWfmAuto() {
        demo(Function.RADIO)
        setFlow(Radio, "_signal", SignalState(-50f, stereo = true, wfmWidth = 110_000, stereoShare = 0.4f))
        Radio.prefs.lastTab = 0
        shot("g01c_radio_ukw_auto") { app.pocketspectra.App() }
    }
    @Test fun settingsCalibrationNew() {
        demo()
        setFlow(Radio, "_calibration", app.pocketspectra.sdr.CalState(true))
        shot("g18d_einstellungen_kalibrierung_neu") { app.pocketspectra.ui.SettingsSheet {} }
    }
    @Test fun extras() = app(4, "g16_extras_bandplan")
    @Test fun extrasRecordings() = app(4, "g17b_extras_aufnahmen") { compose.onNodeWithText("Aufnahmen").performClick() }
    @Test fun extrasUserPresets() {
        try {
            app(4, "g17c_extras_schnellwahl") {
                Radio.saveUserPreset(app.pocketspectra.data.BandPreset("HB9W Brütten", "Relais", 438_412_500, app.pocketspectra.data.Demod.NFM, 12_500, 12_500, custom = true))
                Radio.saveUserPreset(app.pocketspectra.data.BandPreset("ATIS Zürich", "", 125_725_000, app.pocketspectra.data.Demod.AM, 8_333, custom = true))
                compose.onNodeWithText("Schnellwahl").performClick()
            }
        } finally {
            // Radio outlives the test: the entries would show in the pictures of later tests and classes
            Radio.userPresets.value.forEach { Radio.deleteUserPreset(it) }
        }
    }
    @Test fun extrasAutoRecorder() {
        demo()
        val rec = app.pocketspectra.sdr.AutoRecorder
        rec.plans.value.forEach { rec.deletePlan(it.id) }
        rec.savePlan(app.pocketspectra.sdr.RecPlan(1, "Abendrunde", listOf(
            app.pocketspectra.sdr.RecStep(Function.ADSB, minutes = 10), app.pocketspectra.sdr.RecStep(Function.PAGER, 466_075_000, minutes = 10),
            app.pocketspectra.sdr.RecStep(Function.RADIO, 100_600_000, app.pocketspectra.data.Demod.WFM, 5)), rounds = 3))
        rec.savePlan(app.pocketspectra.sdr.RecPlan(2, "Wecker 6 Uhr", listOf(app.pocketspectra.sdr.RecStep(Function.DCF77, minutes = 5)),
            start = app.pocketspectra.sdr.RecStart.TIME, at = System.currentTimeMillis() + 3_600_000, repeat = true, armed = true))
        shot("g17d_extras_autorecorder") { app.pocketspectra.ui.AutoRecorderScreen() }
        rec.plans.value.forEach { rec.deletePlan(it.id) }
    }
    @Test fun extrasDxCluster() {
        demo()
        val dx = app.pocketspectra.data.DxSpots
        val now = System.currentTimeMillis()
        fun spot(id: Long, min: Int, khz: Double, call: String, de: String, info: String, country: String) =
            app.pocketspectra.data.DxSpot(id, now - min * 60_000L, (khz * 1000).toLong(), call, de, info, country)
        dx.merge(listOf(
            spot(1, 1, 14_074.0, "JA1ABC", "DL2XY", "FT8 -12 dB", "Japan"),
            spot(2, 3, 7_187.0, "SV2HJQ", "ZL1DO", "tnx 58", "Greece"),
            spot(3, 4, 14_025.5, "OZ0JX", "DL1ABC", "", "Denmark"),
            spot(4, 7, 21_295.0, "PY2XYZ", "EA4ABC", "CQ DX", "Brazil"),
            spot(5, 12, 50_313.0, "EA8ZZ", "G4ABC", "FT8 Es", "Canary Islands"),
        ), now)
        // no fetch in the test: the next one is not due
        dx.javaClass.getDeclaredField("nextAt").apply { isAccessible = true }.setLong(dx, Long.MAX_VALUE)
        setFlow(dx, "_status", app.pocketspectra.data.DxSpots.Status.Ok(now))
        Radio.prefs.dxOnline = true
        try {
            shot("g17e_extras_dxcluster") { app.pocketspectra.ui.DxClusterScreen {} }
        } finally {
            Radio.prefs.dxOnline = false
            dx.clear()
        }
    }
    @Test fun extrasGuide() {
        demo()
        shot("g17f_extras_anleitung") { app.pocketspectra.ui.GuideScreen(initiallyOpen = "stick") }
    }
    @Test fun antenna() = app(4, "g17_extras_antennen") { compose.onNodeWithText("Antennen").performClick() }
    @Test fun settings() { demo(); shot("g18_einstellungen") { app.pocketspectra.ui.SettingsSheet {} } }
    @Test fun recordings() {
        demo(Function.RADIO)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = app.pocketspectra.data.RecordingStore.dir(ctx.filesDir)
        java.io.File(dir, "PS_RADIO_100700000_1920000_100400000_20261123-201500.cu8").writeBytes(ByteArray(3_840_000))
        java.io.File(dir, "PS_ISM_433920000_250000_433920000_20261123-191000.cu8").writeBytes(ByteArray(500_000))
        java.io.File(dir, "PS_SWR3_20261123-180000.wav").writeBytes(ByteArray(44 + 192_000 * 30).also { it[24] = 0x80.toByte(); it[25] = 0xBB.toByte() })
        setFlow(Radio, "_rec", app.pocketspectra.sdr.RecState(audio = java.io.File(dir, "PS_SWR3_20261123-180000.wav"), started = System.currentTimeMillis() - 95_000, audioBytes = 18_240_000))
        // the folder is listed in the background: the picture shows the list, not the moment before it
        shot("g18c_aufnahmen", setup = { untilShown { compose.onAllNodesWithText("Noch keine Aufnahmen.").fetchSemanticsNodes().isEmpty() } }) {
            app.pocketspectra.ui.RecordingsScreen()
        }
        setFlow(Radio, "_rec", app.pocketspectra.sdr.RecState())
    }
    @Test fun settingsNetwork() {
        demo()
        setFlow(Radio, "_source", app.pocketspectra.sdr.SourceConfig(true, "192.168.1.20", 1234))
        setFlow(Radio, "_device", DeviceState.Connected("rtl_tcp 192.168.1.20:1234, Tuner R828D", listOf(0, 90, 200, 496)))
        shot("g18b_einstellungen_netzwerk") { app.pocketspectra.ui.SettingsSheet {} }
    }
    @Test fun about() { demo(); shot("g24_ueber") { app.pocketspectra.ui.AboutDialog {} } }
    @Test fun licenses() { demo(); shot("g24b_lizenzen") { app.pocketspectra.ui.LicensesDialog {} } }
    @Test fun licenseOfComponent() {
        demo()
        // opened directly: a dialog on top of a dialog is not captured
        shot("g24c_lizenz_komponente") {
            val l = app.pocketspectra.ui.rememberLicenses()!!
            app.pocketspectra.ui.ComponentDialog(l, l.component("mbelib")!!) {}
        }
    }
    @Test fun offlineMaps() { demo(); shot("g19_offline_karten") { app.pocketspectra.ui.OfflineMapsSheet {} } }
    // ---------------------------------------------------------------- 1.6: missing states

    /** All decoder lists empty (what a user sees before anything was received). */
    private fun emptyLists() {
        setFlow(Radio.adsb, "_aircraft", emptyList<Aircraft>())
        setFlow(Radio.ais, "_ships", emptyList<Ship>())
        Radio.aprs.clear()
        setFlow(Radio.acars, "_messages", emptyList<AcarsMessage>())
        Radio.sonde.clear()
        Radio.vdl2.clear()
        Radio.ft8.clear()
        setFlow(Radio.voice, "_calls", emptyList<app.pocketspectra.sdr.VoiceCall>())
        setFlow(Radio.pager, "_messages", emptyList<Any>())
        setFlow(Radio.rtl433, "_devices", emptyList<Any>())
    }
    @Test fun devPanel() {
        demo(Function.RADIO); Radio.prefs.lastTab = 0; Radio.prefs.devMode = true
        try { shot("g15g_entwicklermodus") { app.pocketspectra.App() } } finally { Radio.prefs.devMode = false; app.pocketspectra.ui.DevPanelState.on.value = false }
    }
    @Test fun emptyAdsb() { demo(Function.ADSB); emptyLists(); Radio.prefs.lastTab = 3; shot("g30_leer_fluege") { app.pocketspectra.App() } }
    @Test fun emptyIsm() { demo(Function.ISM); emptyLists(); Radio.prefs.lastTab = 1; shot("g30_leer_433") { app.pocketspectra.App() } }
    @Test fun emptyPager() { demo(Function.PAGER); emptyLists(); Radio.prefs.lastTab = 1; shot("g30_leer_pager") { app.pocketspectra.App() } }
    @Test fun emptyAis() { demo(Function.AIS); emptyLists(); shot("g30_leer_ais") { app.pocketspectra.ui.AisScreen() } }
    @Test fun emptyAcars() { demo(Function.ACARS); emptyLists(); shot("g30_leer_acars") { app.pocketspectra.ui.AcarsScreen() } }
    @Test fun emptyAprs() { demo(Function.APRS); emptyLists(); shot("g30_leer_aprs") { app.pocketspectra.ui.AprsScreen() } }
    @Test fun emptySonde() { demo(Function.SONDE); emptyLists(); shot("g30_leer_sonden") { app.pocketspectra.ui.SondeScreen() } }
    @Test fun emptyVdl2() { demo(Function.VDL2); emptyLists(); shot("g30_leer_vdl2") { app.pocketspectra.ui.Vdl2Screen() } }
    @Test fun emptyFt8() { demo(Function.FT8); emptyLists(); shot("g30_leer_ft8") { app.pocketspectra.ui.Ft8Screen() } }
    @Test fun emptyDmr() { demo(Function.DIGIVOICE); emptyLists(); shot("g30_leer_dmr") { app.pocketspectra.ui.DigitalVoiceScreen() } }
    @Test fun emptyRecordings() {
        demo()
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        app.pocketspectra.data.RecordingStore.dir(ctx.filesDir).listFiles()?.forEach { it.delete() }
        shot("g30_leer_aufnahmen") { app.pocketspectra.ui.RecordingsScreen() }
    }
    @Test fun emptyDab() {
        demo(Function.DAB)
        setFlow(Radio, "_dab", app.pocketspectra.sdr.DabUiState())
        Radio.prefs.lastTab = 2
        shot("g30_leer_dab") { app.pocketspectra.App() }
    }
    @Test fun dabScanning() {
        demo(Function.DAB)
        setFlow(Radio, "_dab", app.pocketspectra.sdr.DabUiState(scanning = true, scanProgress = 0.42f, scanChannel = "8D", scanFound = 14))
        Radio.prefs.lastTab = 2
        shot("g31_dab_suchlauf") { app.pocketspectra.App() }
    }
    @Test fun dabNotReceivable() {
        demo(Function.DAB)
        setFlow(Radio, "_dab", (Radio.dab.value).copy(status = "Sender nicht empfangbar. Antenne prüfen oder Suchlauf wiederholen.", dls = "", slide = null))
        Radio.prefs.lastTab = 2
        shot("g31b_dab_nicht_empfangbar") { app.pocketspectra.App() }
    }
    @Test fun reconnecting() {
        demo(Function.RADIO)
        setFlow(Radio, "_device", DeviceState.Reconnecting(2, "Stick liefert keine Daten"))
        Radio.prefs.lastTab = 0
        shot("g32_verbinde_neu") { app.pocketspectra.App() }
    }
    @Test fun stickError() {
        demo()
        setFlow(Radio, "_device", DeviceState.Error("Treiber konnte den Stick nicht öffnen (Fehler -3)"))
        Radio.prefs.lastTab = 0
        shot("g32b_stick_fehler") { app.pocketspectra.App() }
    }
    @Test fun networkBusy() {
        demo()
        setFlow(Radio, "_source", app.pocketspectra.sdr.SourceConfig(true, "192.168.1.20", 1234))
        setFlow(Radio, "_device", DeviceState.Error("rtl_tcp-Server ist belegt (ein anderes Gerät ist verbunden)"))
        Radio.prefs.lastTab = 0
        shot("g32c_rtl_tcp_belegt") { app.pocketspectra.App() }
    }
    @Test fun networkSlow() {
        demo(Function.RADIO)
        setFlow(Radio, "_source", app.pocketspectra.sdr.SourceConfig(true, "192.168.1.20", 1234))
        setFlow(Radio, "_device", DeviceState.Connected("rtl_tcp 192.168.1.20:1234, Tuner R828D", listOf(0, 90, 200, 496)))
        setFlow(Radio, "_netLink", app.pocketspectra.sdr.NetLink(18.2f, 30.7f, true))
        Radio.prefs.lastTab = 0
        shot("g32d_wlan_langsam") { app.pocketspectra.App() }
    }
    @Test fun playback() {
        demo(Function.RADIO)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val f = java.io.File(app.pocketspectra.data.RecordingStore.dir(ctx.filesDir), "PS_RADIO_100700000_1920000_100400000_20261123-201500.cu8").apply { writeBytes(ByteArray(3_840_000)) }
        setFlow(Radio, "_playback", app.pocketspectra.data.Recording(f))
        setFlow(Radio, "_playbackProgress", 0.35f)
        Radio.prefs.lastTab = 0
        shot("g33_wiedergabe") { app.pocketspectra.App() }
        setFlow(Radio, "_playback", null)
    }
    @Test fun radioRecording() {
        demo(Function.RADIO)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = app.pocketspectra.data.RecordingStore.dir(ctx.filesDir)
        setFlow(Radio, "_rec", app.pocketspectra.sdr.RecState(audio = java.io.File(dir, "PS_SWR3_20261123-180000.wav"), started = System.currentTimeMillis() - 95_000, audioBytes = 18_240_000))
        Radio.prefs.lastTab = 0
        shot("g34_radio_aufnahme") { app.pocketspectra.App() }
        setFlow(Radio, "_rec", app.pocketspectra.sdr.RecState())
    }
    @Test fun radioSquelchClosed() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(145_500_000, Demod.NFM, 12_500, 12_500, -60f))
        setFlow(Radio, "_signal", SignalState(-95f, squelchOpen = false))
        Radio.prefs.lastTab = 0
        shot("g34b_radio_squelch_zu") { app.pocketspectra.App() }
    }
    @Test fun radioFixedNarrow() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(100_400_000, Demod.WFM, 110_000, 100_000, -100f))
        setFlow(Radio, "_signal", SignalState(-50f, stereo = true, wfmWidth = 110_000, stereoShare = 0f))
        Radio.prefs.lastTab = 0
        shot("g34c_radio_ukw_110") { app.pocketspectra.App() }
    }
    @Test fun scannerChecking() {
        demo(Function.RADIO)
        setFlow(Radio, "_analog", AnalogState(145_500_000, Demod.NFM, 12_500, 12_500, -60f))
        setFlow(Radio.scanner, "_state", ScanState(
            running = true, status = "Prüfe …", current = ScanChannel(145_612_500, Demod.NFM, 12_500), snr = 9f,
            channels = 161, windows = 2, sweepMs = 900, threshold = 6f, falseAlarms = 3,
        ))
        Radio.prefs.lastTab = 0
        shot("g35_scanner_pruefe") { app.pocketspectra.App() }
    }
    @Test fun scannerBand() {
        demo(Function.RADIO)
        shot("g35b_scanner_band", setup = { compose.onNodeWithText("Band").performClick() }) {
            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { app.pocketspectra.ui.ScannerPanel() }
        }
    }
    @Test fun scannerRange() {
        demo(Function.RADIO)
        shot("g35c_scanner_bereich", setup = { compose.onNodeWithText("Bereich").performClick() }) {
            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { app.pocketspectra.ui.ScannerPanel() }
        }
    }

    private fun lang(code: String) = app.pocketspectra.i18n.I18n.load(ApplicationProvider.getApplicationContext(), code)

    // other languages (German is the source; English is the default on the first start)
    @Test fun onboardingEnglish() { demo(); lang("en"); shot("g40_en_einfuehrung") { app.pocketspectra.ui.OnboardingDialog {} } }
    @Test fun settingsEnglish() { demo(); lang("en"); shot("g40_en_einstellungen") { app.pocketspectra.ui.SettingsSheet {} } }
    @Test fun radioEnglish() { demo(Function.RADIO); lang("en"); Radio.prefs.lastTab = 0; shot("g40_en_radio") { app.pocketspectra.App() } }
    @Test fun radioSpanish() { demo(Function.RADIO); lang("es"); Radio.prefs.lastTab = 0; shot("g41_es_radio") { app.pocketspectra.App() } }
    @Test fun dabFrench() { demo(Function.DAB); lang("fr"); Radio.prefs.lastTab = 2; shot("g41_fr_dab") { app.pocketspectra.App() } }
    @Test fun adsbPortuguese() { demo(Function.ADSB); lang("pt"); Radio.prefs.lastTab = 3; shot("g41_pt_adsb") { app.pocketspectra.App() } }
    @Test fun ismChinese() { demo(Function.ISM); lang("zh"); Radio.prefs.lastTab = 1; shot("g41_zh_433") { app.pocketspectra.App() } }
    @Test fun scannerChinese() {
        demo(Function.RADIO); lang("zh"); Radio.prefs.lastTab = 0
        shot("g41_zh_scanner", setup = { compose.onAllNodesWithText("扫描")[0].performClick() }) { app.pocketspectra.App() }
    }

    @Test fun noStick() {
        demo()
        setFlow(Radio, "_device", DeviceState.NoDevice)
        Radio.prefs.lastTab = 0
        shot("g20_kein_stick") { app.pocketspectra.App() }
    }
    @Test fun onboarding() {
        demo()
        shot("g21_einfuehrung_1") { app.pocketspectra.ui.OnboardingDialog {} }
        for (i in 2..4) {
            compose.onNodeWithText("Weiter").performClick()
            compose.mainClock.advanceTimeBy(1500)
            captureScreenRoboImage("build/gallery/$dir/g21_einfuehrung_$i.png")
        }
    }
}

/** Small phone with enlarged text (130 % font scale). */
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class GalleryPhoneTest : GalleryBase("1_handy", 1.15f)

/** Phone with the system font at 130 % (check: nothing cut off or overlapping). */
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class GalleryPhoneLargeFontTest : GalleryBase("5_handy_schrift130", 1.3f)

@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w780dp-h360dp-xxhdpi")
class GalleryPhoneLandTest : GalleryBase("2_handy_quer", 1.0f)

@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w800dp-h1280dp-xhdpi")
class GalleryTabletTest : GalleryBase("3_tablet", 1.0f)

@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w1280dp-h800dp-xhdpi")
class GalleryTabletLandTest : GalleryBase("4_tablet_quer", 1.0f)

/**
 * Registers the empty ComponentActivity that createComposeRule() starts. In debug it comes from
 * ui-test-manifest (debugImplementation, so it never ships); the release unit tests have no such
 * manifest, so it is added to Robolectric's package manager here. Must run before the compose rule.
 */
class ComposeActivityRule : org.junit.rules.ExternalResource() {
    override fun before() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        org.robolectric.Shadows.shadowOf(ctx.packageManager).addActivityIfNotPresent(android.content.ComponentName(ctx, androidx.activity.ComponentActivity::class.java))
    }
}
