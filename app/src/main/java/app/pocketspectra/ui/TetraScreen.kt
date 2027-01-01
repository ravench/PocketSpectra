// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.data.formatMhz
import app.pocketspectra.sdr.CarrierState
import app.pocketspectra.sdr.FoundCarrier
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.TetraCell
import app.pocketspectra.sdr.TetraQuality
import app.pocketspectra.sdr.TetraSeenCell
import app.pocketspectra.sdr.TetraService
import app.pocketspectra.sdr.TetraStats
import app.pocketspectra.sdr.tetraCellsOnAir
import java.text.SimpleDateFormat

/** TETRA downlink bands in Europe: public safety 390-395 MHz, private networks 420-430 and 460-470 MHz. */
private val TETRA_BANDS = listOf(390_000_000L to 395_000_000L, 420_000_000L to 430_000_000L, 460_000_000L to 470_000_000L)

/** Country of a mobile country code, for the few countries around (the code itself is always shown). */
private fun country(mcc: Int) = when (mcc) {
    262 -> tr("Deutschland"); 232 -> tr("Österreich"); 228 -> tr("Schweiz"); 208 -> tr("Frankreich"); 204 -> tr("Niederlande")
    206 -> tr("Belgien"); 270 -> tr("Luxemburg"); 238 -> tr("Dänemark"); 260 -> tr("Polen"); 230 -> tr("Tschechien"); 222 -> tr("Italien")
    else -> null
}

private fun serviceName(s: TetraService) = when (s) {
    TetraService.REGISTRATION -> tr("Anmeldung nötig")
    TetraService.DEREGISTRATION -> tr("Abmeldung nötig")
    TetraService.PRIORITY_CELL -> tr("Vorrangzelle")
    TetraService.MINIMUM_MODE -> tr("Minimalbetrieb möglich")
    TetraService.MIGRATION -> tr("Fremdnetze (Migration)")
    TetraService.SYSTEM_WIDE -> tr("Systemweite Dienste")
    TetraService.VOICE -> tr("Sprache||TETRA")
    TetraService.CIRCUIT_DATA -> tr("Daten über Verbindung")
    TetraService.PACKET_DATA -> tr("Paketdaten")
    TetraService.ENCRYPTION -> tr("Verschlüsselung")
    TetraService.ADVANCED_LINK -> "Advanced Link"
}

