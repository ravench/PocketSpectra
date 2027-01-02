// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.countOf
import app.pocketspectra.data.countChannels
import app.pocketspectra.data.formatMhz
import app.pocketspectra.sdr.CapacityPlus
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.NxdnSite
import app.pocketspectra.sdr.P25Phase2
import app.pocketspectra.sdr.nxdnBaud
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.VoiceCall
import app.pocketspectra.sdr.VoiceChoice
import app.pocketspectra.sdr.VoiceFound
import app.pocketspectra.sdr.VoiceMode
import app.pocketspectra.sdr.VoiceSystem
import app.pocketspectra.sdr.fmLabel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Digitale Sprache: every digital voice mode in one place. "Auto" (the default) detects the mode
 * of each transmission (DMR, dPMR, NXDN48/96, D-STAR, System Fusion, M17, P25) and recognises
 * Tetrapol, a P25 control channel and TETRA while nobody speaks by their type only; a standard picked in the drop-down runs only its decoder
 * (NXDN with its rate detected). DMR, dPMR and NXDN: digital radio voice (amateur repeaters,
 * professional users, digital PMR446): who talks (talk group / target, radio ID, time slot, colour
 * code), call log, speech through the phone speaker. Encrypted calls stay silent. D-STAR and System
 * Fusion (YSF): who transmits (callsigns, repeaters, text, position) and the speech through mbelib.
 * M17, the open amateur mode: callsigns, text, position, speech with Codec 2. A mode whose speech
 * is not played says so.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DigitalVoiceScreen() {
    val fn by Radio.function.collectAsState()
    val calls by Radio.voice.calls.collectAsState()
    val mode by Radio.voiceMode.collectAsState()
    val choice by Radio.voiceChoice.collectAsState()
    val found by Radio.voiceFound.collectAsState()
    val toneHeard by Radio.toneHeard.collectAsState()
    val freq by Radio.voiceFreq.collectAsState()
    val active = fn == Function.DIGIVOICE
    // while a detecting choice searches, nothing is known of the mode yet
    val searching = active && choice.detects && found?.mode == null
    val filterNow = if (searching) 12_500 else mode.filter
    var keypad by rememberSaveable { mutableStateOf(false) }
    var tick by remember { mutableLongStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(active) { while (active) { tick = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    // DMR carries a call on each of its two time slots: every running call is shown
    val now = calls.filter { it.running }
    val scan by Radio.voiceScanner.state.collectAsState()
    val center by Radio.voiceCenter.collectAsState()
    val rate by Radio.voiceRate.collectAsState()
    val raster = mode.raster
    val filterBw by Radio.voiceBw.collectAsState()
    val capacityPlus by Radio.voice.capacityPlus.collectAsState()
    val nxdnSite by Radio.voice.nxdnSite.collectAsState()
    val p25Phase2 by Radio.voice.p25Phase2.collectAsState()

    val cols = listColumns()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.AutoMirrored.Filled.Message,
                title = tr("Digitale Sprache"),
                description = tr("Auto erkennt bei jeder Sendung DMR, dPMR, NXDN, D-STAR, YSF, M17, P25 und TETRA; Tetrapol und P25-Steuerkanäle nur als Netzart. Oder eine Betriebsart fest wählen.") +
                    " " + tr("Ohne Digitalfunk spielt Auto den Kanal als analoges FM.") +
                    " " + tr("Digitaler Sprechfunk: DMR-Relais (meist 438–439 MHz) und dPMR446 (446,0–446,2 MHz). Verschlüsseltes bleibt stumm.") +
                    " " + tr("NXDN48 (6,25 kHz) und NXDN96 (12,5 kHz): wer mit wem spricht, RAN und Sprache.") +
                    " " + tr("D-STAR und YSF: Rufzeichen, Relais und Sprache.") +
                    " " + tr("M17: Rufzeichen, Text, Position und Sprache.") +
                    " " + tr("P25 (Phase 1 und 2): Sprechgruppe, Kennungen und Sprache.") +
                    " " + tr("TETRA: Sprache im Direktmodus (mit Kennungen) und von Basisstationen."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startDigitalVoice() },
                onStop = { Radio.stop() },
                status = if (!active) null else if (now.isNotEmpty()) tr("Gespräch läuft") else found?.system?.let { tr("{0} erkannt", it.title(freq)) }
                    ?: (if (found?.fm == true) listOfNotNull(tr("{0} erkannt", fmLabel()), heardLabel(toneHeard)).joinToString(" · ") else null)
                    ?: if (searching) tr("Sucht die Betriebsart …") else tr("Warte auf Gespräch …"),
                trailing = { if (calls.isNotEmpty()) IconButton(onClick = { Radio.voice.clear() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) } },
            )
        }
        item {
            // flows: with a large font the frequency moves below the mode chips instead of being cut
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VoiceChoiceMenu(choice, found, freq)
                if (!LocalDigitalFrame.current) FrequencySurface(freq, onClick = { keypad = true }, color = Surface2, shape = RoundedCornerShape(Corner.M)) {
                    Text(formatMhz(freq, 5), fontSize = Type.Lead, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                }
            }
            val bw by Radio.voiceBw.collectAsState()
            ScrollRow(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tr("Filter"), color = TextDim, fontSize = Type.Label)
                listOf(0, 6_250, 8_000, 10_000, 12_500, 16_000, 25_000).forEach { w ->
                    FilterChip(
                        selected = bw == w, modifier = Modifier.keepVisible(bw == w), onClick = { Radio.setVoiceBw(w) },
                        label = { Text(if (w == 0) tr("Auto") else app.pocketspectra.data.formatBandwidth(w), maxLines = 1, softWrap = false) },
                    )
                }
            }
            Text(
                if (bw == 0 && searching) tr("Auto: 12,5 kHz beim Suchen (dPMR, NXDN48 und D-STAR mit eigenem 8-kHz-Filter daneben), dann das Filter der gefundenen Betriebsart.")
                else if (bw == 0) tr("Auto: {0} kHz, am besten für {1}. Schmaler gegen starke Nachbarn, breiter bei Versatz.", when (mode.filter) { 12_500 -> app.pocketspectra.data.localDecimal("12,5"); 10_000 -> "10"; else -> "8" }, mode.label)
                else tr("Gilt sofort und auch für die Kanalsuche."),
                color = TextDim, fontSize = Type.Hint,
            )
            if (mode == VoiceMode.DPMR) {
                Text(tr("PMR446-Kanal"), color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 6.dp))
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    app.pocketspectra.sdr.Pmr446.dpmrChannels.forEachIndexed { i, f ->
                        FilterChip(selected = freq == f, onClick = { Radio.setVoiceFreq(f) }, label = { Text("${i + 1}", fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                    }
                }
            }
            if (choice.modes.any { it.speech }) VoiceSquelch(active, scan.running)
            notPlayedLine(choice, found, mode)?.let { Text(it, color = Warn, fontSize = Type.Hint, modifier = Modifier.padding(top = 8.dp)) }
        }
        found?.system?.let { s -> if (active) item { RecognisedCard(s, found!!, freq) } }
        item {
            if (!LocalDigitalFrame.current) VoiceSpectrum()
            if (active) {
                Text(
                    if (scan.running) tr("Kanalsuche: Stick empfängt 1,92 MHz auf einmal")
                    else tr("Fester Kanal: Stick nur 240 kHz breit (spart Akku und Rechenleistung). Antippen wählt einen Kanal."),
                    color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        capacityPlus?.let { c -> if (active && mode == VoiceMode.DMR) item { CapacityPlusCard(c) } }
        nxdnSite?.let { c -> if (active && mode.nxdnBaud > 0) item { NxdnSiteCard(c) } }
        p25Phase2?.let { c -> if (active && mode == VoiceMode.P25) item { P25Phase2Card(c) } }
        val nowKeys = callKeys(now)
        cardsIndexed(cols, now, key = { i, _ -> "now-${nowKeys[i]}" }) { _, c -> CallCard(c, highlight = true) }
        // Auto listens on the channel set; the channel search looks for one mode (Auto there comes later)
        item { if (choice == VoiceChoice.AUTO) AutoScanHint() else VoiceScanCard(scan, active, mode, freq) }
        if (scan.hits.isNotEmpty()) {
            item { SectionTitle(tr("Gefundene Kanäle ({0})", scan.hits.size)) }
            cards(cols, scan.hits, key = { "hit-${it.freq}" }) { h ->
                FrequencySurface(
                    h.heardHz,
                    // where the signal is: a hit of «Frei» carries the decoder's frequency error
                    selected = h.freq == freq || h.heardHz == freq,  // announced, not only drawn
                    onClick = { Radio.setVoiceFreq(h.heardHz) },
                    color = if (h.freq == freq || h.heardHz == freq) Selected else Surface1, border = selectedBorder(h.freq == freq || h.heardHz == freq),
                    shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(formatMhz(h.heardHz, 5), fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                        Text(
                            tr("{0} · zuletzt {1}", countOf(h.count, tr("Mal||einmal"), tr("Mal")), callTime.format(Date(h.lastSeen))),
                            color = TextDim, fontSize = Type.Caption, maxLines = 1, softWrap = false,
                        )
                    }
                }
            }
        }
        item { SectionTitle(if (calls.isEmpty()) tr("Gespräche") else tr("Gespräche ({0})", calls.size)) }
        if (calls.isEmpty()) {
            item {
                Text(
                    if (active) tr("Warte auf ein Gespräch … Ein Relais in der Nähe findest du z. B. auf repeatermap.de.") else tr("Frequenz oben antippen, Betriebsart wählen und Empfang starten."),
                    color = TextDim, fontSize = Type.Body,
                )
            }
        }
        // two calls of one poll can start in the same millisecond: keys made unique (else a crash)
        val ended = calls.filter { !it.running }
        val keys = callKeys(ended)
        cardsIndexed(cols, ended, key = { i, _ -> keys[i] }) { _, c -> CallCard(c, highlight = false) }
    }
    // the keypad says what the range is instead of ignoring a frequency outside it
    if (keypad) FrequencyKeypadDialog(freq, onDismiss = { keypad = false }, range = 24_000_000L..1_766_000_000L) {
        keypad = false
        Radio.setVoiceFreq(it)
    }
    if (tick < 0) Text("")  // reading tick refreshes the running call duration
}

/** The choice as a drop-down: "Auto ▾" (with what it found, "Auto · DMR") and the standards. */
@Composable
internal fun VoiceChoiceMenu(choice: VoiceChoice, found: VoiceFound?, freq: Long) {
    var open by remember { mutableStateOf(false) }
    val what = found?.mode?.label ?: found?.system?.title(freq) ?: if (found?.fm == true) fmLabel() else null
    val label = if (!choice.detects || what == null) choice.label else if (choice == VoiceChoice.AUTO) "${choice.label} · $what" else what
    androidx.compose.foundation.layout.Box {
        Surface(
            onClick = { open = true }, color = Surface2, shape = RoundedCornerShape(Corner.M),
            border = androidx.compose.foundation.BorderStroke(1.dp, Accent),
            modifier = Modifier.semantics { contentDescription = tr("Betriebsart: {0}", label) },
        ) {
            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = Type.Lead, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                Icon(Icons.Default.ArrowDropDown, null, tint = Accent)
            }
        }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            VoiceChoice.entries.forEach { c ->
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        Column {
                            Text(c.label, fontWeight = if (c == choice) FontWeight.Bold else FontWeight.Normal)
                            choiceHint(c)?.let { Text(it, color = TextDim, fontSize = Type.Caption) }
                        }
                    },
                    onClick = { open = false; if (c != choice) Radio.setVoiceChoice(c) },
                )
            }
        }
    }
}

