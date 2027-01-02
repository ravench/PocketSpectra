// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.animation.AnimatedVisibility
import app.pocketspectra.i18n.tr

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Anchor
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Textsms
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Satellite
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.DirectionsBoat
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Engine
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * True inside the digital frame: the frame above shows the frequency and the spectrum, so a
 * decoder screen leaves out its own frequency field and spectrum.
 */
val LocalDigitalFrame = compositionLocalOf { false }

/**
 * One digital decoder: its chip, the functions that count as it running, how its frequency is
 * changed ([tune], null = fixed channels) and, where it has one, its own tuned spectrum.
 */
class DigitalMode(
    val id: String,
    private val label: () -> String,
    val icon: ImageVector,
    val fns: Set<Function>,
    /** spectrum marker width and zoom of the generic spectrum */
    val channelHz: Int = 0,
    val zoom: Float = 1f,
    val rasterHz: Int = 1,
    val tune: ((Long) -> Unit)? = null,
    val range: LongRange = app.pocketspectra.sdr.MIN_FREQ_HZ..app.pocketspectra.sdr.MAX_FREQ_HZ,
    val spectrum: (@Composable () -> Unit)? = null,
    /** where the signal lies from the tuned (dial) frequency: SSB decoders hear it above the dial */
    val dialOffsetHz: () -> Int = { 0 },
    /** the generic spectrum shows the "Fokus" button: the decoder sits on one channel (Radio.narrowInput) */
    val focusable: Boolean = false,
    val screen: @Composable () -> Unit,
) {
    val title: String get() = label()
    val main: Function get() = fns.first()
}