/**
 * TETRA: network display of the trunked radio base stations. Shows only what a cell broadcasts to
 * every terminal (network code, colour code, location area, carrier, services); no calls, no
 * subscribers, no short data.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TetraScreen() {
    val inFrame = LocalDigitalFrame.current  // the digital frame shows frequency and spectrum
    val fn by Radio.function.collectAsState()
    val freq by Radio.tetraFreq.collectAsState()
    val searching by Radio.tetraSearching.collectAsState()
    val cell by Radio.tetra.cell.collectAsState()
    val st by Radio.tetra.stats.collectAsState()
    val seen by Radio.tetra.seen.collectAsState()
    val quality by Radio.tetra.quality.collectAsState()
    val cells = tetraCellsOnAir(seen)
    val active = fn == Function.TETRA
    var keypad by rememberSaveable { mutableStateOf(false) }
    val band = TETRA_BANDS.firstOrNull { freq in it.first..it.second }
    val stepSearch by Radio.tetraStepSearch.collectAsState()
    val carriers by Radio.tetraCarriers.collectAsState()
    val progress by Radio.tetraSearchProgress.collectAsState()
    // what runs, or would run on «Suchen»: a search chosen as spectrum search goes step by step
    // during playback and at a low rate (the same rule as the start)
    val spectrumRunning by Radio.tetraSearchSpectrum.collectAsState()
    val playing = Radio.playback.collectAsState().value != null
    val rate = Radio.analog.collectAsState().value.sampleRate
    val spectrum = if (searching) spectrumRunning else !stepSearch && Radio.spectrumSearchPossible(playing, rate)

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.CellTower,
                title = "TETRA",
                description = tr("TETRA-Netzanzeige: Kennung, Frequenz und Dienste der Basisstation. Ohne Gespräche und Teilnehmer."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startTetra() },
                onStop = { Radio.stop() },
                status = when {
                    !active -> null
                    searching && spectrum -> progress?.let { p ->
                        p.checkingHz?.let { tr("Suche läuft · prüfe {0}", formatMhz(it, 4)) } ?: tr("Suche läuft · Fenster {0} von {1}", p.window, p.windows)
                    } ?: tr("Suche läuft · {0}", formatMhz(freq, 4))
                    searching -> tr("Suche läuft · {0}", formatMhz(freq, 4))
                    cell.valid -> tr("Zelle {0}-{1}", cell.mcc, cell.mnc)
                    st.locked -> tr("TETRA-Träger, warte auf Kennung …")
                    else -> tr("Kein TETRA-Träger")
                },
            )
        }
        item {
            FrequencyField(formatFreq(freq), freq) { keypad = true }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(onClick = { Radio.setTetraFreq(freq - 25_000) }, modifier = Modifier.weight(1f)) { Text("−25 kHz") }
                OutlinedButton(onClick = { Radio.setTetraFreq(freq + 25_000) }, modifier = Modifier.weight(1f)) { Text("+25 kHz") }
            }
        }
        if (!inFrame) item { NetworkSpectrum(active, freq, 25_000, 25_000, { Radio.tetraFreq.value }, focusable = true) { Radio.setTetraFreq(it) } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                TETRA_BANDS.forEach { b ->
                    val sel = band == b
                    Surface(
                        selected = sel,  // announced, not only drawn
                        onClick = { Radio.setTetraFreq(b.first) },
                        color = if (sel) Selected else Surface1, border = selectedBorder(sel),
                        shape = RoundedCornerShape(Corner.S), modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            "${b.first / 1_000_000}–${b.second / 1_000_000}", fontSize = Type.Caption, fontWeight = FontWeight.SemiBold,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Text(tr("Suche"), color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f))
                listOf(false to tr("Spektrum"), true to tr("Schrittweise")).forEach { (step, label) ->
                    val sel = stepSearch == step
                    Surface(
                        selected = sel,  // announced, not only drawn
                        onClick = { Radio.setTetraStepSearch(step) }, enabled = !searching,
                        color = if (sel) Selected else Surface1, border = selectedBorder(sel),
                        shape = RoundedCornerShape(Corner.S), modifier = Modifier.alpha(if (searching) 0.5f else 1f),
                    ) {
                        Text(label, fontSize = Type.Caption, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(
                    if (spectrum) tr("Sieht sich den Bereich im Spektrum an, prüft jeden Träger einmal mit dem Decoder und listet alle.")
                    else tr("Sucht ab hier in 25-kHz-Schritten bis Bandende und hält bei der ersten Zelle."),
                    color = TextDim, fontSize = Type.Hint, modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                // the spectrum search goes through the whole band, the step-by-step one from the tuned carrier to its end
                if (searching) OutlinedButton(onClick = { Radio.stopTetraSearch() }) { Text(tr("Stopp")) }
                else OutlinedButton(onClick = { band?.let { Radio.searchTetraChosen(it.first, it.second) } ?: Radio.searchTetraChosen(freq, freq + 5_000_000) }) { Text(tr("Suchen")) }
            }
        }
        if (spectrum && (carriers.isNotEmpty() || progress != null)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(tr("Gefundene Träger ({0})", carriers.size), Modifier.weight(1f))
                    if (carriers.isNotEmpty() && !searching) IconButton(onClick = { Radio.clearTetraCarriers() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) }
                }
                progress?.takeIf { it.done }?.let { p ->
                    val s = (p.elapsedMs + 500) / 1000
                    val inSync = carriers.count { it.state != CarrierState.NO_SYNC }
                    Text(
                        if (p.skipped > 0) trCount(inSync, N("{0} Fenster ({1} ohne Messung) in {2} s, davon {3} Träger in Sync||Einzahl"), N("{0} Fenster ({1} ohne Messung) in {2} s, davon {3} Träger in Sync"), p.windows, p.skipped, s, inSync)
                        else trCount(inSync, N("{0} Fenster in {1} s, davon {2} Träger in Sync||Einzahl"), N("{0} Fenster in {1} s, davon {2} Träger in Sync"), p.windows, s, inSync),
                        color = TextDim, fontSize = Type.Hint,
                    )
                }
            }
            items(carriers, key = { "c${it.measuredHz}" }) { c -> FoundCarrierRow(c, c.freqHz == freq && active && !searching) }
        }
        if (active) item { CarrierCard(freq, cell, st, quality) }
        if (cell.valid) item { CellCard(cell) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("Gefundene Zellen ({0})", cells.size), Modifier.weight(1f))
                if (seen.isNotEmpty()) IconButton(onClick = { Radio.tetra.clear() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) }
            }
        }
        if (seen.isEmpty()) {
            item { Text(tr("Starte den Empfang, wähle ein Band und tippe auf „Suchen“."), color = TextDim, fontSize = Type.Body) }
        }
        items(cells, key = { "${it.mcc}-${it.mnc}-${it.colour}-${it.dlHz}" }) { c -> SeenCellCard(c, freq) }
        item {
            Text(
                tr("Liest nur die offenen Kenndaten der Basisstation, keine Gespräche, Teilnehmer oder Kurznachrichten. Fremde Nachrichten abzuhören oder weiterzugeben ist in vielen Ländern verboten, in Deutschland strafbar (§ 5, § 27 TDDDG)."),
                color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setTetraFreq(it)
        }
    }
}

/** One carrier of the spectrum search: frequency, level and what the decoder made of it; a tap tunes to it. */
@Composable
private fun FoundCarrierRow(c: FoundCarrier<TetraCell>, tuned: Boolean) {
    FrequencySurface(
        c.freqHz,
        selected = tuned,  // announced, not only drawn
        onClick = { Radio.setTetraFreq(c.freqHz) },
        color = if (tuned) Selected else Surface1, border = selectedBorder(tuned), shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row {
                Text(formatMhz(c.freqHz, 4), fontWeight = FontWeight.SemiBold, fontSize = Type.Body, modifier = Modifier.weight(1f))
                Text("%.0f dB".format(app.pocketspectra.i18n.I18n.locale, c.levelDb), color = TextDim, fontSize = Type.Caption)
            }
            Text(tetraCarrierText(c), color = if (c.state == CarrierState.NO_SYNC) TextDim else Color.Unspecified, fontSize = Type.Caption)
        }
    }
}

