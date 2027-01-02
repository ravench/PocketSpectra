// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketspectra.data.Demod
import app.pocketspectra.data.bandAt
import app.pocketspectra.data.formatBandwidth
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio

/** Tuning steps offered in the step selector (Hz). */
internal val STEPS = listOf(100, 1_000, 5_000, 6_250, 8_333, 10_000, 12_500, 25_000, 50_000, 100_000, 1_000_000)

/**
 * Radio tab in portrait: frequency readout, spectrum + waterfall, scanner bar, mode, filter,
 * step, squelch, quick bands, memories and scanner. In wide windows [RadioProScreen] is used instead.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun RadioScreen(ui: RadioUi) {
    val a by Radio.analog.collectAsState()
    val fn by Radio.function.collectAsState()
    val sig by Radio.signal.collectAsState()
    val toneHeard by Radio.toneHeard.collectAsState()
    val rec by Radio.rec.collectAsState()
    val rds by Radio.rds.collectAsState()
    val memories by Radio.memories.collectAsState()
    val settings by Radio.settings.collectAsState()
    val tunerFilter by Radio.tunerFilter.collectAsState()
    val scan by Radio.scanner.state.collectAsState()
    val active = fn == Function.RADIO
    val dead = tunerFilter?.takeIf { active && it.deadAt(a.center, settings.directSampling) }
    val focus by Radio.focus.collectAsState()
    val stored = memories.firstOrNull { it.freq == a.freq }
    val band = bandAt(a.freq)

    val columns = listColumns()
    val tall = tallTablet()

    val scroll = rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(scan.running) { if (scan.running) scroll.animateScrollTo(0) }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp),
    ) {
        // the range tuned to: its quick-select bands, all of them by frequency behind the button
        BandRow(presetGroups(), RadioBand.of(a.freq), { BandNav.analog.value = true }, Modifier.padding(top = 4.dp))
        // ---------------------------------------------------------------- frequency
        Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = { Radio.tuneBy(-a.step.toLong()) }) {
                        Icon(Icons.Default.ChevronLeft, tr("Frequenz runter"))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        FrequencyDisplay(a.freq, onDelta = { Radio.tuneBy(it) }, onTap = { ui.keypad = true })
                    }
                    FilledTonalIconButton(onClick = { Radio.tuneBy(a.step.toLong()) }) {
                        Icon(Icons.Default.ChevronRight, tr("Frequenz hoch"))
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StepSelector(a.step)
                    // status badges; on a narrow phone they wrap to a second line instead of being cut off
                    Box(Modifier.weight(1f)) { FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Badge(a.demod.label, Accent)
                        if (rec.audio != null || rec.raw != null) Badge("● REC", Bad)
                        if (active && a.demod == Demod.WFM && sig.stereo && settings.stereo) StereoBadge(sig)
                        if (active && !sig.squelchOpen) Badge("SQUELCH", Warn)
                        SpurFilterBadge(a.freq, app.pocketspectra.data.channelWidth(a.bandwidth), active)
                        if (active && a.demod == Demod.NFM) heardLabel(toneHeard)?.let { Badge(it, Accent) }
                        if (active && a.afc && a.demod in AFC_DEMODS && sig.afcHz != 0f) Badge(afcLabel(sig.afcHz), Accent)
                        if (scan.running) Badge("SCAN", Warn)
                    } }
                    IconButton(onClick = { if (stored != null) ui.memSheet = true else ui.saveDialog = true }) {
                        Icon(
                            if (stored != null) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            tr("Kanal speichern"),
                            tint = if (stored != null) Warn else TextDim,
                        )
                    }
                }
                // where am I: band plan entry for the current frequency
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (band != null) {
                        Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(markColor(band.category.color)))
                        Text(
                            " ${stored?.name ?: band.name}",
                            fontSize = Type.Label,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1,
                        )
                        if (band.demod != a.demod && band.category != app.pocketspectra.data.BandCategory.DIGITAL) {
                            TextButton(onClick = { Radio.setDemod(band.demod); Radio.setStep(band.step) }) {
                                Text(tr("{0} empfohlen", band.demod.label), fontSize = Type.Caption)
                            }
                        }
                    } else {
                        Text(stored?.name ?: tr("Außerhalb bekannter Bänder"), color = TextDim, fontSize = Type.Caption)
                    }
                }
                if (a.freq < 24_000_000 && !hfCapable()) {
                    Text(
                        tr("Unter 24 MHz nur mit V4 oder V3 mit Direct Sampling."),
                        color = Warn,
                        fontSize = Type.Hint,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                } else if (dead != null) {
                    // R820T/R828D: its PLL does not reach this far down (the gain would run to the top on an empty floor)
                    Text(
                        tr("Unter {0} empfängt dieser Tuner nichts.", app.pocketspectra.data.formatMhz(dead.lowestStationHz.toLong())),
                        color = Warn,
                        fontSize = Type.Hint,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
                if (active && a.demod == Demod.WFM && rds.hasData) RdsPanel(rds)
                SignalMeter(if (active) sig.db else -120f, a.squelch)
                Text(
                    tr("Tippen zum Eingeben · Ziffern hoch/runter wischen"),
                    color = TextDim,
                    fontSize = Type.Hint,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        PpmSuggestionCard()
        // ---------------------------------------------------------------- spectrum
        // 40 dp less than the waterfall's own height: the row of bands above must not push the start button out of view
        // (upright tablet: the largest part)
        val windowH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
        val defaultH = if (tall) (windowH * 0.38f).toInt() else (windowH * 0.3f).coerceIn(230f, 440f).toInt() - 40
        Box(Modifier.padding(top = 12.dp)) { SpectrumSizer(spectrumKey("analog"), defaultH, closedLabel = app.pocketspectra.data.formatFreq(a.freq) + " · " + a.demod.label, maxFraction = if (tall) 0.6f else 0.45f) {
        Box {
            val markerW = if (a.bandwidth <= 0 && active && sig.wfmWidth > 0) sig.wfmWidth else app.pocketspectra.data.channelWidth(a.bandwidth)
            // Fokus: the view closes around the channel (the tuner filter follows the input, not the view)
            val shownZoom = if (focus) focusZoom(a.sampleRate, markerW) else ui.zoom
            androidx.compose.runtime.SideEffect { Radio.spectrumZoom = shownZoom }  // scan source "Spektrum"
            SpectrumWaterfall(
                // grows with the screen: 230 dp on phones, more on tablets
                modifier = Modifier.fillMaxWidth().height((androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.3f).coerceIn(230f, 440f).dp),
                active = active,
                centerHz = a.center,
                spanHz = a.sampleRate,
                // SSB is heard beside the dial: the band is marked there, the line stays on the dial
                markerHz = a.freq + passbandOffsetHz(a.demod, markerW),
                markerWidthHz = markerW,
                dialHz = a.freq,
                zoom = shownZoom,
                onZoom = if (focus) null else { z -> ui.zoom = z },
                snapToSignal = tapSnaps(a.afc, a.demod),
                snapHz = a.step,
                showBands = true,
                chipsTop = 6.dp + layersBelow(),
                onTap = { Radio.tuneOrStart(it) },
                onDrag = { Radio.tuneBy(it) },
            )
            // below the band plan layers when they are shown
            Row(Modifier.align(Alignment.TopEnd).padding(start = 6.dp, end = 6.dp, bottom = 6.dp, top = 6.dp + layersBelow()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // mark the signal at the tuned frequency as interference
                if (active) MarkSpurButton(a.freq, app.pocketspectra.data.channelWidth(a.bandwidth), Modifier.weight(1f, fill = false))
                LayersChip()
                FocusChip()
                // the zoom belongs to the whole spectrum; Fokus sets its own
                if (!focus) Surface(
                    // next power of two (also after pinching to an odd value), back to 1× after 8×
                    onClick = { ui.zoom = if (ui.zoom >= 8f) 1f else (1 shl (kotlin.math.log2(ui.zoom).toInt() + 1)).toFloat() },
                    color = Bg.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(Corner.S),
                ) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.ZoomIn, null, Modifier.size(16.dp), tint = TextDim)
                        Text(" ${formatZoom(ui.zoom)}", fontSize = Type.Caption, color = TextDim, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        } }

        if (a.demod == Demod.CW) CwPanel(Modifier.padding(top = 8.dp))
        if (a.demod == Demod.USB || a.demod == Demod.LSB) FreedvPanel(Modifier.padding(top = 8.dp))

        // scanner controls directly under the spectrum, so the waterfall stays in view while scanning
        if (scan.running) ScanBar(Modifier.padding(top = 8.dp))

        // ---------------------------------------------------------------- play + tools
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledIconButton(
                onClick = { if (active) Radio.stop() else Radio.startRadio() },
                modifier = Modifier.size(60.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (active) Bad else Accent),
            ) {
                Icon(if (active) Icons.Default.Stop else Icons.Default.PlayArrow, if (active) tr("Stopp") else tr("Start"), Modifier.size(32.dp))
            }
            FilledTonalButton(onClick = { ui.memSheet = true }, modifier = Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                Icon(Icons.Default.Bookmarks, null, Modifier.size(18.dp))
                FitText(tr("Speicher"), Modifier.padding(start = 6.dp), maxSize = 15.sp)
            }
            FilledTonalButton(
                onClick = { ui.scanner = !ui.scanner },
                modifier = Modifier.weight(1f).height(48.dp),
                contentPadding = PaddingValues(horizontal = 10.dp),
                colors = if (ui.scanner || scan.running) androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(containerColor = AccentDim)
                else androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(),
            ) {
                Icon(Icons.Default.Search, null, Modifier.size(18.dp))
                FitText(tr("Scanner"), Modifier.padding(start = 6.dp), maxSize = 15.sp)
            }
            RecordButton(active)
        }

        if (columns > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f)) { RadioControls(a, sig, active) }
            Column(Modifier.weight(1f)) {
                if (ui.scanner || scan.running) ScannerPanel()
                RadioMemories(ui, a, memories, list = true)
            }
        } else {
            if (ui.scanner || scan.running) ScannerPanel()
            RadioControls(a, sig, active)
            RadioMemories(ui, a, memories)
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Modulation, filter, squelch, fine tuning and noise reduction. */
@Composable
private fun RadioControls(a: app.pocketspectra.sdr.AnalogState, sig: app.pocketspectra.sdr.SignalState, active: Boolean) {
    SectionTitle(tr("Modulation"))
    ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Demod.entries.forEach { d ->
            FilterChip(
                selected = a.demod == d, modifier = Modifier.keepVisible(a.demod == d),
                onClick = { Radio.setDemod(d) },
                label = { Text(d.label, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false) },
            )
        }
    }
    Text(a.demod.description, color = TextDim, fontSize = Type.Label, modifier = Modifier.padding(top = 2.dp))

    if (a.demod.bandwidths.size > 1) {
        SectionTitle(tr("Bandbreite"))
        ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            a.demod.bandwidths.forEach { bw ->
                FilterChip(
                    selected = a.bandwidth == bw, modifier = Modifier.keepVisible(a.bandwidth == bw),
                    onClick = { Radio.setBandwidth(bw) },
                    label = { Text(if (a.bandwidth == bw) widthLabel(bw, sig, active) else formatBandwidth(bw), maxLines = 1, softWrap = false) },
                )
            }
        }
        if (a.demod == Demod.WFM) {
            Text(
                if (a.bandwidth <= 0) tr("Auto wird bei starkem Nachbarn oder schwachem Signal schmaler und blendet weich auf Mono.")
                else tr("Schmale Filter unterdrücken Nachbarsender, verzerren aber laute Stellen. 110 und 80 kHz sind Mono."),
                color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 2.dp),
            )
        }
    }

    SectionTitle(tr("Rauschsperre (Squelch)"))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Slider(
            value = a.squelch,
            onValueChange = { Radio.setSquelch(it) },
            valueRange = squelchRange(a.demod),
            modifier = Modifier.weight(1f),
        )
        Text(
            if (a.squelch <= -99f) tr("Aus") else "${a.squelch.toInt()} dB",
            color = TextDim,
            fontSize = Type.Label,
            maxLines = 1,
            softWrap = false,
            // at least as wide as "-100 dB" at the normal font size; wider with a larger font, never wrapped
            modifier = Modifier.widthIn(min = 64.dp).padding(start = 8.dp),
        )
    }
    if (a.demod == Demod.WFM) {
        Text(
            tr("Schaltet schwache oder verrauschte Sender stumm, z. B. beim Durchstimmen. UKW hat einen eigenen Wert."),
            color = TextDim, fontSize = Type.Caption,
        )
    }
    if (a.demod != Demod.WFM) {
        if (a.demod == Demod.NFM) {
            ToneSquelchControls()
            ToneSignalsPanel(Modifier.padding(top = 8.dp))
        }
        if (a.demod in AFC_DEMODS) {
            SectionTitle(tr("Auto-Feinabstimmung"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    tr("Zieht den Sender genau in die Mitte und rastet beim Antippen im Spektrum auf das Signal ein."),
                    color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.Switch(checked = a.afc, modifier = Modifier.padding(start = 12.dp), onCheckedChange = { Radio.setAfc(it) })
            }
        }
        SectionTitle(tr("Rauschunterdrückung"))
        ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NR_LEVELS.forEachIndexed { i, label ->
                FilterChip(selected = a.nr == i, modifier = Modifier.keepVisible(a.nr == i), onClick = { Radio.setNoiseReduction(i) }, label = { Text(label, maxLines = 1, softWrap = false) })
            }
        }
    }
}