/** All digital decoders in chip order. */
val DIGITAL_MODES: List<DigitalMode> = listOf(
    // any frequency (e.g. 27 MHz devices), the usual bands are chips on the screen
    DigitalMode("ISM", { tr("Sensoren") }, Icons.Default.Sensors, setOf(Function.ISM), tune = { Radio.setIsmFreq(it) }, spectrum = { IsmSpectrum() }) { IsmScreen() },
    DigitalMode("DAB", { "DAB+" }, Icons.Default.Radio, setOf(Function.DAB), channelHz = 1_536_000) { DabScreen() },
    DigitalMode("ADSB", { "ADS-B" }, Icons.Default.Flight, setOf(Function.ADSB)) { AdsbScreen() },
    DigitalMode(
        "VOICE", { tr("Digitale Sprache") }, Icons.AutoMirrored.Filled.Chat, setOf(Function.DIGIVOICE),
        tune = { Radio.setVoiceFreq(it) }, range = 24_000_000L..1_766_000_000L, spectrum = { VoiceSpectrum() },
    ) { DigitalVoiceScreen() },
    DigitalMode("PAGER", { tr("Pager") }, Icons.Default.Notifications, setOf(Function.PAGER), tune = { Radio.setPagerFreq(it) }, spectrum = { PagerSpectrum() }) { PagerScreen() },
    DigitalMode("SSTV", { "SSTV" }, Icons.Default.Image, setOf(Function.SSTV), channelHz = 3_000, zoom = 8f, tune = { Radio.setSstv(it, Radio.sstvDemod.value) }, dialOffsetHz = { ssbOffset(Radio.sstvDemod.value) }, focusable = true) { SstvScreen() },
    DigitalMode("FAX", { tr("Fax") }, Icons.Default.Map, setOf(Function.FAX), channelHz = 3_000, zoom = 8f, tune = { Radio.setFax(it) }, focusable = true) { FaxScreen() },
    DigitalMode("RTTY", { "RTTY" }, Icons.Default.Keyboard, setOf(Function.RTTY), channelHz = 3_000, zoom = 8f, tune = { Radio.setRtty(Radio.rttySettings.value.copy(freq = it)) }, focusable = true) { RttyScreen() },
    DigitalMode("PSK", { "PSK31" }, Icons.Default.Forum, setOf(Function.PSK), channelHz = 3_000, zoom = 8f, tune = { Radio.setPsk(Radio.pskSettings.value.copy(freq = it)) }, focusable = true) { PskScreen() },
    DigitalMode("OLIVIA", { "Olivia" }, Icons.Default.Textsms, setOf(Function.OLIVIA), channelHz = 3_000, zoom = 8f, tune = { Radio.setOlivia(Radio.oliviaSettings.value.copy(freq = it)) }, focusable = true) { OliviaScreen() },
    DigitalMode("HELL", { "Hellschreiber" }, Icons.Default.Print, setOf(Function.HELL), channelHz = 3_000, zoom = 8f, tune = { Radio.setHell(Radio.hellSettings.value.copy(freq = it)) }, focusable = true) { HellScreen() },
    DigitalMode("MFSK", { "MFSK" }, Icons.Default.Newspaper, setOf(Function.MFSK), channelHz = 3_000, zoom = 8f, tune = { Radio.setMfsk(Radio.mfskSettings.value.copy(freq = it)) }, focusable = true) { MfskScreen() },
    DigitalMode("DOMINO", { "DominoEX" }, Icons.Default.Casino, setOf(Function.DOMINO), channelHz = 3_000, zoom = 8f, tune = { Radio.setDomino(Radio.dominoSettings.value.copy(freq = it)) }, focusable = true) { DominoScreen() },
    DigitalMode("MT63", { "MT63" }, Icons.Default.GridOn, setOf(Function.MT63), channelHz = 3_000, zoom = 8f, tune = { Radio.setMt63(Radio.mt63Settings.value.copy(freq = it)) }, focusable = true) { Mt63Screen() },
    DigitalMode("NAVTEX", { "NAVTEX" }, Icons.Default.Anchor, setOf(Function.NAVTEX), channelHz = 3_000, zoom = 8f, tune = { Radio.setNavtex(it) }, focusable = true) { NavtexScreen() },
    DigitalMode("SAT", { tr("Satelliten") }, Icons.Default.Satellite, setOf(Function.WXSAT, Function.LRPT), channelHz = 40_000, zoom = 2f) { SatelliteScreen() },
    DigitalMode("SATTLM", { tr("Sat-Telemetrie") }, Icons.Default.Sensors, setOf(Function.SATTLM), channelHz = 12_500, zoom = 8f, tune = { Radio.setSatTlm(Radio.satTlmSettings.value.copy(freq = it)) }, focusable = true) { SatTelemetryScreen() },
    DigitalMode("AIS", { "AIS" }, Icons.Default.DirectionsBoat, setOf(Function.AIS)) { AisScreen() },
    DigitalMode("ACARS", { "ACARS" }, Icons.Default.FlightTakeoff, setOf(Function.ACARS)) { AcarsScreen() },
    // any frequency (packet radio on CB channels 24/25, 10 m …), the usual ones are chips on the screen
    DigitalMode("APRS", { "APRS" }, Icons.Default.Place, setOf(Function.APRS), channelHz = 12_500, zoom = 8f, tune = { Radio.setAprsFreq(it) }, focusable = true) { AprsScreen() },
    DigitalMode(
        "SONDE", { tr("Sonden") }, Icons.Default.Air, setOf(Function.SONDE), channelHz = 12_500, zoom = 4f,
        tune = { Radio.setSondeFreq(it) }, range = 400_000_000L..406_100_000L, focusable = true,
    ) { SondeScreen() },
    DigitalMode("VDL2", { "VDL2" }, Icons.AutoMirrored.Filled.Message, setOf(Function.VDL2), channelHz = 25_000, zoom = 4f, focusable = true) { Vdl2Screen() },
    DigitalMode("FT8", { "FT8" }, Icons.Default.Public, setOf(Function.FT8), channelHz = 3_000, zoom = 8f, tune = { Radio.setFt8(it, Radio.ft8Mode.value) }, dialOffsetHz = { 1_500 }, focusable = true) { Ft8Screen() },
    DigitalMode("DCF77", { "DCF77" }, Icons.Default.Schedule, setOf(Function.DCF77), zoom = 8f) { Dcf77Screen() },
    DigitalMode(
        "TETRA", { "TETRA" }, Icons.Default.CellTower, setOf(Function.TETRA), tune = { Radio.setTetraFreq(it) },
        spectrum = { NetworkSpectrum(Radio.function.collectAsState().value == Function.TETRA, Radio.tetraFreq.collectAsState().value, 25_000, 25_000, { Radio.tetraFreq.value }, focusable = true) { Radio.setTetraFreq(it) } },
    ) { TetraScreen() },
    DigitalMode(
        "TETRAPOL", { "Tetrapol" }, Icons.Default.CellTower, setOf(Function.TETRAPOL), tune = { Radio.setTetrapolFreq(it) },
        spectrum = { TetrapolSpectrum() },
    ) { TetrapolScreen() },
    DigitalMode(
        "P25", { "P25" }, Icons.Default.CellTower, setOf(Function.P25), tune = { Radio.setP25Freq(it) },
        spectrum = { P25Spectrum() },
    ) { P25Screen() },
    DigitalMode(
        "MPT1327", { "MPT1327" }, Icons.Default.CellTower, setOf(Function.MPT1327), tune = { Radio.setMpt1327Freq(it) },
        spectrum = { Mpt1327Spectrum() },
    ) { Mpt1327Screen() },
    DigitalMode(
        "HDLC4800", { "HDLC 4800" }, Icons.Default.Router, setOf(Function.HDLC4800), tune = { Radio.setHdlc4800Freq(it) },
        spectrum = { Hdlc4800Spectrum() },
    ) { Hdlc4800Screen() },
    DigitalMode("WMBUS", { "Wireless M-Bus" }, Icons.Default.Speed, setOf(Function.WMBUS), channelHz = 200_000, zoom = 2f) { WmbusScreen() },
    DigitalMode("LORA", { "LoRa" }, Icons.Default.Hub, setOf(Function.LORA), channelHz = 250_000, zoom = 2f) { LoraScreen() },
    DigitalMode("IRIDIUM", { "Iridium" }, Icons.Default.SatelliteAlt, setOf(Function.IRIDIUM), channelHz = 41_667) { IridiumScreen() },
    // FM (ATV) needs a HackRF, AM runs on every stick; its frequencies go up to the HackRF's 6 GHz
    DigitalMode(
        "TV", { tr("Analog-TV") }, Icons.Default.Tv, setOf(Function.TV), tune = { hz -> Radio.setTv(Radio.tvSettings.value.copy(freq = hz)) },
        range = 40_000_000L..app.pocketspectra.sdr.TvRunner.HACKRF_MAX_HZ, spectrum = { TvSpectrum() },
    ) { TvScreen() },
    // frequencies on the air: a converter's oscillator lies between them and the stick
    DigitalMode(
        "DVBS", { "DVB-S/S2" }, Icons.Default.LiveTv, setOf(Function.DVBS), tune = { hz -> Radio.setDvbs(Radio.dvbsSettings.value.copy(freq = hz)) },
        range = 40_000_000L..app.pocketspectra.sdr.DvbsSettings.MAX_HZ, spectrum = { DvbsSpectrum() },
    ) { DvbsScreen() },
    // the usual channels need a HackRF, the narrow ones of radio amateurs run on every stick
    DigitalMode(
        "DVBT", { "DVB-T" }, Icons.Default.LiveTv, setOf(Function.DVBT), tune = { hz -> Radio.setDvbt(Radio.dvbtSettings.value.copy(freq = hz)) },
        range = 40_000_000L..app.pocketspectra.sdr.TvRunner.HACKRF_MAX_HZ, spectrum = { DvbtSpectrum() },
    ) { DvbtScreen() },
    // 1.7 MHz on every stick, the usual channels with a HackRF
    DigitalMode(
        "DVBT2", { "DVB-T2" }, Icons.Default.LiveTv, setOf(Function.DVBT2), tune = { hz -> Radio.setDvbt2(Radio.dvbt2Settings.value.copy(freq = hz)) },
        range = 40_000_000L..app.pocketspectra.sdr.TvRunner.HACKRF_MAX_HZ, spectrum = { Dvbt2Spectrum() },
    ) { Dvbt2Screen() },
    // only with a HackRF One or rad1o (the screen says so otherwise); the ten carriers in place of a spectrum
    DigitalMode("DECT", { tr("DECT-Belegung") }, Icons.Default.Phone, setOf(Function.DECT), spectrum = { DectBandBars() }) { DectScreen() },
)

