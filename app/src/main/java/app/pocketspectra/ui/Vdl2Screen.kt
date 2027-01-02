// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.data.countOf
import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import app.pocketspectra.sdr.AcarsParser
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.Vdl2Message
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale


/** VDL2 channels used in Europe (136.975 = common signalling channel). */
private val VDL2_CHANNELS = listOf(136_975_000L, 136_875_000L, 136_775_000L, 136_725_000L)

/**
 * VDL2: digital datalink of aircraft (successor of ACARS on VHF, 31.5 kbit/s). Shows the ACARS
 * messages carried over VDL2 and, if wanted, the link frames of all aircraft and ground stations.
 */
@Composable
fun Vdl2Screen() {
    val fn by Radio.function.collectAsState()
    val messages by Radio.vdl2.messages.collectAsState()
    val freq by Radio.vdl2Freq.collectAsState()
    val active = fn == Function.VDL2
    var query by rememberSaveable { mutableStateOf("") }
    var onlyAcars by rememberSaveable { mutableStateOf(true) }
    val q = query.trim().uppercase()
    val shown = messages.filter { m ->
        (!onlyAcars || m.acars) && (q.isEmpty() || m.registration.uppercase().contains(q) || m.flight.uppercase().contains(q) ||
            m.text.uppercase().contains(q) || m.aircraft.contains(q))
    }
    val keys = uniqueKeys(shown) { "${it.time}-${it.src}-${it.dst}-${it.kind}-${it.text.hashCode()}-${it.hashCode()}" }
    val aircraft = messages.map { it.aircraft }.toSet().size

    val cols = listColumns()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.AutoMirrored.Filled.Message,
                title = "VDL2",
                description = tr("Flugzeug-Datenfunk, Nachfolger von ACARS. Antenne ca. 52 cm (137 MHz), bis ca. 200 km."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startVdl2() },
                onStop = { Radio.stop() },
                status = if (active) "${countOf(messages.size, tr("Rahmen||Einzahl"), tr("Rahmen"))} · ${countOf(aircraft, tr("Teilnehmer||Einzahl"), tr("Teilnehmer||Mehrzahl"))}" else null,
                trailing = { if (messages.isNotEmpty()) IconButton(onClick = { Radio.vdl2.clear() }) { Icon(Icons.Default.DeleteSweep, tr("Nachrichten leeren"), tint = TextDim) } },
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                VDL2_CHANNELS.forEach { f ->
                    Surface(
                        selected = f == freq,  // announced, not only drawn
                        onClick = { Radio.setVdl2Freq(f) },
                        color = if (f == freq) Selected else Surface1, border = selectedBorder(f == freq),
                        shape = RoundedCornerShape(Corner.S),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            String.format(app.pocketspectra.i18n.I18n.locale, "%.3f", f / 1e6), fontSize = Type.Caption, fontWeight = FontWeight.SemiBold,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(tr("Kennzeichen, Flug, Adresse oder Text")) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, tr("Suche löschen")) } },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Nur ACARS-Nachrichten (ohne Verbindungsrahmen)"), fontSize = Type.Label, modifier = Modifier.weight(1f))
                androidx.compose.material3.Switch(checked = onlyAcars, modifier = Modifier.padding(start = 12.dp), onCheckedChange = { onlyAcars = it })
            }
        }
        item { SectionTitle(if (messages.isEmpty()) tr("Nachrichten") else tr("Nachrichten ({0} von {1})", shown.size, messages.size)) }
        if (shown.isEmpty()) {
            item {
                Text(
                    when {
                        !active && messages.isEmpty() -> tr("Starte den Empfang. Auf 136,975 MHz ist fast immer Betrieb, wenn Flugzeuge in Reichweite sind.")
                        messages.isEmpty() -> tr("Warte auf Rahmen …")
                        else -> tr("Keine passende Nachricht.") + if (onlyAcars) tr(" Schalte „Nur ACARS-Nachrichten“ aus, um alle Rahmen zu sehen.") else ""
                    },
                    color = TextDim, fontSize = Type.Body,
                )
            }
        }
        cardsIndexed(cols, shown, key = { i, _ -> keys[i] }) { _, m ->
            Vdl2Card(m) { query = m.registration.ifEmpty { m.aircraft } }
        }
    }
}

private val vdlTime get() = SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale)  // per use: language may change

/** One VDL2 frame: aircraft, direction, kind and (ACARS) the text. */
@Composable
private fun Vdl2Card(m: Vdl2Message, onFilter: () -> Unit) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.registration.ifEmpty { m.aircraft }, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(end = 6.dp))
                if (m.flight.isNotEmpty()) Text(m.flight, fontFamily = FontFamily.Monospace, color = Accent, modifier = Modifier.padding(end = 6.dp))
                Badge(if (m.downlink) tr("↑ vom Flugzeug") else tr("↓ vom Boden"), if (m.downlink) Accent else TextDim)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onFilter) { Icon(Icons.Default.FilterAlt, tr("Nur dieses Flugzeug zeigen"), tint = TextDim) }
            }
            Text(
                listOfNotNull(
                    vdlTime.format(Date(m.time)),
                    if (m.freq > 0) String.format(app.pocketspectra.i18n.I18n.locale, "%.3f MHz", m.freq / 1e6) else null,
                    if (m.acars) tr("Label {0}", m.label) + (AcarsParser.labelName(m.label)?.let { " · $it" } ?: "")
                    else when (m.kind) { 'U' -> tr("Verbindungsverwaltung"); 'S' -> tr("Quittung"); else -> tr("Daten") },
                    tr("Adresse {0}", m.aircraft),
                    (if (m.downlink) tr("an ") else tr("von ")) + (if (m.downlink) m.dst else m.src),
                ).joinToString(" · "),
                color = TextDim, fontSize = Type.Hint,
            )
            if (m.text.isNotEmpty()) Text(m.text, fontFamily = FontFamily.Monospace, fontSize = Type.Caption, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