/** The stored channels; [list]: one below the other as wide as the column, else side by side as they fit. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun RadioMemories(ui: RadioUi, a: app.pocketspectra.sdr.AnalogState, memories: List<app.pocketspectra.data.Memory>, list: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(tr("Speicherkanäle"), Modifier.weight(1f))
        TextButton(onClick = { ui.memSheet = true }) { Text(tr("Alle verwalten")) }
    }
    if (memories.isEmpty()) {
        Text(tr("Mit dem Lesezeichen speicherst du die aktuelle Frequenz samt Modulation."), color = TextDim, fontSize = Type.Label)
    } else {
        val groups = Radio.memoryGroups.filter { g -> memories.any { it.group == g } }
        // a remembered filter whose group is now empty (last channel moved) would hide everything
        if (ui.memGroup != null && (ui.memGroup !in groups || groups.size <= 1)) ui.memGroup = null
        if (groups.size > 1) {
            ScrollRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = ui.memGroup == null, modifier = Modifier.keepVisible(ui.memGroup == null), onClick = { ui.memGroup = null }, label = { Text(tr("Alle"), maxLines = 1, softWrap = false) })
                groups.forEach { g -> FilterChip(selected = ui.memGroup == g, modifier = Modifier.keepVisible(ui.memGroup == g), onClick = { ui.memGroup = g }, label = { Text(app.pocketspectra.data.Memory.groupLabel(g), maxLines = 1, softWrap = false) }) }
            }
        }
        FlowRow(
            Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            memories.filter { ui.memGroup == null || it.group == ui.memGroup }.take(40).forEach { m ->
                Surface(
                    color = if (m.freq == a.freq) Selected else Surface1, border = selectedBorder(m.freq == a.freq),
                    shape = RoundedCornerShape(Corner.M),
                    modifier = (if (list) Modifier.fillMaxWidth() else Modifier)
                        .clip(RoundedCornerShape(Corner.M))
                        .combinedClickable(onClick = { Radio.tuneMemory(m) }, onLongClick = { ui.memSheet = true }),
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(m.name, fontWeight = FontWeight.SemiBold, fontSize = Type.Body)
                        Text("${formatFreq(m.freq)} · ${m.demod.label}", color = TextDim, fontSize = Type.Hint)
                    }
                }
            }
        }
    }
}

/**
 * What is open on the radio screen: the keypad, the save dialog, the memory sheet, the scanner,
 * the memory group shown and the spectrum zoom. One holder for both layouts ([RadioScreen] and
 * [RadioProScreen]), so turning the phone keeps it.
 */
