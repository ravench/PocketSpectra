// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.BandPreset
import app.pocketspectra.data.formatFreq
import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import kotlinx.coroutines.flow.MutableStateFlow

/** The frequency ranges the choices in Analog and Digital are sorted by, from low to high. */
enum class RadioBand(private val titleDe: String, private val rangeDe: String, val fromHz: Long) {
    /** Digital: the voice decoders and the trunked networks above the data decoders (no range of frequencies). */
    VOICE(N("Sprechfunk digital"), N("Sprache und Netze"), Long.MAX_VALUE),
    LOW("LW / MW", N("bis 3 MHz"), 0),
    HF(N("Kurzwelle"), "3–30 MHz", 3_000_000),
    VHF("VHF", "30–300 MHz", 30_000_000),
    UHF("UHF", "300–1000 MHz", 300_000_000),
    L("L-Band", N("über 1 GHz"), 1_000_000_000),
    /** Decoders without a usual frequency (pagers, voice, trunked networks). */
    ANY(N("VHF und UHF"), N("frei wählbar"), Long.MAX_VALUE);

    val title: String get() = tr(titleDe)
    val range: String get() = tr(rangeDe)

    companion object {
        fun of(hz: Long): RadioBand = entries.last { it != ANY && it != VOICE && hz >= it.fromHz }
    }
}

/** Where a decoder is usually received; the digital voice and the network displays are a group of their own. */
internal fun decoderBand(id: String): RadioBand = when (id) {
    "VOICE", "TETRA", "TETRAPOL", "P25" -> RadioBand.VOICE
    "DCF77", "NAVTEX" -> RadioBand.LOW
    "FAX", "RTTY", "PSK", "OLIVIA", "HELL", "MFSK", "DOMINO", "MT63", "FT8", "SSTV" -> RadioBand.HF
    "DAB", "ACARS", "VDL2", "SAT", "AIS", "APRS", "SATTLM" -> RadioBand.VHF
    "ISM", "SONDE", "WMBUS", "LORA" -> RadioBand.UHF
    "ADSB", "IRIDIUM", "DECT", "TV", "DVBS", "DVBT", "DVBT2" -> RadioBand.L
    else -> RadioBand.ANY
}

/** Whether Analog or Digital shows its overview by frequency instead of the receiver. */
object BandNav {
    val analog = MutableStateFlow(false)
    val digital = MutableStateFlow(false)

    /**
     * A tap in the navigation. Digital opens with the overview while no decoder receives; a second
     * tap on Analog or Digital opens and closes it.
     */
    fun onTab(isAnalog: Boolean, isDigital: Boolean, again: Boolean, decoding: Boolean) {
        analog.value = isAnalog && again && !analog.value
        digital.value = isDigital && if (again) !digital.value else !decoding
    }
}

/** One choice: a decoder or a quick-select band. */
internal class BandEntry(
    val key: String,
    val title: String,
    val hint: String,
    val selected: Boolean,
    val running: Boolean = false,
    val warn: Boolean = false,
    val icon: ImageVector? = null,
    val favoriteKey: String? = null,
    val onClick: () -> Unit,
) {
    val label: String get() = if (running) "● $title" else title
}

/** Entries by range; ranges without an entry are left out. */
internal typealias BandGroups = List<Pair<RadioBand, List<BandEntry>>>

private fun <T> grouped(all: List<T>, band: (T) -> RadioBand, entry: (T) -> BandEntry): BandGroups =
    RadioBand.entries.map { b -> b to all.filter { band(it) == b }.map(entry) }.filter { it.second.isNotEmpty() }

internal fun decoderGroups(chosen: DigitalMode, fn: Function): BandGroups =
    grouped(DIGITAL_MODES, { decoderBand(it.id) }) { d ->
        BandEntry(d.id, d.title, "", selected = d === chosen, running = fn in d.fns, icon = d.icon) { DigitalNav.select(d.id) }
    }

/** The analog quick select with the user's own entries, each in the range of its frequency. */
@Composable
internal fun presetGroups(): BandGroups {
    val a by Radio.analog.collectAsState()
    val own by Radio.userPresets.collectAsState()
    val hf = hfCapable()
    val all: List<BandPreset> = app.pocketspectra.data.BAND_PRESETS + own.filter { it.decoder == null }
    return grouped(all.sortedBy { it.freq }, { RadioBand.of(it.freq) }) { p ->
        val warn = p.hf && !hf
        BandEntry(
            bandFavoriteKey(p), p.name,
            listOf(p.hint, p.demod.label, if (warn) tr("KW-Stick") else "").filter { it.isNotBlank() }.joinToString(" · "),
            selected = a.freq == p.freq && a.demod == p.demod, warn = warn, favoriteKey = bandFavoriteKey(p),
        ) { BandNav.analog.value = false; Radio.applyPreset(p.freq, p.demod, p.step, p.bandwidth) }
    }
}