fun digitalMode(id: String?): DigitalMode? = DIGITAL_MODES.firstOrNull { it.id == id }

/** Favourite key of an analog band from the quick choice ("band:" and its German name). */
fun bandFavoriteKey(p: app.pocketspectra.data.BandPreset) = "band:" + p.nameDe

/** The quick-choice band a favourite key names, null for a decoder or an unknown band. */
fun bandFavorite(key: String?): app.pocketspectra.data.BandPreset? =
    key?.takeIf { it.startsWith("band:") }?.removePrefix("band:")?.let { n -> allBandPresets().firstOrNull { it.nameDe == n && it.decoder == null } }

/** The quick-select entries: the built-in ones, then the user's own (Extras → Schnellwahl). */
fun allBandPresets(): List<app.pocketspectra.data.BandPreset> = app.pocketspectra.data.BAND_PRESETS + Radio.userPresets.value

/** Which decoder the Digital tab shows; the favourites in the navigation (decoders and analog bands). */
/** Audio of an SSB channel above (USB) or below (LSB) the dial; FM/AM: none. */
internal fun ssbOffset(d: app.pocketspectra.data.Demod): Int = when (d) {
    app.pocketspectra.data.Demod.USB -> 1_500
    app.pocketspectra.data.Demod.LSB -> -1_500
    else -> 0
}

