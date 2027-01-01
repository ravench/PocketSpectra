// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import app.pocketspectra.data.countOf
import app.pocketspectra.data.countChannels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketspectra.data.BAND_PLAN
import app.pocketspectra.data.formatBandwidth
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Radio
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What to scan: the visible spectrum, stored channels, a band from the band plan or a free range. */
// the label is looked up at use: an enum is built once per process, before a language switch
private enum class ScanSource(private val key: String) {
    SPECTRUM(N("Spektrum")), MEMORY(N("Speicher")), BAND(N("Band")), RANGE(N("Bereich"));
    val label: String get() = tr(key)
}

/** Bands that make sense to scan (channelised, not a single frequency, not digital-only). */
private val SCAN_BANDS = BAND_PLAN.filter {
    it.end - it.start >= it.step * 4L && it.step >= 5_000 && it.end - it.start <= 40_000_000 &&
        it.category != app.pocketspectra.data.BandCategory.DIGITAL
}.sortedBy { it.start }

/** Why the range cannot be scanned (one sentence for the screen), null if it can. */
internal fun rangeScanProblem(start: Long?, end: Long?, step: Int): String? = when {
    start == null || end == null -> tr("In MHz eingeben, z. B. 430,000.")
    end <= start -> tr("Ende muss über dem Anfang liegen.")
    step > 0 && (end - start) / step > app.pocketspectra.sdr.MAX_RANGE_CHANNELS ->
        tr("Höchstens {0} Kanäle: Bereich kleiner oder Raster gröber.", app.pocketspectra.sdr.MAX_RANGE_CHANNELS)
    else -> null
}