/**
 * What the decoder made of a carrier of the spectrum search, in one line: only what the cell
 * broadcasts about itself (network, colour code, location area, main or second carrier).
 */
internal fun tetraCarrierText(c: FoundCarrier<TetraCell>): String {
    val cell = c.info
    return when {
        c.state == CarrierState.NO_SYNC -> tr("kein TETRA-Signal erkannt")
        cell == null -> tr("TETRA-Bursts, keine Kennung gelesen")
        else -> listOfNotNull(
            tr("Zelle {0}-{1}", cell.mcc, cell.mnc), tr("Farbcode {0}", cell.colour),
            if (cell.sysinfo) tr("Ortsbereich {0}", cell.la) else null,
            if (!cell.sysinfo || cell.dlHz <= 0) null else if (cell.isMainCarrier(c.freqHz)) tr("Hauptträger") else tr("Zweitträger"),
        ).joinToString(" · ")
    }
}

/** The cell's identity, carriers, announced parameters, services and security. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CellCard(c: TetraCell) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("MCC ${c.mcc} · MNC ${c.mnc}", fontSize = Type.Title, fontWeight = FontWeight.SemiBold)
            country(c.mcc)?.let { Text(it, color = TextDim, fontSize = Type.Caption) }
            InfoRow(tr("Farbcode"), "${c.colour}")
            if (c.sysinfo) {
                InfoRow(tr("Ortsbereich"), "${c.la}")
                if (c.dlHz > 0) InfoRow(tr("Hauptträger"), formatMhz(c.dlHz, 4))
                c.ulHz?.let { InfoRow(tr("Uplink"), formatMhz(it, 4)) }
                InfoRow(
                    tr("Kanal"),
                    tr("Band {0} · Nr. {1} · Ablage {2}", c.band, c.carrier, offsetText(c.offsetHz)) +
                        (c.duplexHz?.let { " · " + tr("Duplex {0}", formatMhz(it, if (it % 1_000_000 == 0L) 0 else 1)) } ?: "") +
                        if (c.reverse) " · " + tr("umgekehrt") else "",
                )
                InfoRow(tr("Verschlüsselung"), encryptionText(c))
                if (c.encrypted && c.extServices) InfoRow(tr("Unverschlüsselte Funkgeräte"), if (c.class1) tr("zugelassen") else tr("nicht zugelassen"))
                if (c.extServices) InfoRow(tr("Authentisierung"), if (c.authRequired) tr("verlangt") else tr("nicht verlangt"))
                InfoRow(tr("Zugang ab"), "${c.rxlevMinDbm} dBm")
                c.txMaxDbm?.let { Text(tr("Funkgerät max. {0} dBm", it), color = TextDim, fontSize = Type.Caption, modifier = Modifier.align(Alignment.End)) }
                InfoRow(tr("Zugangsparameter"), "${c.accessDbm} dBm")
                InfoRow(tr("Weitere Kontrollkanäle"), "${c.secondaryCch}")
                InfoRow(
                    tr("Verbindungsabbruch"),
                    c.dlTimeoutS?.let { tr("nach {0} s ohne Empfang", String.format(app.pocketspectra.i18n.I18n.locale, "%.1f", it)) } ?: tr("aus"),
                )
            }
            InfoRow(
                tr("Auslastung"),
                when (c.cellLoad) { 1 -> tr("niedrig"); 2 -> tr("mittel"); 3 -> tr("hoch"); else -> tr("unbekannt") },
            )
            InfoRow(
                tr("Trägerbetrieb"),
                when (c.sharing) { 1 -> tr("Träger geteilt"); 2 -> tr("Kontrollkanal geteilt"); 3 -> tr("Verkehrsträger geteilt"); else -> tr("durchgehend") },
            )
            InfoRow(
                tr("Nachbarzellen"),
                when (c.neighbourBcast) { 3 -> tr("gesendet, auch auf Anfrage"); 2 -> tr("gesendet"); 1 -> tr("auf Anfrage"); else -> tr("nicht angekündigt") },
            )
            InfoRow(tr("Zeitschlitz"), "${c.tn} · " + tr("Rahmen {0} · Multirahmen {1}", c.fn, c.mn))
            if (c.sysinfo) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TetraService.entries.filter { c.service(it.bit) }.forEach { s ->
                        Surface(color = Surface2, shape = RoundedCornerShape(Corner.S)) {
                            Text(serviceName(s), fontSize = Type.Caption, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                    }
                }
            }
            Text(tr("Systemcode {0}", c.systemCode), color = TextDim, fontSize = Type.Caption, fontFamily = FontFamily.Monospace)
            Text(
                tr("Alles hier sendet die Zelle offen an jedes Funkgerät. Die Liste der Nachbarzellen und alle anderen Meldungen liest die App nicht."),
                color = TextDim, fontSize = Type.Hint,
            )
        }
    }
}

/** Carrier offset for the channel line: 0, +6,25, -6,25 or +12,5 kHz. */
private fun offsetText(hz: Int) =
    if (hz == 0) "0 kHz" else String.format(app.pocketspectra.i18n.I18n.locale, if (hz % 1000 == 0 || hz % 500 == 0) "%+.1f kHz" else "%+.2f kHz", hz / 1000.0)