/**
 * A map's list sheet (ADS-B, APRS) is pulled all the way up: the digital frame, the decoder row
 * and the screen's own header step aside, so the list gets the whole height.
 */
object MapSheet {
    val expanded = androidx.compose.runtime.mutableStateOf(false)
}

/** Reports the state of a map's list sheet to [MapSheet] while the screen is shown. */
@Composable
internal fun ReportMapSheet(expanded: Boolean) {
    LaunchedEffect(expanded) { MapSheet.expanded.value = expanded }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { MapSheet.expanded.value = false } }
}

object DigitalNav {
    const val MAX_FAVORITES = 3
    private val _mode = MutableStateFlow(DIGITAL_MODES[0].id)
    val mode: StateFlow<String> = _mode
    private val _favorites = MutableStateFlow<List<String>>(emptyList())
    val favorites: StateFlow<List<String>> = _favorites

    /** At the start of the app: the stored choice, or the decoder that is receiving. */
    fun load(running: Function) {
        BandNav.analog.value = false; BandNav.digital.value = false
        _favorites.value = Radio.prefs.digitalFavorites.filter { digitalMode(it) != null || bandFavorite(it) != null }.take(MAX_FAVORITES)
        _mode.value = DIGITAL_MODES.firstOrNull { running in it.fns }?.id ?: digitalMode(Radio.prefs.digitalMode)?.id ?: DIGITAL_MODES[0].id
    }

    fun select(id: String) { _mode.value = id; Radio.prefs.digitalMode = id; BandNav.digital.value = false }

    /** Adds or removes [id]; false when it would be one favourite too many. */
    fun toggleFavorite(id: String): Boolean {
        val f = _favorites.value
        val next = if (id in f) f - id else if (f.size >= MAX_FAVORITES) return false else f + id
        _favorites.value = next
        Radio.prefs.digitalFavorites = next
        return true
    }

    /** A favourite's entry got a new key (the user renamed a quick-select entry of theirs). */
    fun renameFavorite(old: String, new: String) {
        if (old !in _favorites.value) return
        _favorites.value = _favorites.value.map { if (it == old) new else it }
        Radio.prefs.digitalFavorites = _favorites.value
    }

    /** The entry behind a favourite is gone. */
    fun removeFavorite(id: String) {
        if (id !in _favorites.value) return
        _favorites.value = _favorites.value - id
        Radio.prefs.digitalFavorites = _favorites.value
    }
}

/**
 * Digital: on top the frequency and the spectrum of the chosen decoder, below the row of
 * decoders, then the decoder itself. [fixedId]: a favourite tab, only that decoder, no row.
 */