/** The second line of a choice in the drop-down. */
internal fun choiceHint(c: VoiceChoice): String? = when (c) {
    VoiceChoice.AUTO -> tr("erkennt die Betriebsart jeder Sendung")
    VoiceChoice.NXDN -> tr("NXDN48 und NXDN96, Rate erkannt")
    else -> null
}

/**
 * The line for a mode whose speech the app does not play yet ([VoiceMode.speech] false), for the mode
 * in effect: the one chosen, or the one a detecting choice found; null when it speaks.
 */
internal fun notPlayedLine(choice: VoiceChoice, found: VoiceFound?, mode: VoiceMode): String? {
    val m = if (choice.detects) found?.mode else mode
    return if (m == null || m.speech) null else tr("Sprache bei {0} wird noch nicht wiedergegeben.", m.label)
}

/**
 * A system Auto recognised without decoding it: its type, level and SNR (TETRA Direct Mode: its
 * bursts per second and when the last came), and where the app has one, a way into its network display.
 */
@Composable
internal fun RecognisedCard(s: VoiceSystem, f: VoiceFound, freq: Long) {
    val sig by Radio.signal.collectAsState()
    val snr by Radio.snr.collectAsState()
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s.title(freq), fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
            Text(
                listOfNotNull(
                    tr("Pegel {0} dB", sig.db.toInt()),
                    snr?.let { tr("SNR {0} dB", it.toInt()) },
                    if (s == VoiceSystem.TETRA_DMO) tr("{0} Bursts/s", app.pocketspectra.data.localDecimal(String.format(java.util.Locale.ROOT, "%.1f", f.dmoPerSecond).replace('.', ','))) else null,
                    if (s == VoiceSystem.TETRA_DMO && f.dmoAgeMs >= 0) tr("zuletzt vor {0} s", f.dmoAgeMs / 1000) else null,
                ).joinToString(" · "),
                fontSize = Type.Body,
            )
            Text(
                if (s == VoiceSystem.TETRA_DMO) tr("Direktmodus von Funkgerät zu Funkgerät: noch kein Gespräch zu lesen.")
                else if (s == VoiceSystem.TETRA) tr("Netz erkannt, gerade kein Gespräch auf diesem Träger.") else tr("Nur die Netzart wird erkannt, keine Sprache und kein Verkehr."),
                color = TextDim, fontSize = Type.Hint,
            )
            s.function?.let { fn ->
                OutlinedButton(onClick = { Radio.openNetworkDisplay(fn, freq); DigitalNav.select(fn.name) }) { Text(tr("Netzanzeige öffnen")) }
            }
        }
    }
}

