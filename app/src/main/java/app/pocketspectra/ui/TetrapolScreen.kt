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
import androidx.compose.runtime.mutableLongStateOf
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
import app.pocketspectra.sdr.TetrapolCell
import java.text.SimpleDateFormat

/**
 * Tetrapol: network display of the authorities' trunked radio. Shows only the system information
 * a base station broadcasts on its broadcast channel (country, network, location area, cell,
 * radio parameters); no group lists, no addresses, no calls.
 */
@Composable
fun TetrapolScreen() {
    val inFrame = LocalDigitalFrame.current  // the digital frame shows frequency and spectrum
    val fn by Radio.function.collectAsState()
    val freq by Radio.tetrapolFreq.collectAsState()
    val raster by Radio.tetrapolRaster.collectAsState()
    val searching by Radio.tetrapolSearching.collectAsState()
    val cell by Radio.tetrapol.cell.collectAsState()
    val st by Radio.tetrapol.stats.collectAsState()
    val seen by Radio.tetrapol.seen.collectAsState()
    val active = fn == Function.TETRAPOL
    // which keypad is open: 0 none, 1 frequency, 2 search start, 3 search end
    var keypad by rememberSaveable { mutableStateOf(0) }
    var from by rememberSaveable { mutableLongStateOf(freq - 1_000_000) }
    var to by rememberSaveable { mutableLongStateOf(freq + 1_000_000) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.CellTower,
                title = "Tetrapol",
                description = tr("Tetrapol-Netzanzeige: Land, Netz, Ortsbereich, Zelle, Funkparameter. Ohne Gespräche und Teilnehmer."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startTetrapol() },
                onStop = { Radio.stop() },
                status = when {
                    !active -> null
                    searching -> tr("Suche läuft · {0}", formatMhz(freq, 4))
                    cell.valid && cell.countryCode >= 0 -> tr("Zelle {0}-{1}", cell.countryCode, cell.network)
                    cell.valid -> tr("Zelle im Inselbetrieb")
                    st.locked -> tr("Tetrapol-Träger, warte auf Systeminformation …")
                    else -> tr("Kein Tetrapol-Träger")
                },
            )
        }
        item {
            FrequencyField(formatFreq(freq)) { keypad = 1 }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                val step = if (raster == 10_000) "10 kHz" else "12,5 kHz"
                OutlinedButton(onClick = { Radio.setTetrapolFreq(freq - raster) }, modifier = Modifier.weight(1f)) { Text("−$step") }
                OutlinedButton(onClick = { Radio.setTetrapolFreq(freq + raster) }, modifier = Modifier.weight(1f)) { Text("+$step") }
            }
        }
        if (!inFrame) item { TetrapolSpectrum() }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(tr("Kanalraster"), color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f))
                listOf(10_000 to "10 kHz", 12_500 to "12,5 kHz").forEach { (hz, label) ->
                    val sel = raster == hz
                    Surface(
                        onClick = { Radio.setTetrapolRaster(hz) },
                        color = if (sel) Selected else Surface1, border = selectedBorder(sel),
                        shape = RoundedCornerShape(Corner.S),
                    ) {
                        Text(label, fontSize = Type.Caption, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
        }
        item {
            SearchRange(
                from, to, searching, onFrom = { keypad = 2 }, onTo = { keypad = 3 }, onAround = { from = freq - 1_000_000; to = freq + 1_000_000 },
                onSearch = { Radio.searchTetrapol(from, to) }, onStop = { Radio.setTetrapolFreq(freq) },
            )
        }
        if (cell.valid) item { CellCard(cell) }
        if (active) {
            item {
                Text(
                    tr("{0} Rahmen · {1} Systeminformationen · {2} Prüfsummenfehler · Ablage {3} Hz", st.frames, st.sysinfos, st.crcErrors, st.freqErrHz),
                    color = TextDim, fontSize = Type.Hint,
                )
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("Gefundene Zellen ({0})", seen.size), Modifier.weight(1f))
                if (seen.isNotEmpty()) IconButton(onClick = { Radio.tetrapol.clear() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) }
            }
        }
        if (seen.isEmpty()) {
            item { Text(tr("Starte den Empfang, gib einen Bereich ein und tippe auf „Suchen“."), color = TextDim, fontSize = Type.Body) }
        }
        items(seen, key = { "${it.countryCode}-${it.network}-${it.bnId}-${it.rswId}-${it.bsId}-${it.tunedHz}" }) { c ->
            Surface(
                onClick = { Radio.setTetrapolFreq(c.tunedHz) },
                color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row {
                        val id = if (c.countryCode >= 0) "${c.countryCode}-${c.network}" else tr("Inselbetrieb")
                        Text("$id · ${formatMhz(c.tunedHz, 4)}", fontWeight = FontWeight.SemiBold, fontSize = Type.Body, modifier = Modifier.weight(1f))
                        Text(SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale).format(c.last), color = TextDim, fontSize = Type.Caption)
                    }
                    Text(
                        listOfNotNull(tr("Basisnetz {0}", c.bnId), tr("Zelle {0}/{1}", c.rswId, c.bsId), c.la?.let { tr("Ortsbereich {0}", it) }).joinToString(" · "),
                        color = TextDim, fontSize = Type.Caption,
                    )
                }
            }
        }
        item {
            Text(
                tr("Liest nur die Systeminformation des Rundsendekanals. Keine Gruppen, Adressen oder Gespräche; die Liste gilt bis zum Schließen."),
                color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    when (keypad) {
        1 -> FrequencyKeypadDialog(freq, onDismiss = { keypad = 0 }) {
            keypad = 0
            Radio.setTetrapolFreq(it)
        }
        2 -> FrequencyKeypadDialog(from, onDismiss = { keypad = 0 }) {
            keypad = 0
            from = it
            if (to < it) to = it
        }
        3 -> FrequencyKeypadDialog(to, onDismiss = { keypad = 0 }) {
            keypad = 0
            to = it
            if (from > it) from = it
        }
    }
}

/** Search range of the network displays: start and end entered freely, or one MHz either side of the tuned frequency. */
@Composable
internal fun SearchRange(
    from: Long, to: Long, searching: Boolean, onFrom: () -> Unit, onTo: () -> Unit, onAround: () -> Unit, onSearch: () -> Unit, onStop: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(tr("Sucht im Kanalraster von der ersten bis zur letzten Frequenz und bleibt bei der ersten Zelle stehen."), color = TextDim, fontSize = Type.Hint)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            RangeEnd(tr("von MHz"), from, onFrom, Modifier.weight(1f))
            RangeEnd(tr("bis MHz"), to, onTo, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onAround, modifier = Modifier.weight(1f)) { Text("±1 MHz", maxLines = 1) }
            if (searching) OutlinedButton(onClick = onStop, modifier = Modifier.weight(1f)) { Text(tr("Stopp")) }
            else OutlinedButton(onClick = onSearch, modifier = Modifier.weight(1f)) { Text(tr("Suchen")) }
        }
    }
}

