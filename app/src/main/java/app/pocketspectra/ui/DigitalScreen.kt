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
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Satellite
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sensors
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
    val screen: @Composable () -> Unit,
) {
    val title: String get() = label()
    val main: Function get() = fns.first()
}

/** All digital decoders in chip order. */
val DIGITAL_MODES: List<DigitalMode> = listOf(
    DigitalMode("ISM", { tr("Sensoren") }, Icons.Default.Sensors, setOf(Function.ISM), spectrum = { IsmSpectrum() }) { IsmScreen() },
    DigitalMode("DAB", { "DAB+" }, Icons.Default.Radio, setOf(Function.DAB), channelHz = 1_536_000) { DabScreen() },
    DigitalMode("ADSB", { "ADS-B" }, Icons.Default.Flight, setOf(Function.ADSB)) { AdsbScreen() },
    DigitalMode(
        "VOICE", { tr("DMR / dPMR / M17") }, Icons.AutoMirrored.Filled.Chat, setOf(Function.DIGIVOICE),
        tune = { Radio.setVoiceFreq(it) }, range = 24_000_000L..1_766_000_000L, spectrum = { VoiceSpectrum() },
    ) { DigitalVoiceScreen() },
    DigitalMode("PAGER", { tr("Pager") }, Icons.Default.Notifications, setOf(Function.PAGER), tune = { Radio.setPagerFreq(it) }, spectrum = { PagerSpectrum() }) { PagerScreen() },
    DigitalMode("SSTV", { "SSTV" }, Icons.Default.Image, setOf(Function.SSTV), channelHz = 3_000, zoom = 8f, tune = { Radio.setSstv(it, Radio.sstvDemod.value) }, dialOffsetHz = { ssbOffset(Radio.sstvDemod.value) }) { SstvScreen() },
    DigitalMode("FAX", { tr("Fax") }, Icons.Default.Map, setOf(Function.FAX), channelHz = 3_000, zoom = 8f, tune = { Radio.setFax(it) }) { FaxScreen() },
    DigitalMode("RTTY", { "RTTY" }, Icons.Default.Keyboard, setOf(Function.RTTY), channelHz = 3_000, zoom = 8f, tune = { Radio.setRtty(Radio.rttySettings.value.copy(freq = it)) }) { RttyScreen() },
    DigitalMode("SAT", { tr("Satelliten") }, Icons.Default.Satellite, setOf(Function.WXSAT, Function.LRPT), channelHz = 40_000, zoom = 2f) { SatelliteScreen() },
    DigitalMode("AIS", { "AIS" }, Icons.Default.DirectionsBoat, setOf(Function.AIS)) { AisScreen() },
    DigitalMode("ACARS", { "ACARS" }, Icons.Default.FlightTakeoff, setOf(Function.ACARS)) { AcarsScreen() },
    DigitalMode("APRS", { "APRS" }, Icons.Default.Place, setOf(Function.APRS), channelHz = 12_500, zoom = 8f) { AprsScreen() },
    DigitalMode(
        "SONDE", { tr("Sonden") }, Icons.Default.Air, setOf(Function.SONDE), channelHz = 12_500, zoom = 4f,
        tune = { Radio.setSondeFreq(it) }, range = 400_000_000L..406_100_000L,
    ) { SondeScreen() },
    DigitalMode("VDL2", { "VDL2" }, Icons.AutoMirrored.Filled.Message, setOf(Function.VDL2), channelHz = 25_000, zoom = 4f) { Vdl2Screen() },
    DigitalMode("FT8", { "FT8" }, Icons.Default.Public, setOf(Function.FT8), channelHz = 3_000, zoom = 8f, tune = { Radio.setFt8(it, Radio.ft8Mode.value) }, dialOffsetHz = { 1_500 }) { Ft8Screen() },
    DigitalMode("DCF77", { "DCF77" }, Icons.Default.Schedule, setOf(Function.DCF77), zoom = 8f) { Dcf77Screen() },
    DigitalMode(
        "TETRA", { "TETRA" }, Icons.Default.CellTower, setOf(Function.TETRA), tune = { Radio.setTetraFreq(it) },
        spectrum = { NetworkSpectrum(Radio.function.collectAsState().value == Function.TETRA, Radio.tetraFreq.collectAsState().value, 25_000, 25_000, { Radio.tetraFreq.value }) { Radio.setTetraFreq(it) } },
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
        _favorites.value = Radio.prefs.digitalFavorites.filter { digitalMode(it) != null || bandFavorite(it) != null }.take(MAX_FAVORITES)
        _mode.value = DIGITAL_MODES.firstOrNull { running in it.fns }?.id ?: digitalMode(Radio.prefs.digitalMode)?.id ?: DIGITAL_MODES[0].id
    }

    fun select(id: String) { _mode.value = id; Radio.prefs.digitalMode = id }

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
    CompositionLocalProvider(LocalDigitalFrame provides true) {
        Column(Modifier.fillMaxSize()) {
            val sheetUp by MapSheet.expanded
            AnimatedVisibility(!sheetUp) { DigitalFrame(m) }
            if (fixedId == null) AnimatedVisibility(!sheetUp) {
                val list = rememberLazyListState()
                val index = DIGITAL_MODES.indexOf(m)
                LaunchedEffect(index) { if (index >= 0) list.animateScrollToItem((index - 1).coerceAtLeast(0)) }
                LazyRow(
                    state = list,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                ) {
                    itemsIndexed(DIGITAL_MODES, key = { _, d -> d.id }) { _, d ->
                        FilterChip(
                            selected = d === m,
                            onClick = { DigitalNav.select(d.id) },
                            label = { Text(if (fn in d.fns) "● ${d.title}" else d.title, maxLines = 1, softWrap = false) },
                        )
                    }
                }
            }
            Box(Modifier.weight(1f)) { m.screen() }
        }
    }
}