@androidx.compose.runtime.Stable
internal class RadioUi(
    keypad: Boolean = false, saveDialog: Boolean = false, memSheet: Boolean = false, scanner: Boolean = false, scanSheet: Boolean = false,
    memGroup: String? = null, zoom: Float = 1f,
) {
    var keypad by mutableStateOf(keypad)
    var saveDialog by mutableStateOf(saveDialog)
    var memSheet by mutableStateOf(memSheet)
    /** Portrait: the scanner panel is unfolded. */
    var scanner by mutableStateOf(scanner)
    /** Landscape: the scanner's sheet is open (its own flag: an unfolded panel must not cover the large spectrum after a turn). */
    var scanSheet by mutableStateOf(scanSheet)
    var memGroup by mutableStateOf(memGroup)
    var zoom by mutableFloatStateOf(zoom)

    companion object {
        val Saver = androidx.compose.runtime.saveable.listSaver<RadioUi, Any?>(
            save = { listOf(it.keypad, it.saveDialog, it.memSheet, it.scanner, it.scanSheet, it.memGroup, it.zoom) },
            restore = { RadioUi(it[0] as Boolean, it[1] as Boolean, it[2] as Boolean, it[3] as Boolean, it[4] as Boolean, it[5] as String?, it[6] as Float) },
        )
    }
}