/** What the cell announces about air interface encryption: offered or not, and the security class. */
private fun encryptionText(c: TetraCell) = when (c.securityClass) {
    1 -> tr("nein (Klasse 1)")
    2 -> tr("ja, Klasse 2")
    3 -> tr("ja, Klasse 3")
    else -> if (c.encrypted) tr("ja, Klasse nicht angekündigt") else tr("nein")
}

private fun pct(v: Float) = String.format(app.pocketspectra.i18n.I18n.locale, "%.0f %%", v * 100)
private fun pct1(v: Float) = String.format(app.pocketspectra.i18n.I18n.locale, "%.1f %%", v * 100)
private fun db1(v: Float) = String.format(app.pocketspectra.i18n.I18n.locale, "%.1f", v)
// one decimal, rounded down: 2100 of 2104 is 99,8 %, never 100 % while something is missing
private fun share(n: Long, of: Long) = tr("{0} von {1}", n, of) +
    if (of > 0) " (" + String.format(app.pocketspectra.i18n.I18n.locale, "%.1f %%", kotlin.math.floor(1000.0 * n / of) / 10) + ")" else ""

/**
 * The tuned carrier: whether it is the cell's main carrier, its level, SNR and modulation quality,
 * how many of its bursts, SYNC and broadcast blocks came through, and the last two minutes of it.
 */