@Composable
fun DigitalScreen(fixedId: String? = null) {
    val fn by Radio.function.collectAsState()
    val chosen by DigitalNav.mode.collectAsState()
    val m = digitalMode(fixedId ?: chosen) ?: DIGITAL_MODES[0]
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    CompositionLocalProvider(LocalDigitalFrame provides true) {
        val twoPane = digitalTwoPane(cfg.screenWidthDp, cfg.screenHeightDp, m.id)
        // all decoders by frequency; a very high wide window has them beside the decoder anyway
        val overview by BandNav.digital.collectAsState()
        if (overview && fixedId == null && !(twoPane && cfg.screenHeightDp >= WRAP_DECODERS_DP)) {
            val running = DIGITAL_MODES.firstOrNull { fn in it.fns }
            BandOverview(
                tr("Decoder nach Frequenz"), decoderGroups(m, fn), tr("Nochmals auf Digital tippen öffnet und schließt diese Übersicht."),
                running?.let { it.title to Radio.frequencyOf(it.main) },
            ) { if (running != null) DigitalNav.select(running.id) else BandNav.digital.value = false }
            return@CompositionLocalProvider
        }
        // wide windows (tablet, laptop): the spectrum large on the left, the decoders on the right;
        // the maps (ADS-B, APRS) keep the whole width
        if (twoPane) {
            TwoPanes("quer-digital", { (it / 2.25f).coerceAtMost(640f) }, { DigitalFrame(m, wide = true) }) {
                Column(Modifier.fillMaxSize()) {
                    // one row, as in one pane: all the decoders by range took half the height of a
                    // tablet held sideways, away from the decoder's own list
                    if (fixedId == null && cfg.screenHeightDp < WRAP_DECODERS_DP) DecoderRow(m, fn)
                    else if (fixedId == null) BandGroupsCompact(decoderGroups(m, fn), Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
                    SatTrackLine(m)
                    Box(Modifier.weight(1f)) { m.screen() }
                }
            }
            return@CompositionLocalProvider
        }
        Column(Modifier.fillMaxSize()) {
            val sheetUp by MapSheet.expanded
            // the frame's state (the pinch zoom, kept per decoder) stays while the list sheet hides it
            val frame = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            AnimatedVisibility(!sheetUp) { frame.SaveableStateProvider("frame") { DigitalFrame(m) } }
            if (fixedId == null) AnimatedVisibility(!sheetUp) { DecoderRow(m, fn) }
            SatTrackLine(m)
            Box(Modifier.weight(1f)) { m.screen() }
        }
    }
}

/** The range of the chosen decoder [m] (tap: all decoders by frequency) and the decoders in it. */
@Composable
private fun DecoderRow(m: DigitalMode, fn: Function) =
    BandRow(decoderGroups(m, fn), decoderBand(m.id), { BandNav.digital.value = true }, Modifier.padding(start = 16.dp, bottom = 4.dp).testTag(DECODER_ROW_TAG))

/** Two panes: from this window height all the decoders (Analog: all the bands) are shown as wrapping chips, below it as one row. */
internal const val WRAP_DECODERS_DP = 1000

/** Below this window height (a phone held sideways) Digital saves height: see [digitalSpectrumFraction]. */
internal const val LOW_WINDOW_DP = 480

/** Height of the frequency line above the spectrum in a low window (the entries sit beside it there). */
private const val LOW_HEADER_DP = 56

/**
 * Share of the window height the spectrum in Digital may take. Normally 40 %; in a low window the
 * frequency line and the spectrum together stay within those 40 %, so the row of decoders and the
 * decoder below it (its start button, a map) keep more than a third of the window.
 */
internal fun digitalSpectrumFraction(heightDp: Int): Float =
    if (heightDp >= LOW_WINDOW_DP) 0.4f else ((0.4f * heightDp - LOW_HEADER_DP) / heightDp).coerceAtLeast(0.15f)

/** Test tag of the row of decoder chips in Digital. */
internal const val DECODER_ROW_TAG = "decoderRow"

/** Digital in two panes: a wide window (at least 900 dp, wider than high), not for the maps. */
internal fun digitalTwoPane(widthDp: Int, heightDp: Int, id: String): Boolean =
    widthDp >= 900 && widthDp > heightDp && id != "ADSB" && id != "APRS"

/** Frequency (tap: keypad, where the decoder can be tuned), favourite star and spectrum. */
@Composable
private fun DigitalFrame(m: DigitalMode, wide: Boolean = false) {
    val fn by Radio.function.collectAsState()
    val active = fn in m.fns
    val freq by produceState(Radio.frequencyOf(m.main), m) {
        while (true) { value = Radio.frequencyOf(m.main); delay(250) }
    }
    var keypad by rememberSaveable { mutableStateOf(false) }
    val heightDp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    // a low window (a phone held sideways): the quick-select entries beside the frequency
    val low = heightDp < LOW_WINDOW_DP
    val tall = tallTablet()
    if (wide) {
        // two panes: the spectrum fills the left column to its bottom, at any window size
        Column(Modifier.fillMaxSize().padding(start = 16.dp, top = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                Surface(
                    color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.weight(1f)
                        .headerFrequency(freq, m.tune != null) { keypad = true },
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(freq?.let { formatFreq(it) } ?: "–", fontSize = Type.Large, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f))
                        Text(if (m.tune != null) tr("ändern") else tr("fest"), color = if (m.tune != null) Accent else TextDim, fontSize = Type.Label)
                    }
                }
                FavoriteStar(m.id)
            }
            if (m.tune != null) DecoderPresets(m, freq, Modifier.fillMaxWidth().padding(bottom = 4.dp))
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                CompositionLocalProvider(LocalSpectrumHeight provides maxHeight) { m.spectrum?.invoke() ?: GenericSpectrum(m, active, freq) }
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp)) {
            // closed: only a line with the frequency, the decoder (a map, a list) gets the room
            SpectrumSizer(
                key = spectrumKey(m.id),
                // ADS-B: the map first, the spectrum opens with the handle
                // (upright tablet: a third of the window, less over a map or the station list)
                defaultDp = when (m.id) {
                    "ADSB", "APRS" -> 0
                    "AIS", "SONDE", "LORA", "DAB" -> if (tall) heightDp / 6 else if (m.id == "DAB") 80 else 120
                    else -> if (tall) heightDp / 3 else 120
                },
                closedLabel = freq?.let { formatFreq(it) },
                // frequency line, spectrum, decoder row and the decoder's own start must stay visible
                // (sideways tablet: a map below gets more of the height)
                maxFraction = if (tall) 0.55f else digitalSpectrumFraction(heightDp).let { if (mapWide()) minOf(it, 0.25f) else it },
                header = {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                        Surface(
                            color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.weight(1.3f)
                                .headerFrequency(freq, m.tune != null) { keypad = true },
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(freq?.let { formatFreq(it) } ?: "–", fontSize = Type.Large, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f))
                                Text(if (m.tune != null) tr("ändern") else tr("fest"), color = if (m.tune != null) Accent else TextDim, fontSize = Type.Label)
                            }
                        }
                        if (low && m.tune != null) DecoderPresets(m, freq, Modifier.weight(1f).padding(start = 8.dp))
                        FavoriteStar(m.id)
                    }
                    if (!low && m.tune != null) DecoderPresets(m, freq, Modifier.fillMaxWidth().padding(bottom = 4.dp))
                },
                // closed (ADS-B and APRS start so): the star stays reachable
                closedTrailing = { FavoriteStar(m.id, Modifier.size(36.dp)) },
            ) { m.spectrum?.invoke() ?: GenericSpectrum(m, active, freq) }
        }
    }
    if (keypad) m.tune?.let { tune ->
        FrequencyKeypadDialog(freq ?: 100_000_000L, onDismiss = { keypad = false }, range = m.range) { keypad = false; tune(it) }
    }
}