/**
 * The radio in the layout for the window: [RadioProScreen] when [wide], else [RadioScreen]. The
 * dialogs sit outside the two layouts, so an open keypad keeps its digits when the phone is turned.
 */
@Composable
fun AnalogScreen(wide: Boolean) {
    val ui = rememberSaveable(saver = RadioUi.Saver) { RadioUi() }
    val a by Radio.analog.collectAsState()
    val overview by BandNav.analog.collectAsState()
    // a very high wide window has all the bands beside the spectrum anyway
    val allBands = wide && androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp >= WRAP_DECODERS_DP
    if (overview && !allBands) {
        val fn by Radio.function.collectAsState()
        BandOverview(
            tr("Schnellwahl nach Frequenz"), presetGroups(), tr("Eigene Einträge: Extras → Schnellwahl"),
            if (fn == Function.RADIO) "${tr("Analog")} · ${a.demod.label}" to a.freq else null,
        ) { BandNav.analog.value = false }
    } else if (wide) RadioProScreen(ui)
    else RadioScreen(ui)
    if (ui.keypad) {
        FrequencyKeypadDialog(a.freq, onDismiss = { ui.keypad = false }) {
            ui.keypad = false
            Radio.tuneOrStart(it)
        }
    }
    if (ui.saveDialog) SaveMemoryDialog(a.freq, ui.memGroup ?: app.pocketspectra.data.Memory.DEFAULT_GROUP, onDismiss = { ui.saveDialog = false })
    if (ui.memSheet) MemorySheet(a.freq, onDismiss = { ui.memSheet = false })
}