/** Frequency (tap: keypad, where the decoder can be tuned), favourite star and spectrum. */
@Composable
private fun DigitalFrame(m: DigitalMode) {
    val fn by Radio.function.collectAsState()
    val active = fn in m.fns
    val freq by produceState(Radio.frequencyOf(m.main), m) {
        while (true) { value = Radio.frequencyOf(m.main); delay(250) }
    }
    var keypad by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp)) {
        // closed: only a line with the frequency, the decoder (a map, a list) gets the room
        SpectrumSizer(
            key = m.id,
            // ADS-B: the map first, the spectrum opens with the handle
            defaultDp = when (m.id) { "ADSB", "APRS" -> 0; "DAB" -> 80; else -> 120 },
            closedLabel = freq?.let { formatFreq(it) },
            // frequency line, spectrum, decoder row and the decoder's own start must stay visible
            maxFraction = 0.4f,
            header = {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                    Surface(
                        color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.weight(1f)
                            .then(if (m.tune != null) Modifier.clickable { keypad = true } else Modifier),
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(freq?.let { formatFreq(it) } ?: "–", fontSize = Type.Large, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f))
                            Text(if (m.tune != null) tr("ändern") else tr("fest"), color = if (m.tune != null) Accent else TextDim, fontSize = Type.Label)
                        }
                    }
                    FavoriteStar(m.id)
                }
                if (m.tune != null) DecoderPresets(m, freq)
            },
            // closed (ADS-B and APRS start so): the star stays reachable
            closedTrailing = { FavoriteStar(m.id, Modifier.size(36.dp)) },
        ) { m.spectrum?.invoke() ?: GenericSpectrum(m, active, freq) }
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
private fun DecoderPresets(m: DigitalMode, freq: Long?) {
    val own = Radio.userPresets.collectAsState().value.filter { it.decoder == m.id }
    var edit by rememberSaveable { mutableStateOf(false) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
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

/** The stick's band as the engine delivers it, with the decoder's channel marked. */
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
    SpectrumWaterfall(
        modifier = Modifier.fillMaxWidth().height(110.dp),
        active = active,
        centerHz = center,
        spanHz = span,
        markerHz = freq?.takeIf { m.channelHz > 0 }?.plus(off),
        markerWidthHz = m.channelHz,
        zoom = m.zoom,
        snapHz = m.rasterHz,
        snapToSignal = tune != null,
        snapFromHz = (freq ?: 0L) + off,
        onTap = if (active && tune != null) tune else null,
        // a drag moves the dial itself: no offset, or every drag event would shift it by another one
        onDrag = m.tune?.takeIf { active }?.let { t -> { d: Long -> Radio.frequencyOf(m.main)?.let { t(dragDialHz(it, d)) } } },
    )
}

/** Dial frequency for a tap on a signal at [hz]: SSB decoders hear it [offHz] above the dial. */
internal fun tapDialHz(hz: Long, offHz: Int): Long = hz - offHz

/** Dial frequency after a drag by [d] from the dial [dialHz]: the dial moves by [d] only. */
internal fun dragDialHz(dialHz: Long, d: Long): Long = dialHz + d