/** Auto: the channel search needs one mode. */
@Composable
private fun AutoScanHint() {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(tr("Kanalsuche"), fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
            Text(tr("Auto hört auf dem eingestellten Kanal. Für die Kanalsuche oben eine Betriebsart wählen."), color = TextDim, fontSize = Type.Hint)
        }
    }
}

/** Level squelch: mutes the speech of weak (garbled) signals; the call list keeps running. */
@Composable
private fun VoiceSquelch(active: Boolean, scanning: Boolean) {
    val sq by Radio.voiceSquelch.collectAsState()
    val sig by Radio.signal.collectAsState()
    Text(tr("Rauschsperre (Squelch)"), color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 8.dp))
    SignalMeter(if (active && !scanning) sig.db else -120f, sq)
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Slider(value = sq, onValueChange = { Radio.setVoiceSquelch(it) }, valueRange = -100f..-10f, modifier = Modifier.weight(1f))
        Text(
            if (sq <= -99f) tr("Aus") else "${sq.toInt()} dB",
            color = TextDim, fontSize = Type.Label,
            modifier = Modifier.width(64.dp).padding(start = 8.dp),
        )
    }
    Text(
        if (active && sq > -99f && !sig.squelchOpen && !scanning) tr("Signal unter der Schwelle: Ton stumm, die Gesprächsliste läuft weiter.")
        else tr("Schaltet den Ton bei schwachen, verstümmelten Signalen ab. Die Kanalsuche hat ihre eigene Erkennung."),
        color = TextDim, fontSize = Type.Hint,
    )
}