/** Drop-down for the tuning step. */
@Composable
internal fun StepSelector(step: Int) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(onClick = { open = true }, label = { Text(tr("Schritt {0}", formatBandwidth(step)), fontSize = Type.Caption) })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            STEPS.forEach { s ->
                DropdownMenuItem(text = { Text(formatBandwidth(s)) }, onClick = { Radio.setStep(s); open = false })
            }
        }
    }
}

/** Modulations the automatic fine tuning works with (SSB/DSB have no carrier to follow). */
internal val AFC_DEMODS = setOf(Demod.AM, Demod.SAM, Demod.NFM, Demod.CW)

/**
 * A tap on the spectrum goes to the peak next to it only where the AFC switch is shown: left on in
 * NFM, it would otherwise pull every tap in SSB (and WFM) to the strongest line nearby.
 */
internal fun tapSnaps(afc: Boolean, d: Demod): Boolean = afc && d in AFC_DEMODS

/**
 * Centre of what is heard, relative to the dial, for a filter of [bw] Hz: SSB passes 100 Hz to
 * 100 Hz + [bw] on its side of the dial (AnalogRx::band in analog_rx.cpp), the others lie around it.
 */
internal fun passbandOffsetHz(d: Demod, bw: Int): Int = when (d) {
    Demod.USB -> SSB_LOW_HZ + bw / 2
    Demod.LSB -> -(SSB_LOW_HZ + bw / 2)
    else -> 0
}