@Composable
private fun CarrierCard(freq: Long, cell: TetraCell, st: TetraStats, history: List<TetraQuality>) {
    val q = history.lastOrNull()
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Träger {0}", formatMhz(freq, 4)), fontSize = Type.Title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(end = 8.dp))
                if (cell.sysinfo && cell.dlHz > 0) {
                    Text(if (cell.isMainCarrier(freq)) tr("Hauptträger") else tr("Zweitträger"), color = TextDim, fontSize = Type.Caption)
                }
            }
            if (cell.sysinfo && cell.dlHz > 0 && !cell.isMainCarrier(freq)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Die Zelle nennt {0} als Hauptträger.", formatMhz(cell.dlHz, 4)), color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { Radio.setTetraFreq(cell.dlHz) }) { Text(tr("Einstellen")) }
                }
            }
            InfoRow(tr("Pegel"), q?.levelDb?.let { db1(it) + " dBFS" } ?: "–")
            InfoRow("SNR", q?.snrDb?.let { db1(it) + " dB" } ?: "–")
            InfoRow(tr("Modulationsfehler (EVM)"), if (st.bursts > 0) pct1(st.evm) else "–")
            InfoRow("MER", if (st.bursts > 0 && st.evm > 0f) db1(-20f * kotlin.math.log10(st.evm)) + " dB" else "–")
            InfoRow(tr("Bursts"), share(st.bursts, st.burstSlots))
            InfoRow(tr("SYNC an ihrer Stelle"), share(st.syncHit, st.syncDue))
            InfoRow(tr("CRC-Fehler BSCH"), share(st.bschBad, st.bschBlocks))
            InfoRow(tr("CRC-Fehler BNCH"), share(st.bnchBad, st.bnchBlocks))
            InfoRow(tr("Ablage"), "${st.freqErrHz} Hz")
            if (history.size >= 2) {
                HistoryGraph(tr("Pegel (dBFS)"), history.map { it.levelDb }, Accent) { db1(it) }
                HistoryGraph(tr("EVM (%)"), history.map { it.evm?.times(100f) }, Warn) { String.format(app.pocketspectra.i18n.I18n.locale, "%.1f", it) }
                HistoryGraph(tr("SYNC an ihrer Stelle (%)"), history.map { it.syncRate?.times(100f) }, Good, fixedMin = 0f, fixedMax = 100f) { String.format(app.pocketspectra.i18n.I18n.locale, "%.0f", it) }
            }
            Text(
                tr("Gezählt seit dem Einstellen des Trägers, die Kurven zeigen die letzten 2 Minuten. Pegel in dBFS bei der eingestellten Verstärkung. Die EVM enthält Rauschen, Funkweg und Stick, ist also höchstens so gut wie der Sender."),
                color = TextDim, fontSize = Type.Hint,
            )
        }
    }
}

/** Test tag of the drawn line of a [HistoryGraph]. */
internal const val HISTORY_LINE_TAG = "history-line"