/** Scanner set-up (source, threshold, hang time) and the list of hits. */
@Composable
fun ScannerPanel() {
    val st by Radio.scanner.state.collectAsState()
    val a by Radio.analog.collectAsState()
    val memories by Radio.memories.collectAsState()
    var source by rememberSaveable { mutableStateOf(ScanSource.SPECTRUM) }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var bandIdx by rememberSaveable { mutableIntStateOf(SCAN_BANDS.indexOfFirst { it.nameDe == "2-m-Band" }.coerceAtLeast(0)) }
    var startMhz by rememberSaveable { mutableStateOf("144.000") }
    var endMhz by rememberSaveable { mutableStateOf("146.000") }
    var step by rememberSaveable { mutableIntStateOf(12_500) }
    var threshold by remember { mutableFloatStateOf(Radio.prefs.scanThreshold) }
    var autoSq by remember { mutableStateOf(Radio.prefs.scanAuto) }
    var hang by remember { mutableFloatStateOf(Radio.prefs.scanHangMs / 1000f) }
    var saveHit by remember { mutableStateOf<Long?>(null) }

    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(tr("Scanner"), fontWeight = FontWeight.Bold, fontSize = Type.Large)

            if (st.running) {
                Text(
                    tr("Der Scanner läuft – Bedienung direkt unter dem Spektrum."),
                    color = TextDim, fontSize = Type.Caption,
                )
            } else {
                // ---- what to scan
                ScrollRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                    ScanSource.entries.forEach { s ->
                        FilterChip(selected = source == s, modifier = Modifier.keepVisible(source == s), onClick = { source = s }, label = { Text(s.label, maxLines = 1, softWrap = false) }, enabled = !st.running)
                    }
                }
                when (source) {
                    ScanSource.SPECTRUM -> {
                        val ch = Radio.visibleChannels()
                        Text(
                            if (ch.isEmpty()) tr("Kein Bereich sichtbar.")
                            else tr("Sichtbarer Bereich um {0}: {1} – {2} · {3} im {4}-Raster · {5}", formatFreq(a.freq), formatFreq(ch.first().freq), formatFreq(ch.last().freq), countChannels(ch.size), formatBandwidth(a.step), a.demod.label),
                            color = TextDim, fontSize = Type.Caption,
                        )
                        Text(tr("Mit Zwei-Finger-Zoom im Spektrum wird der Bereich kleiner."), color = TextDim, fontSize = Type.Hint)
                    }
                    ScanSource.MEMORY -> {
                        val n = Radio.memoryChannels(group).size
                        ScrollRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = group == null, modifier = Modifier.keepVisible(group == null), onClick = { group = null }, label = { Text(tr("Alle"), maxLines = 1, softWrap = false) }, enabled = !st.running)
                            Radio.memoryGroups.filter { g -> memories.any { it.group == g } }.forEach { g ->
                                FilterChip(selected = group == g, modifier = Modifier.keepVisible(group == g), onClick = { group = g }, label = { Text(app.pocketspectra.data.Memory.groupLabel(g), maxLines = 1, softWrap = false) }, enabled = !st.running)
                            }
                        }
                        Text(
                            if (n == 0) tr("Keine Speicherkanäle mit Scan-Haken. Speichere zuerst Kanäle.") else countChannels(n),
                            color = TextDim,
                            fontSize = Type.Caption,
                        )
                    }
                    ScanSource.BAND -> {
                        var open by remember { mutableStateOf(false) }
                        val b = SCAN_BANDS[bandIdx.coerceIn(0, SCAN_BANDS.lastIndex)]
                        Box {
                            AssistChip(
                                onClick = { open = true },
                                enabled = !st.running,
                                label = { FitText("${b.name} · ${formatFreq(b.start)}–${formatFreq(b.end)} · ${b.demod.label}") },
                            )
                            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                SCAN_BANDS.forEachIndexed { i, band ->
                                    DropdownMenuItem(
                                        text = { Text("${band.name}  (${formatFreq(band.start)})") },
                                        onClick = { bandIdx = i; open = false },
                                    )
                                }
                            }
                        }
                        Text(
                            tr("{0} im {1}-Raster", countChannels(Radio.bandChannels(b).size), formatBandwidth(b.step)),
                            color = TextDim,
                            fontSize = Type.Caption,
                        )
                    }
                    ScanSource.RANGE -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MhzTextField(
                                value = startMhz, onValueChange = { startMhz = it }, label = { Text(tr("von MHz")) },
                                singleLine = true, enabled = !st.running, modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            )
                            MhzTextField(
                                value = endMhz, onValueChange = { endMhz = it }, label = { Text(tr("bis MHz")) },
                                singleLine = true, enabled = !st.running, modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            )
                        }
                        ScrollRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(5_000, 8_333, 10_000, 12_500, 25_000, 100_000).forEach { s ->
                                FilterChip(selected = step == s, modifier = Modifier.keepVisible(step == s), onClick = { step = s }, label = { Text(formatBandwidth(s), maxLines = 1, softWrap = false) }, enabled = !st.running)
                            }
                        }
                        Text(tr("Modulation: {0} (oben wählbar)", a.demod.label), color = TextDim, fontSize = Type.Caption)
                        // why "Scannen" would not start
                        rangeScanProblem(parseFrequency(startMhz, 6), parseFrequency(endMhz, 6), step)?.let {
                            Text(it, color = Warn, fontSize = Type.Caption)
                        }
                    }
                }

                // ---- sensitivity
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    FitText(tr("Schwelle"), maxSize = Type.Label, modifier = Modifier.width(78.dp).padding(end = 8.dp), alignment = Alignment.CenterStart)
                    FilterChip(selected = autoSq, onClick = { autoSq = true; Radio.prefs.scanAuto = true }, label = { Text(tr("Auto"), maxLines = 1, softWrap = false) })
                    Spacer(Modifier.width(6.dp))
                    FilterChip(selected = !autoSq, onClick = { autoSq = false; Radio.prefs.scanAuto = false }, label = { Text(tr("Von Hand"), maxLines = 1, softWrap = false) })
                }
                if (!autoSq) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.width(78.dp))
                        Slider(
                            value = threshold,
                            onValueChange = { threshold = it; Radio.prefs.scanThreshold = it },
                            valueRange = 4f..30f,
                            modifier = Modifier.weight(1f),
                        )
                        Text("${threshold.toInt()} dB", color = TextDim, fontSize = Type.Caption, modifier = Modifier.width(48.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FitText(tr("Nachlauf"), maxSize = Type.Label, modifier = Modifier.width(78.dp).padding(end = 8.dp), alignment = Alignment.CenterStart)
                    Slider(
                        value = hang,
                        onValueChange = { hang = it; Radio.prefs.scanHangMs = (it * 1000).toInt() },
                        valueRange = 0f..10f,
                        modifier = Modifier.weight(1f),
                    )
                    Text(String.format(app.pocketspectra.i18n.I18n.locale, "%.1f s", hang), color = TextDim, fontSize = Type.Caption, modifier = Modifier.width(48.dp))
                }
                Text(
                    if (autoSq) tr("Auto: Schwelle folgt dem Rauschen. Bei NFM/AM prüft der Scanner jeden Fund per Rauschsperre und lernt Störträger.")
                    else tr("Schwelle = wie weit ein Signal über dem Rauschen liegen muss. Kleiner = empfindlicher, aber mehr Fehlalarme."),
                    color = TextDim,
                    fontSize = Type.Hint,
                )


                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                    BigActionButton(
                        tr("Scannen"),
                        false,
                        onClick = {
                            if (st.running) {
                                Radio.stopScan()
                            } else {
                                val ch = when (source) {
                                    ScanSource.SPECTRUM -> Radio.visibleChannels()
                                    ScanSource.MEMORY -> Radio.memoryChannels(group)
                                    ScanSource.BAND -> Radio.bandChannels(SCAN_BANDS[bandIdx])
                                    ScanSource.RANGE -> {
                                        val s = parseFrequency(startMhz, 6)
                                        val e = parseFrequency(endMhz, 6)
                                        if (s == null || e == null || rangeScanProblem(s, e, step) != null) emptyList()
                                        else Radio.rangeChannels(s, e, step, a.demod, a.bandwidth)
                                    }
                                }
                                Radio.startScan(ch)
                            }
                        },
                    )
                }
                if (st.locked.isNotEmpty()) {
                    TextButton(onClick = { Radio.scanner.unlockAll() }) { Text(tr("Sperren aufheben ({0})", st.locked.size)) }
                }
                if (st.falseAlarms > 0 || st.carriers.isNotEmpty()) {
                    Text(
                        trCount(st.falseAlarms, N("Letzter Scan: {0} verworfen||Einzahl"), N("Letzter Scan: {0} verworfen"), countOf(st.falseAlarms, tr("Fehlalarm"), tr("Fehlalarme"))) +
                            (if (st.carriers.isNotEmpty()) trCount(st.carriers.size, N(", {0} Störträger gesperrt||Einzahl"), N(", {0} Störträger gesperrt"), st.carriers.size) else ""),
                        color = TextDim, fontSize = Type.Hint,
                    )
                }
            }

            // ---- hits
            if (st.hits.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Text(tr("Treffer"), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { Radio.scanner.clearHits() }) { Text(tr("Leeren")) }
                }
                val fmt = SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale)
                st.hits.take(30).forEach { h ->
                    FrequencySurface(
                        h.freq,
                        selected = st.current?.freq == h.freq,  // announced, not only drawn
                        onClick = { Radio.applyPreset(h.freq, h.demod, a.step, h.bandwidth) },
                        color = if (st.current?.freq == h.freq) Selected else Surface2, border = selectedBorder(st.current?.freq == h.freq),
                        shape = RoundedCornerShape(Corner.M),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    (if (h.name.isNotEmpty()) "${h.name} · " else "") + formatFreq(h.freq),
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = Type.Body,
                                )
                                Text(
                                    if (h.carrier) tr("Störträger (unmoduliert) · gesperrt")
                                    else tr("{0}× · zuletzt {1} · max. {2} dB · {3}", h.count, fmt.format(Date(h.lastSeen)), h.bestSnr.toInt(), h.demod.label),
                                    color = if (h.carrier) Warn else TextDim,
                                    fontSize = Type.Hint,
                                )
                            }
                            if (h.carrier) {
                                TextButton(onClick = { Radio.scanner.release(h.freq) }) { Text(tr("Freigeben")) }
                            } else {
                                TextButton(onClick = {
                                    Radio.applyPreset(h.freq, h.demod, a.step, h.bandwidth)
                                    saveHit = h.freq
                                }) { Text(tr("Speichern")) }
                            }
                        }
                    }
                }
                Text(tr("Tippen = hinhören (stoppt den Scanner)"), color = TextDim, fontSize = Type.Hint)
            }
        }
    }
    saveHit?.let { f -> SaveMemoryDialog(f, app.pocketspectra.data.Memory.SCAN_GROUP, onDismiss = { saveHit = null }) }
}