private val callTime get() = SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale)  // per use: language may change

/** Channel scan: band or own range, start/stop, what it does right now, "Weiter" and "Hier bleiben". */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun VoiceScanCard(scan: app.pocketspectra.sdr.ScanState, active: Boolean, mode: VoiceMode, freq: Long, ownFirst: Boolean = false) {
    // while the search runs the bands stay as they were at its start: "± 500 kHz" is the range
    // being searched, not one that follows every channel heard
    val bands = remember(mode, if (scan.running) null else freq) { Radio.voiceBands() }
    var band by rememberSaveable(mode) { mutableIntStateOf(0) }  // per mode: the modes have different bands
    var own by rememberSaveable { mutableStateOf(ownFirst) }  // the own range instead of a band
    val b = bands[band.coerceIn(0, bands.size - 1)]
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(tr("Kanalsuche"), fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
            Text(
                tr("Sucht {0}-Kanäle, hält bei Gesprächen, 2 s nach Ende weiter.", mode.label),
                color = TextDim, fontSize = Type.Hint,
            )
            // wraps: with a large font on a narrow phone the own range would otherwise sit off screen
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                bands.forEachIndexed { i, x ->
                    FilterChip(selected = !own && i == band, enabled = !scan.running, onClick = { band = i; own = false }, label = { Text(x.name, maxLines = 1, softWrap = false) })
                }
                FilterChip(selected = own, enabled = !scan.running, onClick = { own = true }, label = { Text(tr("Eigener Bereich"), maxLines = 1, softWrap = false) })
            }
            val range = if (own) ownVoiceRange(mode, enabled = !scan.running) else null
            if (!own) {
                Text(
                    "${formatMhz(b.from, 4).removeSuffix(" MHz")} – ${formatMhz(b.to, 4)} · ${countChannels(((b.to - b.from) / b.raster + 1).toInt())}",
                    color = TextDim, fontSize = Type.Caption,
                )
            }
            if (scan.running) {
                Text(
                    scan.current?.let { "${scan.status} · ${formatMhz(it.freq, 5)}" } ?: scan.status,
                    color = if (scan.current != null) Good else TextMain, fontSize = Type.Body,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { Radio.voiceScanner.skip() }, enabled = scan.current != null) { Text(tr("Weiter")) }
                    Button(onClick = { Radio.stopVoiceScan() }) { Text(tr("Hier bleiben")) }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { (if (own) range?.let { Radio.voiceRangeBand(it) } else b)?.let { Radio.startVoiceScan(it) } },
                        enabled = !own || range != null,
                    ) { Text(if (active) tr("Suche starten") else tr("Empfang und Suche starten")) }
                    if (scan.hits.isNotEmpty()) TextButton(onClick = { Radio.voiceScanner.clearHits() }) { Text(tr("Liste leeren")) }
                }
            }
            SkippedChannels(scan, { Radio.voiceScanner.releaseSkipped() })
        }
    }
}

