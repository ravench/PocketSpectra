// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.data.formatMhz
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.TetraCell
import app.pocketspectra.sdr.TetraService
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
    val active = fn == Function.TETRA
    var keypad by rememberSaveable { mutableStateOf(false) }
    val band = TETRA_BANDS.firstOrNull { freq in it.first..it.second }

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
                    searching -> tr("Suche läuft · {0}", formatMhz(freq, 4))
                    cell.valid -> tr("Zelle {0}-{1}", cell.mcc, cell.mnc)
                    st.locked -> tr("TETRA-Träger, warte auf Kennung …")
                    else -> tr("Kein TETRA-Träger")
                },
            )
        }
        item {
            FrequencyField(formatFreq(freq)) { keypad = true }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(onClick = { Radio.setTetraFreq(freq - 25_000) }, modifier = Modifier.weight(1f)) { Text("−25 kHz") }
                OutlinedButton(onClick = { Radio.setTetraFreq(freq + 25_000) }, modifier = Modifier.weight(1f)) { Text("+25 kHz") }
            }
        }
        if (!inFrame) item { NetworkSpectrum(active, freq, 25_000, 25_000, { Radio.tetraFreq.value }) { Radio.setTetraFreq(it) } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                TETRA_BANDS.forEach { b ->
                    val sel = band == b
                    Surface(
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
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(
                    tr("Sucht ab hier in 25-kHz-Schritten bis Bandende und hält bei der ersten Zelle."),
                    color = TextDim, fontSize = Type.Hint, modifier = Modifier.weight(1f),
                )
                if (searching) OutlinedButton(onClick = { Radio.setTetraFreq(freq) }) { Text(tr("Stopp")) }
                else OutlinedButton(onClick = { band?.let { Radio.searchTetra(it.second, it.first) } ?: Radio.searchTetra(freq + 5_000_000) }) { Text(tr("Suchen")) }
            }
        }
        if (cell.valid) item { CellCard(cell) }
        if (active) {
            item {
                Text(
                    tr("Bursts {0} · SYNC {1} · SYSINFO {2} · CRC-Fehler {3} · Ablage {4} Hz · Güte {5} %", st.bursts, st.syncs, st.sysinfos, st.crcErrors, st.freqErrHz, (st.quality * 100).toInt()),
                    color = TextDim, fontSize = Type.Hint,
                )
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("Gefundene Zellen ({0})", seen.size), Modifier.weight(1f))
                if (seen.isNotEmpty()) IconButton(onClick = { Radio.tetra.clear() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) }
            }
        }
        if (seen.isEmpty()) {
            item { Text(tr("Starte den Empfang, wähle ein Band und tippe auf „Suchen“."), color = TextDim, fontSize = Type.Body) }
        }
        items(seen, key = { "${it.mcc}-${it.mnc}-${it.colour}-${it.tunedHz}" }) { c ->
            Surface(
                onClick = { Radio.setTetraFreq(c.tunedHz) },
                color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row {
                        Text("${c.mcc}-${c.mnc} · ${formatMhz(c.tunedHz, 4)}", fontWeight = FontWeight.SemiBold, fontSize = Type.Body, modifier = Modifier.weight(1f))
                        Text(SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale).format(c.last), color = TextDim, fontSize = Type.Caption)
                    }
                    Text(
                        listOfNotNull(country(c.mcc), tr("Farbcode {0}", c.colour), tr("Ortsbereich {0}", c.la), if (c.encrypted) tr("verschlüsselt") else null).joinToString(" · "),
                        color = TextDim, fontSize = Type.Caption,
                    )
                }
            }
        }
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

/** The cell's identity, carrier and services. */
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
                InfoRow(tr("Verschlüsselung"), if (c.encrypted) tr("ja") else tr("nein"))
                InfoRow(tr("Zugang ab"), "${c.rxlevMinDbm} dBm")
                c.txMaxDbm?.let { Text(tr("Funkgerät max. {0} dBm", it), color = TextDim, fontSize = Type.Caption, modifier = Modifier.align(Alignment.End)) }
            }
            InfoRow(
                tr("Auslastung"),
                when (c.cellLoad) { 1 -> tr("niedrig"); 2 -> tr("mittel"); 3 -> tr("hoch"); else -> tr("unbekannt") },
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