/** Lower edge of the SSB filter above the carrier, as in analog_rx.cpp. */
internal const val SSB_LOW_HZ = 100

/** "AFC +240 Hz" / "AFC -1,2 kHz" */
internal fun afcLabel(hz: Float): String = if (kotlin.math.abs(hz) >= 1000f)
    String.format(app.pocketspectra.i18n.I18n.locale, "AFC %+.1f kHz", hz / 1000f) else String.format(app.pocketspectra.i18n.I18n.locale, "AFC %+.0f Hz", hz)

/**
 * Peek height of the list sheet under a map: with a selected entry its details show, but the
 * map keeps at least about half of the height, also on a phone held sideways.
 */
@Composable
internal fun mapSheetPeek(selected: Boolean): androidx.compose.ui.unit.Dp {
    val h = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val want = if (selected) 170 else 76
    return minOf(want, (h * 0.3f).toInt()).dp
}

/** Card above the spectrum when the AFC found that the stick itself is off (ppm). */
@Composable
internal fun PpmSuggestionCard() {
    val s by Radio.ppmSuggestion.collectAsState()
    val sug = s ?: return
    Surface(color = Selected, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(
                tr("Dein Stick liegt ca. {0} ppm daneben ({1}). Korrektur übernehmen?", kotlin.math.abs(sug.deltaPpm), stationCount(sug.stations)),
                fontSize = Type.Label,
            )
            Row(Modifier.padding(top = 4.dp)) {
                androidx.compose.material3.TextButton(onClick = { Radio.answerPpmSuggestion(true) }) { Text(tr("Übernehmen")) }
                androidx.compose.material3.TextButton(onClick = { Radio.answerPpmSuggestion(false) }) { Text(tr("Nein danke")) }
            }
        }
    }
}

/** "1 Sender" / "3 Sender": the German word is the same, the other languages have two forms. */
internal fun stationCount(n: Int): String = app.pocketspectra.data.countOf(n, tr("Sender||einer"), tr("Sender"))

/** Names of the noise reduction levels 0-3. */
internal val NR_LEVELS get() = listOf(tr("Aus"), tr("Leicht"), tr("Mittel"), tr("Stark"))

/** Squelch slider range: UKW stations reach 0 dBFS, radio traffic stays far below. */
internal fun squelchRange(d: Demod) = if (d == Demod.WFM) -100f..0f else -100f..-10f

/** Bar from -80 to 0 dBFS (strong UKW stations reach about -5) with optional squelch marker. */
@Composable
internal fun SignalMeter(db: Float, squelch: Float?) {
    val lo = -80f
    val hi = 0f
    val frac = ((db - lo) / (hi - lo)).coerceIn(0f, 1f)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(tr("Signal"), color = TextDim, fontSize = Type.Hint, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 44.dp).padding(end = 6.dp))
        Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(Corner.XS)).background(Surface2)) {
            LinearProgressIndicator(
                progress = { frac },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = when {
                    frac > 0.6f -> Good
                    frac > 0.3f -> Accent
                    else -> Warn
                },
                trackColor = Surface2,
                drawStopIndicator = {},
                gapSize = 0.dp,
            )
            if (squelch != null && squelch > -99f) {
                val sq = ((squelch - lo) / (hi - lo)).coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth(sq).height(8.dp)) {
                    Box(Modifier.align(Alignment.CenterEnd).width(2.dp).height(8.dp).background(Bad))
                }
            }
        }
        Text(
            if (db <= -119f) "–" else "${db.toInt()} dB",
            color = TextDim,
            fontSize = Type.Hint,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.widthIn(min = 52.dp).padding(start = 6.dp),
        )
    }
}