/** "6,25 kHz", "12,5 kHz", "25 kHz": the raster without trailing zeros. */
internal fun rasterLabel(hz: Int) = app.pocketspectra.data.localDecimal(
    java.math.BigDecimal(hz).movePointLeft(3).stripTrailingZeros().toPlainString().replace('.', ','),
) + " kHz"

/** A frequency in MHz for a text field: "430,0125" (the local decimal mark; the field reads both). */
private fun mhzText(hz: Long) = app.pocketspectra.data.localDecimal(
    java.math.BigDecimal(hz).movePointLeft(6).stripTrailingZeros().toPlainString().replace('.', ','),
)

/**
 * The own range of the channel search: start and end in MHz and the raster, kept per voice mode
 * (stored once the user has entered a range that can be searched). Shows why it cannot be searched, or its channels and
 * roughly how long one pass takes. Returns the range when it can be searched, else null.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ownVoiceRange(mode: VoiceMode, enabled: Boolean): app.pocketspectra.sdr.VoiceRange? {
    val stored = remember(mode) { Radio.voiceRange() }
    var fromText by rememberSaveable(mode) { mutableStateOf(mhzText(stored.from)) }
    var toText by rememberSaveable(mode) { mutableStateOf(mhzText(stored.to)) }
    var raster by rememberSaveable(mode) { mutableIntStateOf(stored.raster) }
    val from = parseFrequency(fromText, 6)
    val to = parseFrequency(toText, 6)
    // the pass may take longer over rtl_tcp: checked on the connection in use («Frei»: with the mode's dwell)
    val network = Radio.source.collectAsState().value.network
    val error = app.pocketspectra.sdr.VoiceRange.check(from, to, raster, network, mode)
    val range = if (error == null && from != null && to != null) app.pocketspectra.sdr.VoiceRange(from, to, raster) else null
    // only what the user entered is stored, not the default shown before
    var edited by rememberSaveable(mode) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(range, edited) { if (edited) range?.let { Radio.setVoiceRange(it) } }
    // the message belongs to the field it is about (announced by TalkBack with the field)
    val fromBad = error != null && (from == null || from < app.pocketspectra.sdr.VoiceRange.MIN_HZ || from > app.pocketspectra.sdr.VoiceRange.MAX_HZ)
    // the rest is about the end (unreadable, above the stick's range, not above the start, a pass too long)
    val toBad = error != null && !fromBad && (raster in app.pocketspectra.sdr.VoiceRange.RASTERS || raster == app.pocketspectra.sdr.VoiceRange.FREE)
    val msgOn = if (fromBad) 0 else if (toBad) 1 else -1
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MhzTextField(
            value = fromText, onValueChange = { fromText = it; edited = true }, label = { Text(tr("von MHz"), maxLines = 1) },
            singleLine = true, enabled = enabled, modifier = Modifier.weight(1f), isError = fromBad,
            supportingText = if (msgOn == 0) ({ Text(error!!) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        MhzTextField(
            value = toText, onValueChange = { toText = it; edited = true }, label = { Text(tr("bis MHz"), maxLines = 1) },
            singleLine = true, enabled = enabled, modifier = Modifier.weight(1f), isError = toBad,
            supportingText = if (msgOn == 1) ({ Text(error!!) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
    }
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(tr("Raster"), color = TextDim, fontSize = Type.Label, modifier = Modifier.align(Alignment.CenterVertically))
        app.pocketspectra.sdr.VoiceRange.RASTERS.forEach { r ->
            FilterChip(selected = raster == r, enabled = enabled, onClick = { raster = r; edited = true }, label = { Text(rasterLabel(r), maxLines = 1, softWrap = false) })
        }
        val free = app.pocketspectra.sdr.VoiceRange.FREE
        FilterChip(selected = raster == free, enabled = enabled, onClick = { raster = free; edited = true }, label = { Text(tr("Frei||Raster"), maxLines = 1, softWrap = false) })
    }
    if (range != null) {
        Text(app.pocketspectra.sdr.VoiceRange.summary(range, network, mode), color = TextDim, fontSize = Type.Caption)
        Text(
            if (range.free) tr("Frei: findet Signale überall im Bereich, auch neben jedem Raster, und prüft jedes an seiner gemessenen Mitte. Belegter Kanal: kurze Prüfung, ein Gespräch so lange es dauert.")
            else tr("Belegter Kanal: kurze Prüfung, ein Gespräch so lange es dauert. Der Anfang legt das Raster fest: auf den ersten Kanal setzen."),
            color = TextDim, fontSize = Type.Hint,
        )
    } else if (msgOn < 0 && error != null) {
        Text(error, color = Warn, fontSize = Type.Caption)
    }
    return range
}

/** The repeaters a call names: D-STAR RPT1 (heard on) and RPT2 (goes on to), System Fusion downlink and uplink; null if none. */
internal fun viaText(c: VoiceCall): String? {
    val names = if (c.mode == VoiceMode.YSF) listOf("Downlink", "Uplink") else listOf("RPT1", "RPT2")
    return c.via.mapIndexedNotNull { i, v -> if (v.isEmpty() || i > 1) null else "${names[i]} $v" }.joinToString(" · ").ifEmpty { null }
}