/** Compact scanner controls shown right under the spectrum while a scan runs. */
@Composable
fun ScanBar(modifier: Modifier = Modifier) {
    val st by Radio.scanner.state.collectAsState()
    val cur = st.current
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                when {
                    cur != null -> "${if (cur.name.isNotEmpty()) cur.name + " · " else ""}${formatFreq(cur.freq)} · ${st.snr.toInt()} dB"
                    else -> st.status
                },
                fontWeight = FontWeight.SemiBold,
                color = if (cur != null && st.status != tr("Prüfe …")) Good else TextMain,
                fontSize = Type.Body,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Text(
                (if (cur != null) st.status + " · " else "") + countChannels(st.channels) +
                    (if (st.sweepMs > 0) String.format(app.pocketspectra.i18n.I18n.locale, tr(" · Durchlauf %.1f s"), st.sweepMs / 1000.0) else "") +
                    (if (st.locked.isNotEmpty()) trCount(st.locked.size, N(" · {0} gesperrt||Einzahl"), N(" · {0} gesperrt"), st.locked.size) else "") +
                    (if (st.auto && st.threshold > 0f) tr(" · Auto {0} dB", st.threshold.toInt()) else ""),
                color = TextDim, fontSize = Type.Hint, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                ScanBarButton(tr("Stopp"), Modifier.weight(1f), danger = true) { Radio.stopScan() }
                ScanBarButton(tr("Weiter"), Modifier.weight(1f), enabled = cur != null) { Radio.scanner.skip() }
                ScanBarButton(if (st.hold) tr("Lösen") else tr("Halten"), Modifier.weight(1f)) { Radio.scanner.toggleHold() }
                ScanBarButton(tr("Sperren"), Modifier.weight(1f), enabled = cur != null) { Radio.scanner.lockCurrent() }
            }
        }
    }
}

/** Button of the scan bar; the text shrinks instead of wrapping. */
@Composable
private fun ScanBarButton(label: String, modifier: Modifier, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 8.dp),
        colors = if (danger) androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(containerColor = Bad, contentColor = Bg)
        else androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(),
    ) { FitText(label, maxSize = 14.sp) }
}

/**
 * Sonde and channel search: how many channels are skipped for now because their check failed in
 * consecutive sweeps (Scanner: checked again after a few minutes), with "Freigeben" to check them
 * from the next sweep on.
 */
@Composable
fun SkippedChannels(st: app.pocketspectra.sdr.ScanState, onRelease: () -> Unit, modifier: Modifier = Modifier) {
    if (st.skipped.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth()) {
        Text(
            skippedText(st.skipped.size),
            color = TextDim, fontSize = Type.Hint, modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRelease) { Text(tr("Freigeben")) }
    }
}

/** One sentence per number: the languages inflect the whole sentence, not only the noun. */
internal fun skippedText(n: Int): String =
    trCount(n, N("{0} Kanal vorübergehend übersprungen, wird in einigen Minuten neu geprüft"), N("{0} Kanäle vorübergehend übersprungen, werden in einigen Minuten neu geprüft"), n)