/** A small line of [values] over time (null: nothing measured then), with its last, lowest and highest value. */
@Composable
internal fun HistoryGraph(label: String, values: List<Float?>, color: Color, fixedMin: Float? = null, fixedMax: Float? = null, fmt: (Float) -> String) {
    val known = values.filterNotNull()
    if (known.isEmpty()) return
    val lo = fixedMin ?: known.min()
    val hi = (fixedMax ?: known.max()).let { if (it - lo < 1e-3f) lo + 1f else it }
    // a screen reader reads the label and the values in one; the line itself is left out
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Row {
            Text(label, color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f))
            Text(fmt(known.last()) + "  (" + fmt(known.min()) + " – " + fmt(known.max()) + ")", fontSize = Type.Caption, fontFamily = FontFamily.Monospace)
        }
        Canvas(Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(Corner.S)).background(CanvasBg).testTag(HISTORY_LINE_TAG).clearAndSetSemantics {}) {
            val n = values.size
            if (n < 2) return@Canvas
            fun x(i: Int) = size.width * i / (n - 1)
            fun y(v: Float) = size.height * (1f - (v - lo) / (hi - lo)).coerceIn(0f, 1f)
            for (i in 1 until n) {
                val a = values[i - 1] ?: continue
                val b = values[i] ?: continue
                drawLine(color, Offset(x(i - 1), y(a)), Offset(x(i), y(b)), strokeWidth = 1.5.dp.toPx())
            }
        }
    }
}

/**
 * A cell of the list with the carriers it was received on: tap one to tune it again. The main
 * carrier the cell announces is listed too; while it was not received it is marked.
 */
@Composable
private fun SeenCellCard(c: TetraSeenCell, tuned: Long) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row {
                Text("${c.mcc}-${c.mnc} · " + tr("Farbcode {0}", c.colour), fontWeight = FontWeight.SemiBold, fontSize = Type.Body, modifier = Modifier.weight(1f))
                Text(SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale).format(c.last), color = TextDim, fontSize = Type.Caption)
            }
            Text(
                listOfNotNull(country(c.mcc), tr("Ortsbereich {0}", c.la), if (c.encrypted) tr("verschlüsselt") else null).joinToString(" · "),
                color = TextDim, fontSize = Type.Caption,
            )
            if (c.dlHz > 0 && !c.mainSeen) {
                CarrierRow(c.dlHz, formatMhz(c.dlHz, 4), tr("Hauptträger, angekündigt, nicht empfangen"), Warn, c.dlHz == tuned) { Radio.setTetraFreq(c.dlHz) }
            }
            c.carriers.forEach { k ->
                val role = if (c.dlHz <= 0) null else if (c.isMain(k)) tr("Hauptträger") else tr("Zweitträger")
                val info = listOfNotNull(
                    role,
                    k.levelDb?.let { db1(it) + " dBFS" },
                    k.evm?.let { "EVM " + pct1(it) },
                    k.syncRate?.let { "SYNC " + pct(it) },
                ).joinToString(" · ")
                CarrierRow(k.tunedHz, formatMhz(k.tunedHz, 4), info, TextDim, k.tunedHz == tuned) { Radio.setTetraFreq(k.tunedHz) }
            }
        }
    }
}

@Composable
private fun CarrierRow(hz: Long, freq: String, info: String, infoColor: Color, tuned: Boolean, onClick: () -> Unit) {
    FrequencySurface(hz, onClick = onClick, color = if (tuned) Selected else Surface2, shape = RoundedCornerShape(Corner.S), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(freq, fontSize = Type.Caption, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(end = 8.dp))
            Text(info, color = infoColor, fontSize = Type.Caption, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        // the label keeps its width, a long value wraps on the right instead of drawing over the label
        Text(label, color = TextDim, fontSize = Type.Body, modifier = Modifier.padding(end = 12.dp))
        Text(
            value, fontSize = Type.Body, fontWeight = FontWeight.Medium,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f),
        )
    }
}