/** One call: target (talk group / called ID / callsign), source, slot, colour code, time, duration. */
@Composable
internal fun CallCard(c: VoiceCall, highlight: Boolean) {
    Surface(color = if (highlight) Selected else Surface1, border = selectedBorder(highlight), shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if ((c.mode == VoiceMode.DMR || c.mode == VoiceMode.P25 || c.mode.nxdnBaud > 0) && c.group) "TG " else tr("an ")) + c.target.ifEmpty { "?" },
                    fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(end = 8.dp),
                )
                // takes the free width; next to a badge on a narrow phone a long callsign wraps instead of pushing the badge out
                Text(tr("von ") + c.source.ifEmpty { "?" }, fontFamily = FontFamily.Monospace, color = Accent, maxLines = 3, modifier = Modifier.weight(1f))
                if (c.encrypted && !c.running) Badge(tr("VERSCHLÜSSELT"), Warn)
                if (c.running) Badge(tr("SPRICHT"), Good)
            }
            // both badges side by side would leave a narrow phone no room for the caller
            if (c.encrypted && c.running) Badge(tr("VERSCHLÜSSELT"), Warn)
            Text(
                listOfNotNull(
                    c.alias.ifEmpty { null },
                    viaText(c),
                    c.position.ifEmpty { null },
                    callTime.format(Date(c.start)),
                    if (c.freq > 0) formatMhz(c.freq, 4) else null,
                    "${c.seconds} s",
                    c.mode.label,
                    c.info.ifEmpty { null },
                    if (!c.mode.speech || (c.mode == VoiceMode.YSF && c.info.startsWith("Data FR"))) tr("ohne Sprache") else null,
                    if ((c.mode == VoiceMode.DMR || c.mode == VoiceMode.P25) || c.mode == VoiceMode.TETRA) && c.slot > 0) tr("Zeitschlitz {0}", c.slot) else null,
                    if (c.colorCode < 0) null else if (c.mode.nxdnBaud > 0) "RAN ${c.colorCode}" else if (c.mode == VoiceMode.P25) "NAC %03X".format(c.colorCode) else tr("Farbcode {0}", c.colorCode),
                ).plus(m17Details(c)).joinToString(" · "),
                color = TextDim, fontSize = Type.Hint,
            )
            if (c.text.isNotEmpty()) Text(c.text, fontSize = Type.Hint, maxLines = 2)
        }
    }
}

