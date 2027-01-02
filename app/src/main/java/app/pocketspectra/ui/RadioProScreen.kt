// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.Demod
import app.pocketspectra.data.bandAt
import app.pocketspectra.data.formatBandwidth
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio

/** Size of the start button: with the window's height, as far as the controls' width [widthDp] has room for the row. */
internal fun playButtonDp(heightDp: Int, widthDp: Float): Float =
    minOf(heightDp * 0.1f, widthDp * 0.24f).coerceIn(48f, 96f)

/**
 * Landscape "pro" view of the radio: spectrum and waterfall over almost the whole screen,
 * a narrow control column on the right (frequency, modulation, bandwidth, step, squelch).
 */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun RadioProScreen(ui: RadioUi) {
    val a by Radio.analog.collectAsState()
    val fn by Radio.function.collectAsState()
    val sig by Radio.signal.collectAsState()
    val toneHeard by Radio.toneHeard.collectAsState()
    val cw by Radio.cw.collectAsState()
    val freedv by Radio.freedv.collectAsState()
    val ssb = a.demod == Demod.USB || a.demod == Demod.LSB
    val toneSystems by Radio.toneSystems.collectAsState()
    val rec by Radio.rec.collectAsState()
    val rds by Radio.rds.collectAsState()
    val memories by Radio.memories.collectAsState()
    val settings by Radio.settings.collectAsState()
    val scan by Radio.scanner.state.collectAsState()
    val active = fn == Function.RADIO
    val focus by Radio.focus.collectAsState()
    val stored = memories.firstOrNull { it.freq == a.freq }
    val band = bandAt(a.freq)

    // the controls: 292 dp on phones, wider on tablets, until the handle is dragged
    TwoPanes("quer-analog", { (it * 0.28f).coerceIn(292f, 380f) }, {
        // ---------------------------------------------------------------- spectrum
        Box(Modifier.fillMaxSize().padding(start = 4.dp, top = 4.dp, bottom = 4.dp)) {
            val markerW = if (a.bandwidth <= 0 && active && sig.wfmWidth > 0) sig.wfmWidth else app.pocketspectra.data.channelWidth(a.bandwidth)
            val shownZoom = if (focus) focusZoom(a.sampleRate, markerW) else ui.zoom
            androidx.compose.runtime.SideEffect { Radio.spectrumZoom = shownZoom }  // scan source "Spektrum"
            SpectrumWaterfall(
                modifier = Modifier.fillMaxSize(),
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
                chipsTop = 26.dp + layersBelow(),
                onTap = { Radio.tuneOrStart(it) },
                onDrag = { Radio.tuneBy(it) },
            )
            // top-left: what is tuned (readable over the spectrum); on a phone held sideways the
            // spectrum is too narrow for it and the buttons top right, so it goes below them
            val narrowSpectrum = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 1000
            Surface(
                color = Bg.copy(alpha = 0.72f),
                shape = RoundedCornerShape(Corner.S),
                modifier = Modifier.align(Alignment.TopStart).padding(start = 6.dp, top = if (narrowSpectrum) 74.dp + layersBelow() else 28.dp + layersBelow()),
            ) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Badge(a.demod.label, Accent)
                        Text(widthLabel(a.bandwidth, sig, active), color = TextDim, fontSize = Type.Caption)
                        if (active && a.demod == Demod.WFM && sig.stereo && settings.stereo) StereoBadge(sig)
                        if (active && !sig.squelchOpen) Badge("SQUELCH", Warn)
                        SpurFilterBadge(a.freq, app.pocketspectra.data.channelWidth(a.bandwidth), active)
                        if (active && a.demod == Demod.NFM) heardLabel(toneHeard)?.let { Badge(it, Accent) }
                        if (active && a.afc && a.demod in AFC_DEMODS && sig.afcHz != 0f) Badge(afcLabel(sig.afcHz), Accent)
                        if (scan.running) Badge("SCAN", Warn)
                        if (rec.audio != null || rec.raw != null) Badge("● REC", Bad)
                    }
                    val name = stored?.name ?: rds.ps.ifEmpty { null } ?: band?.name
                    if (name != null) Text(name, fontWeight = FontWeight.SemiBold, fontSize = Type.Body, maxLines = 1)
                    if (active && a.demod == Demod.WFM && rds.rt.isNotEmpty()) Text(rds.rt, color = TextDim, fontSize = Type.Hint, maxLines = 1)
                }
            }
            if (a.demod == Demod.CW && cw.on) CwPanel(Modifier.align(Alignment.BottomStart).padding(start = 6.dp, end = 6.dp, bottom = 28.dp), overlay = true)
            if (ssb && freedv.on) FreedvPanel(Modifier.align(Alignment.BottomStart).padding(start = 6.dp, end = 6.dp, bottom = 28.dp), overlay = true)
            if (active && a.demod == Demod.NFM && toneSystems.isNotEmpty()) ToneSignalsPanel(Modifier.align(Alignment.BottomStart).padding(start = 6.dp, end = 6.dp, bottom = 28.dp), overlay = true)
            // top-right: zoom
            Row(Modifier.align(Alignment.TopEnd).padding(end = 4.dp, top = 26.dp + layersBelow()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (active) MarkSpurButton(a.freq, app.pocketspectra.data.channelWidth(a.bandwidth))
                LayersChip()
                FocusChip()
                if (!focus) Surface(color = Bg.copy(alpha = 0.72f), shape = RoundedCornerShape(Corner.S)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { ui.zoom = (ui.zoom / 2).coerceAtLeast(1f) }, enabled = ui.zoom > 1f) { Icon(Icons.Default.ZoomOut, tr("Verkleinern")) }
                        Text(formatZoom(ui.zoom), fontSize = Type.Caption, color = TextDim, maxLines = 1, softWrap = false)
                        IconButton(onClick = { ui.zoom = (ui.zoom * 2).coerceAtMost(MAX_ZOOM) }, enabled = ui.zoom < MAX_ZOOM) { Icon(Icons.Default.ZoomIn, tr("Vergrößern")) }
                    }
                }
            }
        }
    }) {
        // ---------------------------------------------------------------- controls
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    FrequencyDisplay(a.freq, onDelta = { Radio.tuneBy(it) }, onTap = { ui.keypad = true }, compact = true)
                    androidx.compose.foundation.layout.BoxWithConstraints { val room = maxWidth.value; Row(verticalAlignment = Alignment.CenterVertically) {
                        val play = playButtonDp(androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp, room).dp
                        val side = Modifier.size(maxOf(play * 0.75f, 40.dp))
                        val sideIcon = Modifier.size(maxOf(play * 0.4f, 24.dp))
                        FilledTonalIconButton(onClick = { Radio.tuneBy(-a.step.toLong()) }, modifier = side) { Icon(Icons.Default.ChevronLeft, tr("Frequenz runter"), sideIcon) }
                        FilledIconButton(
                            onClick = { if (active) Radio.stop() else Radio.startRadio() },
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (active) Bad else Accent),
                            modifier = Modifier.padding(horizontal = 6.dp).size(play),
                        ) { Icon(if (active) Icons.Default.Stop else Icons.Default.PlayArrow, if (active) tr("Stopp") else tr("Start"), Modifier.size(play * 0.6f)) }
                        FilledTonalIconButton(onClick = { Radio.tuneBy(a.step.toLong()) }, modifier = side) { Icon(Icons.Default.ChevronRight, tr("Frequenz hoch"), sideIcon) }
                        IconButton(onClick = { if (stored != null) ui.memSheet = true else ui.saveDialog = true }) {
                            Icon(
                                if (stored != null) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                tr("Kanal speichern"),
                                tint = if (stored != null) Warn else TextDim,
                            )
                        }
                    } }
                    StepSelector(a.step)
                    SignalMeter(if (active) sig.db else -120f, a.squelch)
                }
            }
            if (active && a.demod == Demod.WFM && rds.hasData) RdsPanel(rds, Modifier)

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                androidx.compose.material3.FilledTonalButton(onClick = { ui.memSheet = true }, modifier = Modifier.weight(1f)) {
                    FitText(tr("Speicher"))
                }
                androidx.compose.material3.FilledTonalButton(
                    onClick = { ui.scanSheet = true },
                    modifier = Modifier.weight(1f),
                    colors = if (scan.running) androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(containerColor = AccentDim)
                    else androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(),
                ) { FitText(tr("Scanner")) }
            }
            if (scan.running) ScanBar()
            PpmSuggestionCard()
            if (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp >= WRAP_DECODERS_DP) BandGroupsCompact(presetGroups())
            else BandRow(presetGroups(), RadioBand.of(a.freq), { BandNav.analog.value = true })
            Text(tr("Modulation"), color = TextDim, fontSize = Type.Caption)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Demod.entries.forEach { d ->
                    FilterChip(selected = a.demod == d, onClick = { Radio.setDemod(d) }, label = { Text(d.label, fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                }
            }
            if (a.demod.bandwidths.size > 1) {
                Text(tr("Bandbreite"), color = TextDim, fontSize = Type.Caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    a.demod.bandwidths.forEach { bw ->
                        FilterChip(selected = a.bandwidth == bw, onClick = { Radio.setBandwidth(bw) }, label = { Text(if (a.bandwidth == bw) widthLabel(bw, sig, active) else formatBandwidth(bw), fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                    }
                }
            }
            Text(
                tr("Squelch: ") + if (a.squelch <= -99f) tr("aus") else "${a.squelch.toInt()} dB",
                color = TextDim, fontSize = Type.Caption,
            )
            Slider(value = a.squelch, onValueChange = { Radio.setSquelch(it) }, valueRange = squelchRange(a.demod))
            if (a.demod != Demod.WFM) {
                if (a.demod == Demod.NFM) {
                    ToneSquelchControls(compact = true)
                    ToneSystemsChip()
                }
                if (a.demod in AFC_DEMODS) FilterChip(
                    selected = a.afc,
                    onClick = { Radio.setAfc(!a.afc) },
                    label = { Text(tr("Auto-Feinabstimmung"), fontSize = Type.Caption, maxLines = 1, softWrap = false) },
                )
                if (a.demod == Demod.CW) FilterChip(
                    selected = cw.on,
                    onClick = { Radio.setCwDecode(!cw.on) },
                    label = { Text(tr("Morse-Decoder"), fontSize = Type.Caption, maxLines = 1, softWrap = false) },
                )
                if (ssb) FilterChip(
                    selected = freedv.on,
                    onClick = { Radio.setFreedv(!freedv.on) },
                    label = { Text("FreeDV", fontSize = Type.Caption, maxLines = 1, softWrap = false) },
                )
                // one button cycling through the levels: the column is narrow
                FilterChip(
                    selected = a.nr > 0,
                    onClick = { Radio.setNoiseReduction((a.nr + 1) % NR_LEVELS.size) },
                    label = { Text(tr("Rauschunterdrückung: {0}", NR_LEVELS[a.nr]), fontSize = Type.Caption, maxLines = 1, softWrap = false) },
                )
            }
            Text(
                tr("Spektrum: tippen = abstimmen, ziehen = verschieben. Bandplan unter „Extras“."),
                color = TextDim, fontSize = Type.Hint,
            )
        }
    }

    if (ui.scanSheet) {
        androidx.compose.material3.ModalBottomSheet(
            onDismissRequest = { ui.scanSheet = false }, containerColor = Bg,
            // open all the way: half a low window cut off the start button
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
                ScannerPanel()
            }
        }
    }
}