/** Card with a hint about the stick (not found, permission, reconnecting) and an action button. */
@Composable
fun DeviceHint(text: String, button: String?, onClick: () -> Unit) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(text, fontSize = Type.Lead)
            if (button != null) {
                Button(onClick = onClick, modifier = Modifier.padding(top = 12.dp)) { Text(button) }
            }
        }
    }
}

/** Large start/stop button of the receiving screens. */
@Composable
fun BigActionButton(text: String, running: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 52.dp),  // grows for long labels or large system fonts
        colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
            containerColor = if (running) Bad.copy(alpha = 0.2f) else Accent.copy(alpha = 0.2f),
            contentColor = if (running) Bad else Accent,
        ),
    ) {
        Icon(if (running) Icons.Default.Stop else Icons.Default.PlayArrow, null)
        Spacer(Modifier.width(8.dp))
        Text(
            text, fontSize = Type.Title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** Programme types (European RDS) in German. */
private val PTY_NAMES get() = listOf(
    "", tr("Nachrichten||PTY"), tr("Aktuelles"), tr("Information"), tr("Sport"), tr("Bildung"), tr("Hörspiel"), tr("Kultur"),
    tr("Wissenschaft"), tr("Unterhaltung"), tr("Pop"), tr("Rock"), tr("Unterhaltungsmusik"), tr("Leichte Klassik"), tr("Klassik"), tr("Andere Musik"),
    tr("Wetter"), tr("Wirtschaft"), tr("Kinder"), tr("Soziales"), tr("Religion"), tr("Anrufsendung"), tr("Reisen"), tr("Freizeit"),
    tr("Jazz"), tr("Country"), tr("Landesmusik"), tr("Oldies"), tr("Folk"), tr("Dokumentation"), tr("Alarmtest"), tr("Alarm"),
)

/** Station name, radio text and programme type from RDS. */
@Composable
internal fun RdsPanel(r: app.pocketspectra.sdr.RdsState, modifier: Modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
    Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    r.ps.ifEmpty { "…" },
                    fontSize = Type.Heading,
                    fontWeight = FontWeight.Bold,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                PTY_NAMES.getOrNull(r.pty)?.takeIf { it.isNotEmpty() }?.let { Badge(it, Accent) }
                if (r.tp) Badge(if (r.ta) tr("VERKEHR") else "TP", if (r.ta) Warn else TextDim)
                Badge("RDS", if (!r.synced) TextDim else if (r.quality > 0.8f) Good else Warn)
            }
            if (r.rt.isNotEmpty()) Text(r.rt, fontSize = Type.Label, maxLines = 2, modifier = Modifier.padding(top = 2.dp))
            else if (r.rtPartial.trim('·', ' ').isNotEmpty()) Text(r.rtPartial.trimEnd('·', ' '), fontSize = Type.Label, maxLines = 2, color = TextDim, modifier = Modifier.padding(top = 2.dp))
            val info = buildList {
                if (r.pi >= 0) add("PI " + String.format("%04X", r.pi))
                if (r.clock.length >= 16) add(tr("Senderzeit {0}", r.clock.substring(11, 16)))
                if (r.af.isNotEmpty()) add("AF " + r.af.take(6).joinToString(", ") { String.format(app.pocketspectra.i18n.I18n.locale, "%.1f", 87.5 + it / 10.0) })
            }
            if (info.isNotEmpty()) Text(info.joinToString(" · "), color = TextDim, fontSize = Type.Hint, maxLines = 1)
        }
    }
}