/** DMR: the Motorola Capacity Plus system the repeater says it belongs to, with its rest channel, busy channels and sites. */
@Composable
internal fun CapacityPlusCard(c: CapacityPlus) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(if (c.linked) "Linked Capacity Plus" else "Capacity Plus", fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
            capacityPlusLines(c).forEach { Text(it, fontSize = Type.Body) }
            Text(
                tr("Motorola-Bündelfunk: Ruhekanal, Standort, Nachbarn und belegte Kanäle. Die App folgt dem Ruhekanal nicht."),
                color = TextDim, fontSize = Type.Hint,
            )
        }
    }
}

/** NXDN: the control channel's site (RAN, system and site code of its Location ID). */
@Composable
internal fun NxdnSiteCard(c: NxdnSite) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text("NXDN · " + tr("Steuerkanal"), fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
            Text(listOf("RAN ${c.ran}", tr("System {0}", c.system), tr("Standort {0}", c.site)).joinToString(" · "), fontSize = Type.Body)
            Text(
                tr("NXDN-Bündelfunk: Standort aus den Rundsendungen. Die App folgt den Sprechkanälen nicht."),
                color = TextDim, fontSize = Type.Hint,
            )
        }
    }
}

/** P25 phase 2: the site values its scrambling was undone with, or that the signal is there but cannot be read, and why. */
@Composable
internal fun P25Phase2Card(c: P25Phase2) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text("P25 Phase 2 · TDMA", fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
            if (c.readable) {
                Text("WACN %05X · ".format(c.wacn) + tr("System {0}", "%03X".format(c.system)) + " · NAC %03X".format(c.nac), fontSize = Type.Body)
                Text(tr("Kennungen des Netzes, aus dem Signal selbst errechnet; mit ihnen ist es verwürfelt."), color = TextDim, fontSize = Type.Hint)
            } else {
                Text(tr("Signal erkannt, noch nicht lesbar"), color = Warn, fontSize = Type.Body)
                Text(
                    tr("Phase 2 ist mit WACN, System und NAC des Netzes verwürfelt. Die App errechnet sie aus dem Signal, sobald genug davon sauber ankommt; bei schwachem Empfang gelingt das nicht."),
                    color = TextDim, fontSize = Type.Hint,
                )
            }
        }
    }
}

