// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import app.pocketspectra.data.BAND_PRESETS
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
fun RadioScreen() {
    val a by Radio.analog.collectAsState()
    val fn by Radio.function.collectAsState()
    val sig by Radio.signal.collectAsState()
    val toneHeard by Radio.toneHeard.collectAsState()
    val rec by Radio.rec.collectAsState()
    val rds by Radio.rds.collectAsState()
    val memories by Radio.memories.collectAsState()
    val settings by Radio.settings.collectAsState()
    val scan by Radio.scanner.state.collectAsState()
    val active = fn == Function.RADIO
    var keypad by rememberSaveable { mutableStateOf(false) }
    var saveDialog by rememberSaveable { mutableStateOf(false) }
    var memSheet by rememberSaveable { mutableStateOf(false) }
    var scannerOpen by rememberSaveable { mutableStateOf(false) }
    var memGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    val focus by Radio.focus.collectAsState()
    val stored = memories.firstOrNull { it.freq == a.freq }
    val band = bandAt(a.freq)

    val scroll = rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(scan.running) { if (scan.running) scroll.animateScrollTo(0) }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp),
    ) {
        // ---------------------------------------------------------------- frequency
        Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = { Radio.tuneBy(-a.step.toLong()) }) {
                        Icon(Icons.Default.ChevronLeft, tr("Frequenz runter"))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        FrequencyDisplay(a.freq, onDelta = { Radio.tuneBy(it) }, onTap = { keypad = true })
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
                    IconButton(onClick = { if (stored != null) memSheet = true else saveDialog = true }) {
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
        val defaultH = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.3f).coerceIn(230f, 440f).toInt()
        Box(Modifier.padding(top = 12.dp)) { SpectrumSizer("analog", defaultH, closedLabel = app.pocketspectra.data.formatFreq(a.freq) + " · " + a.demod.label, maxFraction = 0.45f) {
        Box {
            val markerW = if (a.bandwidth <= 0 && active && sig.wfmWidth > 0) sig.wfmWidth else app.pocketspectra.data.channelWidth(a.bandwidth)
            // Fokus: the view closes around the channel (the tuner filter follows the input, not the view)
            val shownZoom = if (focus) focusZoom(a.sampleRate, markerW) else zoom
            androidx.compose.runtime.SideEffect { Radio.spectrumZoom = shownZoom }  // scan source "Spektrum"
            SpectrumWaterfall(
                // grows with the screen: 230 dp on phones, more on tablets
                modifier = Modifier.fillMaxWidth().height((androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.3f).coerceIn(230f, 440f).dp),
                active = active,
                centerHz = a.center,
                spanHz = a.sampleRate,
                markerHz = a.freq,
                markerWidthHz = markerW,
                zoom = shownZoom,
                onZoom = if (focus) null else { z -> zoom = z },
                snapToSignal = a.afc && a.demod != Demod.WFM,
                snapHz = a.step,
                showBands = true,
                onTap = { Radio.tuneOrStart(it) },
                onDrag = { Radio.tuneBy(it) },
            )
            Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // mark the signal at the tuned frequency as interference
                if (active) MarkSpurButton(a.freq, app.pocketspectra.data.channelWidth(a.bandwidth))
                FocusChip()
                // the zoom belongs to the whole spectrum; Fokus sets its own
                if (!focus) Surface(
                    // next power of two (also after pinching to an odd value), back to 1× after 8×
                    onClick = { zoom = if (zoom >= 8f) 1f else (1 shl (kotlin.math.log2(zoom).toInt() + 1)).toFloat() },
                    color = Bg.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(Corner.S),
                ) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.ZoomIn, null, Modifier.size(16.dp), tint = TextDim)
                        Text(" ${formatZoom(zoom)}", fontSize = Type.Caption, color = TextDim)
                    }
                }
            }
        }
        } }

        if (a.demod == Demod.CW) CwPanel(Modifier.padding(top = 8.dp))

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
            FilledTonalButton(onClick = { memSheet = true }, modifier = Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                Icon(Icons.Default.Bookmarks, null, Modifier.size(18.dp))
                FitText(tr("Speicher"), Modifier.padding(start = 6.dp), maxSize = 15.sp)
            }
            FilledTonalButton(
                onClick = { scannerOpen = !scannerOpen },
                modifier = Modifier.weight(1f).height(48.dp),
                contentPadding = PaddingValues(horizontal = 10.dp),
                colors = if (scannerOpen || scan.running) androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(containerColor = AccentDim)
                else androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(),
            ) {
                Icon(Icons.Default.Search, null, Modifier.size(18.dp))
                FitText(tr("Scanner"), Modifier.padding(start = 6.dp), maxSize = 15.sp)
            }
            RecordButton(active)
        }
        if (scannerOpen || scan.running) ScannerPanel()

        // ---------------------------------------------------------------- demodulation
        SectionTitle(tr("Modulation"))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Demod.entries.forEach { d ->
                FilterChip(
                    selected = a.demod == d,
                    onClick = { Radio.setDemod(d) },
                    label = { Text(d.label, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false) },
                )
            }
        }
        Text(a.demod.description, color = TextDim, fontSize = Type.Label, modifier = Modifier.padding(top = 2.dp))

        if (a.demod.bandwidths.size > 1) {
            SectionTitle(tr("Bandbreite"))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                a.demod.bandwidths.forEach { bw ->
                    FilterChip(
                        selected = a.bandwidth == bw,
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
                modifier = Modifier.width(64.dp).padding(start = 8.dp),
            )
        }
        if (a.demod == Demod.WFM) {
            Text(
                tr("Schaltet schwache oder verrauschte Sender stumm, z. B. beim Durchstimmen. UKW hat einen eigenen Wert."),
                color = TextDim, fontSize = Type.Caption,
            )
        }
        if (a.demod != Demod.WFM) {
            if (a.demod == Demod.NFM) ToneSquelchControls()
            if (a.demod in AFC_DEMODS) {
                SectionTitle(tr("Auto-Feinabstimmung"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        tr("Zieht den Sender genau in die Mitte und rastet beim Antippen im Spektrum auf das Signal ein."),
                        color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.Switch(checked = a.afc, onCheckedChange = { Radio.setAfc(it) })
                }
            }
            SectionTitle(tr("Rauschunterdrückung"))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NR_LEVELS.forEachIndexed { i, label ->
                    FilterChip(selected = a.nr == i, onClick = { Radio.setNoiseReduction(i) }, label = { Text(label, maxLines = 1, softWrap = false) })
                }
            }
        }

        // ---------------------------------------------------------------- presets
        val own = Radio.userPresets.collectAsState().value.filter { it.decoder == null }
        SectionTitle(tr("Schnellwahl"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (BAND_PRESETS + own).forEach { p ->
                Surface(
                    onClick = { Radio.applyPreset(p.freq, p.demod, p.step, p.bandwidth) },
                    color = Surface1,
                    shape = RoundedCornerShape(Corner.M),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = Type.Body)
                        Text(
                            listOf(p.hint, p.demod.label).filter { it.isNotBlank() }.joinToString(" · ") + if (p.hf && !hfCapable()) tr(" · KW-Stick") else "",
                            color = if (p.hf && !hfCapable()) Warn else TextDim,
                            fontSize = Type.Hint,
                        )
                    }
                    // as its own entry in the navigation, like a digital decoder
                    FavoriteStar(bandFavoriteKey(p))
                    }
                }
            }
        }

        Text(tr("Eigene Einträge: Extras → Schnellwahl"), color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 4.dp))

        // ---------------------------------------------------------------- memories
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(tr("Speicherkanäle"), Modifier.weight(1f))
            TextButton(onClick = { memSheet = true }) { Text(tr("Alle verwalten")) }
        }
        if (memories.isEmpty()) {
            Text(tr("Mit dem Stern speicherst du die aktuelle Frequenz samt Modulation."), color = TextDim, fontSize = Type.Label)
        } else {
            val groups = Radio.memoryGroups.filter { g -> memories.any { it.group == g } }
            // a remembered filter whose group is now empty (last channel moved) would hide everything
            if (memGroup != null && (memGroup !in groups || groups.size <= 1)) memGroup = null
            if (groups.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = memGroup == null, onClick = { memGroup = null }, label = { Text(tr("Alle"), maxLines = 1, softWrap = false) })
                    groups.forEach { g -> FilterChip(selected = memGroup == g, onClick = { memGroup = g }, label = { Text(app.pocketspectra.data.Memory.groupLabel(g), maxLines = 1, softWrap = false) }) }
                }
            }
            FlowRow(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                memories.filter { memGroup == null || it.group == memGroup }.take(40).forEach { m ->
                    Surface(
                        color = if (m.freq == a.freq) Selected else Surface1, border = selectedBorder(m.freq == a.freq),
                        shape = RoundedCornerShape(Corner.M),
                        modifier = Modifier
                            .clip(RoundedCornerShape(Corner.M))
                            .combinedClickable(onClick = { Radio.tuneMemory(m) }, onLongClick = { memSheet = true }),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(m.name, fontWeight = FontWeight.SemiBold, fontSize = Type.Body)
                            Text("${formatFreq(m.freq)} · ${m.demod.label}", color = TextDim, fontSize = Type.Hint)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (keypad) {
        FrequencyKeypadDialog(a.freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.tuneOrStart(it)
        }
    }
    if (saveDialog) SaveMemoryDialog(a.freq, memGroup ?: app.pocketspectra.data.Memory.DEFAULT_GROUP, onDismiss = { saveDialog = false })
    if (memSheet) MemorySheet(a.freq, onDismiss = { memSheet = false })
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
                tr("Dein Stick liegt ca. {0} ppm daneben ({1} Sender). Korrektur übernehmen?", kotlin.math.abs(sug.deltaPpm), sug.stations),
                fontSize = Type.Label,
            )
            Row(Modifier.padding(top = 4.dp)) {
                androidx.compose.material3.TextButton(onClick = { Radio.answerPpmSuggestion(true) }) { Text(tr("Übernehmen")) }
                androidx.compose.material3.TextButton(onClick = { Radio.answerPpmSuggestion(false) }) { Text(tr("Nein danke")) }
            }
        }
    }
}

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
        Text(tr("Signal"), color = TextDim, fontSize = Type.Hint, modifier = Modifier.width(44.dp))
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
            modifier = Modifier.width(52.dp).padding(start = 6.dp),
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
internal fun RdsPanel(r: app.pocketspectra.sdr.RdsState) {
    Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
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
                if (r.clock.length >= 16) add(tr("Senderzeit ") + r.clock.substring(11, 16))
                if (r.af.isNotEmpty()) add("AF " + r.af.take(6).joinToString(", ") { String.format(app.pocketspectra.i18n.I18n.locale, "%.1f", 87.5 + it / 10.0) })
            }
            if (info.isNotEmpty()) Text(info.joinToString(" · "), color = TextDim, fontSize = Type.Hint, maxLines = 1)
        }
    }
}