/** Test tag of the overview by frequency. */
internal const val BAND_OVERVIEW_TAG = "bandOverview"

/**
 * One line: the range [current] as a button that opens the overview ([onOpen]), then the choices
 * of that range, scrolled to the chosen one.
 */
@Composable
internal fun BandRow(groups: BandGroups, current: RadioBand, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val entries = groups.firstOrNull { it.first == current }?.second.orEmpty()
    val index = entries.indexOfFirst { it.selected }
    val list = rememberLazyListState()
    LaunchedEffect(current, index) { if (index >= 0) list.animateScrollToItem((index - 1).coerceAtLeast(0)) }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            onClick = onOpen, color = Surface2, shape = RoundedCornerShape(Corner.M),
            border = BorderStroke(1.dp, Accent),
        ) {
            Row(Modifier.heightIn(min = 36.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(current.title, fontWeight = FontWeight.SemiBold, fontSize = Type.Label, maxLines = 1, softWrap = false)
                Icon(Icons.Default.ArrowDropDown, tr("Alle nach Frequenz anzeigen"), tint = Accent)
            }
        }
        LazyRow(
            state = list,
            // the chips fade out beside the button instead of sliding behind its round corner
            modifier = Modifier.weight(1f).padding(start = 4.dp).fadingEdges({ list.canScrollBackward }, { list.canScrollForward }),
            contentPadding = PaddingValues(start = 4.dp, end = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(entries, key = { _, e -> e.key }) { _, e -> EntryChip(e) }
        }
    }
}

@Composable
private fun EntryChip(e: BandEntry) =
    FilterChip(selected = e.selected, onClick = e.onClick, label = { Text(e.label, maxLines = 1, softWrap = false) })

/** All ranges at once in little room, for the control columns of wide windows. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BandGroupsCompact(groups: BandGroups, modifier: Modifier = Modifier) {
    Column(modifier) {
        groups.forEach { (band, entries) ->
            Text("${band.title} · ${band.range}", color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 2.dp).semantics { heading() })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { entries.forEach { EntryChip(it) } }
        }
    }
}

/** The whole page: what is receiving, then every range with its choices beside it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BandOverview(title: String, groups: BandGroups, footer: String?, running: Pair<String, Long?>?, onClose: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onClose)  // back to the receiver, not out of the app
    Column(Modifier.fillMaxSize().testTag(BAND_OVERVIEW_TAG).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(title, Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, tr("Schließen"), tint = TextDim) }
        }
        running?.let { (name, freq) ->
            Surface(onClick = onClose, color = Selected, border = selectedBorder(true), shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("● $name", fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
                        freq?.let { Text(formatFreq(it), color = TextDim, fontSize = Type.Caption) }
                    }
                    TextButton(onClick = { Radio.stop() }) {
                        Icon(Icons.Default.Stop, null, Modifier.size(18.dp), tint = Bad)
                        Text(" " + tr("Stopp"))
                    }
                }
            }
        }
        val line = Accent
        groups.forEach { (band, entries) ->
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp)
                    .drawBehind { drawRect(line, Offset.Zero, Size(3.dp.toPx(), size.height)) }
                    .padding(start = 12.dp),
            ) {
                Column(Modifier.width(92.dp).padding(top = 6.dp, end = 6.dp).semantics(mergeDescendants = true) { heading() }) {
                    FitText(band.title, maxSize = Type.Body, fontWeight = FontWeight.SemiBold)
                    Text(band.range, color = TextDim, fontSize = Type.Hint)
                }
                FlowRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { entries.forEach { OverviewEntry(it) } }
            }
        }
        footer?.let { Text(it, color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(bottom = 24.dp)) }
    }
}

@Composable
private fun OverviewEntry(e: BandEntry) {
    Surface(color = if (e.selected) Selected else Surface1, border = selectedBorder(e.selected), shape = RoundedCornerShape(Corner.M)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // the star is a button of its own beside the choice, not inside it
            Row(
                Modifier.weight(1f, fill = false).clickable(onClick = e.onClick).semantics { selected = e.selected }.heightIn(min = 48.dp)
                    .padding(start = 12.dp, end = if (e.favoriteKey != null) 2.dp else 12.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                e.icon?.let { Icon(it, null, Modifier.padding(end = 8.dp).size(18.dp), tint = Accent) }
                Column {
                    Text(e.label, fontWeight = FontWeight.SemiBold, fontSize = Type.Body)
                    if (e.hint.isNotEmpty()) Text(e.hint, color = if (e.warn) Warn else TextDim, fontSize = Type.Hint)
                }
            }
            // as its own entry in the navigation
            e.favoriteKey?.let { FavoriteStar(it) }
        }
    }
}