/** Rest channel, busy channels, site and neighbour sites of a Capacity Plus system, one line each (only what was sent). */
internal fun capacityPlusLines(c: CapacityPlus): List<String> = listOfNotNull(
    c.restRepeater?.let { (repeater, slot) -> tr("Ruhekanal LSN {0}: Relais {1}, Zeitschlitz {2}", c.rest, repeater, slot) },
) + when {
    // the three states differ: not known (an unreadable or missed status, or none for 5 s), none busy, the list
    c.busy == null -> listOf(tr("Belegte Kanäle: nicht bekannt"))
    c.busy.isEmpty() -> listOf(tr("Keine belegten Kanäle"))
    else -> c.busy.map { b ->
        val (repeater, slot) = b.repeater
        if (b.private) tr("LSN {0} (Relais {1}, Zeitschlitz {2}): Einzel- oder Datenruf an {3}", b.lsn, repeater, slot, b.id)
        else tr("LSN {0} (Relais {1}, Zeitschlitz {2}): Sprechgruppe {3}", b.lsn, repeater, slot, b.id)
    }
} + listOfNotNull(
    if (c.site > 0) tr("Standort {0}", c.site) else null,
    if (c.neighbours.isNotEmpty()) {
        tr("Nachbarstandorte: {0}", c.neighbours.joinToString(", ") { (site, rest) -> if (rest > 0) "$site (LSN $rest)" else "$site" })
    } else null,
)

/** M17: kind of transmission, channel access number, the repeater and reflector of a repeated stream. */
internal fun m17Details(c: VoiceCall): List<String> = if (c.mode != VoiceMode.M17) emptyList() else listOfNotNull(
    when (c.streamType) {
        'V' -> tr("Sprache 3200")
        'W' -> tr("Sprache + Daten 1600")
        'D' -> tr("Daten")
        'P' -> tr("Paket")
        else -> null
    },
    if (c.can >= 0) "CAN ${c.can}" else null,
    c.via.getOrNull(0)?.ifEmpty { null }?.let { tr("über {0}", it) },
    c.via.getOrNull(1)?.ifEmpty { null }?.let { tr("Reflektor {0}", it) },
    if (c.signed) tr("signiert") else null,
)

/** List keys of the ended calls, unique even for two calls started in the same millisecond. */
internal fun callKeys(calls: List<app.pocketspectra.sdr.VoiceCall>) = uniqueKeys(calls) { "${it.start}-${it.slot}-${it.mode}" }


/** The spectrum around the voice channel: 240 kHz, or 1.92 MHz while the channel search runs. */
@Composable
fun VoiceSpectrum() {
    val fn by Radio.function.collectAsState()
    val mode by Radio.voiceMode.collectAsState()
    val freq by Radio.voiceFreq.collectAsState()
    val active = fn == Function.DIGIVOICE
    val scan by Radio.voiceScanner.state.collectAsState()
    val center by Radio.voiceCenter.collectAsState()
    val rate by Radio.voiceRate.collectAsState()
    val raster = mode.raster
    val filterBw by Radio.voiceBw.collectAsState()
    val choice by Radio.voiceChoice.collectAsState()
    val found by Radio.voiceFound.collectAsState()
    val autoBw = if (active && choice.detects && found?.mode == null) 12_500 else mode.filter
          val focus by Radio.focus.collectAsState()
          // two fingers zoom as in the radio (also during the channel search); Fokus sets its own view
          val (zoom, onZoom) = rememberPinchZoom((rate / 240_000f).coerceAtLeast(1f))
          androidx.compose.foundation.layout.Box {
            // 240 kHz around the channel; while scanning the stick sees 1.92 MHz (zoomed the same)
            SpectrumWaterfall(
                modifier = Modifier.fillMaxWidth().height(120.dp),
                active = active,
                centerHz = if (active && center > 0) center else freq,
                spanHz = rate,
                markerHz = freq,
                markerWidthHz = if (filterBw > 0) filterBw else autoBw,
                zoom = if (focus) focusZoom(rate, if (filterBw > 0) filterBw else autoBw) else zoom,
                onZoom = if (focus) null else onZoom,
                chipsTop = 6.dp,
                snapHz = raster,
                onTap = if (active && !scan.running) ({ f -> Radio.setVoiceFreq(f) }) else null,  // already on the raster (snapHz)
                // dragging moves the channel by whole raster steps, as the tap only on a fixed channel
                onDrag = if (active && !scan.running) ({ d -> Radio.setVoiceFreq(Radio.voiceFreq.value + d) }) else null,
            )
            Row(Modifier.align(androidx.compose.ui.Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (active && !scan.running) MarkSpurButton(freq, if (filterBw > 0) filterBw else autoBw)
                FocusChip()
            }
          }
}