/**
 * The user's quick-select entries for [m] as chips (tap: tune), and "+" which stores the shown
 * frequency as a new one.
 */
@Composable
private fun DecoderPresets(m: DigitalMode, freq: Long?, modifier: Modifier = Modifier) {
    val own = Radio.userPresets.collectAsState().value.filter { it.decoder == m.id }
    var edit by rememberSaveable { mutableStateOf(false) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier.fadingEdges({ list.canScrollBackward }, { list.canScrollForward })) {
        itemsIndexed(own, key = { _, p -> p.nameDe }) { _, p ->
            FilterChip(
                selected = freq == p.freq,
                onClick = { applyUserPreset(p) },
                label = { Text(p.name, maxLines = 1, softWrap = false) },
            )
        }
        item(key = "+") {
            FilterChip(
                selected = false, onClick = { edit = true },
                label = { Text(if (own.isEmpty()) "+ " + tr("Schnellwahl") else "+", maxLines = 1, softWrap = false) },
            )
        }
    }
    if (edit) UserPresetDialog(decoderPresetDraft(m, freq), null, onDismiss = { edit = false })
}

/** A new quick-select entry for decoder [m] at [freq] (outside composition: reads the analog setting once). */
private fun decoderPresetDraft(m: DigitalMode, freq: Long?): app.pocketspectra.data.BandPreset {
    val a = Radio.analog.value
    return app.pocketspectra.data.BandPreset("", "", freq ?: m.range.first, a.demod, a.step, a.bandwidth, custom = true, decoder = m.id)
}