/** One end of the search range: label and frequency, a tap opens the keypad. */
@Composable
private fun RangeEnd(label: String, hz: Long, onClick: () -> Unit, modifier: Modifier) {
    Surface(onClick = onClick, color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = modifier) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(label, color = TextDim, fontSize = Type.Caption, maxLines = 1)
            Text(formatMhz(hz, 4).substringBefore(" MHz"), fontSize = Type.Body, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** The cell's identity, state and radio parameters. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CellCard(c: TetrapolCell) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (c.isolated) {
                Text(tr("Zelle im Inselbetrieb"), fontSize = Type.Title, fontWeight = FontWeight.SemiBold)
            } else {
                Text(tr("Land {0} · Netz {1}", c.countryCode, c.network), fontSize = Type.Title, fontWeight = FontWeight.SemiBold)
                Text(tr("Systemversion {0}", c.version), color = TextDim, fontSize = Type.Caption)
            }
            NetInfoRow(tr("Basisnetz"), "${c.bnId}")
            NetInfoRow(tr("Zelle (RSW/BS)"), "${c.rswId}/${c.bsId}")
            c.locationArea?.let { NetInfoRow(tr("Ortsbereich"), it) }
            c.cellBnText?.let { NetInfoRow(tr("Heimat-Basisnetz der Zelle"), it) }
            if (c.isolated && c.channelId >= 0) NetInfoRow(tr("Kanal"), "${c.channelId}")
            NetInfoRow(tr("Zugang ab"), "${c.rxlevAccessDbm} dBm")
            NetInfoRow(tr("Sendeleistungsregel"), "${c.pwrTxAdjustDbm} dBm")
            if (c.minRegClass >= 0) NetInfoRow(tr("Mindestklasse Anmeldung/Dienst"), "${c.minRegClass}/${c.minServiceClass}")
            if (c.superframeCpt >= 0) NetInfoRow(tr("Superrahmen-Zähler"), "${c.superframeCpt}")
            if (c.systemTime >= 0) NetInfoRow(tr("Zellzeit"), "${c.systemTime}")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOfNotNull(
                    when (c.mode) { 1 -> tr("Basisnetz getrennt"); 2 -> tr("Hauptvermittlung getrennt"); 3 -> tr("Funkvermittlung getrennt"); else -> null },
                    if (c.homeOnly) tr("nur eigene Geräte") else null,
                    if (c.experimental) tr("Versuchszelle") else null,
                    if (c.simulcast) tr("Gleichwellenbetrieb") else null,
                    if (c.doubleCoverage) tr("unter Schirmzelle") else null,
                    if (c.muxType == 1) tr("Multiplex Typ 2") else null,
                ).forEach { s ->
                    Surface(color = Surface2, shape = RoundedCornerShape(Corner.S)) {
                        Text(s, fontSize = Type.Caption, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
            }
            Text(tr("Verwürfelung {0}", c.scr), color = TextDim, fontSize = Type.Caption, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
internal fun NetInfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        // the label keeps its width, a long value wraps on the right instead of drawing over the label
        Text(label, color = TextDim, fontSize = Type.Body, modifier = Modifier.padding(end = 12.dp))
        Text(
            value, fontSize = Type.Body, fontWeight = FontWeight.Medium,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f),
        )
    }
}

/** The Tetrapol control channel in the stick's band, on the chosen raster. */
@Composable
fun TetrapolSpectrum() {
    val active = Radio.function.collectAsState().value == Function.TETRAPOL
    val freq by Radio.tetrapolFreq.collectAsState()
    val raster by Radio.tetrapolRaster.collectAsState()
    NetworkSpectrum(active, freq, 12_500, raster, { Radio.tetrapolFreq.value }) { Radio.setTetrapolFreq(it) }
}