/** Star: shows [id] (a decoder, or "band:…" for an analog band) as its own entry in the navigation. */
@Composable
fun FavoriteStar(id: String, modifier: Modifier = Modifier) {
    val favorites by DigitalNav.favorites.collectAsState()
    val context = LocalContext.current
    val fav = id in favorites
    IconButton(modifier = modifier, onClick = {
        if (!DigitalNav.toggleFavorite(id)) Toast.makeText(context, tr("Höchstens {0} Favoriten", DigitalNav.MAX_FAVORITES), Toast.LENGTH_SHORT).show()
    }) {
        Icon(if (fav) Icons.Default.Star else Icons.Default.StarBorder, if (fav) tr("Favorit entfernen") else tr("Als Favorit unten anzeigen"), tint = if (fav) Accent else TextDim)
    }
}

/**
 * The stick's band as the engine delivers it, with the decoder's channel marked. A [DigitalMode.focusable]
 * decoder shows the "Fokus" button, and in Fokus only its channel.
 */
@Composable
private fun GenericSpectrum(m: DigitalMode, active: Boolean, freq: Long?) {
    val band by produceState(0L to 0, active) {
        while (active) { value = if (Engine.loaded) Engine.centerFrequency() to Engine.sampleRate() else 0L to 0; delay(300) }
    }
    val span = band.second.takeIf { active && it > 0 } ?: 2_400_000
    val center = band.first.takeIf { active && it > 0 } ?: freq ?: 0L
    // SSB decoders (SSTV, FT8): the audio lies above the dial; the marker shows that band and a
    // tap on a signal puts the dial below it
    val off = m.dialOffsetHz()
    val tune = m.tune?.let { t -> { hz: Long -> t(tapDialHz(hz, off)) } }
    // two fingers zoom as in the radio, from the decoder's own view
    val (zoom, onZoom) = rememberPinchZoom(m.zoom, m.id)
    val focus = m.focusable && Radio.focus.collectAsState().value
    Box {
        SpectrumWaterfall(
            modifier = Modifier.fillMaxWidth().height(110.dp),
            active = active,
            centerHz = center,
            spanHz = span,
            markerHz = freq?.takeIf { m.channelHz > 0 }?.plus(off),
            markerWidthHz = m.channelHz,
            zoom = if (focus) focusZoom(span, m.channelHz) else zoom,
            chipsTop = if (m.focusable) 6.dp else null,
            onZoom = if (focus) null else onZoom,  // Fokus sets its own view
            snapHz = m.rasterHz,
            snapToSignal = tune != null,
            snapFromHz = (freq ?: 0L) + off,
            onTap = if (active && tune != null) tune else null,
            // a drag moves the dial itself: no offset, or every drag event would shift it by another one
            onDrag = m.tune?.takeIf { active }?.let { t -> { d: Long -> Radio.frequencyOf(m.main)?.let { t(dragDialHz(it, d)) } } },
        )
        if (m.focusable) FocusChip(Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
}

/** Dial frequency for a tap on a signal at [hz]: SSB decoders hear it [offHz] above the dial. */
internal fun tapDialHz(hz: Long, offHz: Int): Long = hz - offHz

/** Dial frequency after a drag by [d] from the dial [dialHz]: the dial moves by [d] only. */
internal fun dragDialHz(dialHz: Long, d: Long): Long = dialHz + d

/** Above a decoder that receives a satellite: its name and the Doppler shift being followed. */
@Composable
private fun SatTrackLine(m: DigitalMode) {
    val t = Radio.satTrack.collectAsState().value ?: return
    if (Radio.satFunction(t.decoder) !in m.fns) return
    Text(
        String.format(app.pocketspectra.i18n.I18n.locale, tr("%s · Doppler %+.1f kHz nachgeführt"), t.name, t.dopplerHz / 1000.0),
        color = Accent, fontSize = Type.Caption, maxLines = 1,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

/** The decoder's frequency line: a tap opens the keypad (when it can be tuned), a long press copies the frequency. */
internal fun Modifier.headerFrequency(freq: Long?, tunable: Boolean, onTap: () -> Unit): Modifier = when {
    freq != null && tunable -> frequencyClickable(freq, onClick = onTap)
    freq != null -> copyableFrequency(freq)
    tunable -> clickable(onClick = onTap)
    else -> this
}
