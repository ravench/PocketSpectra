// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import app.pocketspectra.data.countMessages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import app.pocketspectra.sdr.ACARS_CHANNELS_EU
import app.pocketspectra.sdr.AcarsMessage
import app.pocketspectra.sdr.AcarsParser
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** ACARS: text messages between aircraft and ground on the European VHF channels. */
@Composable
fun AcarsScreen() {
    val fn by Radio.function.collectAsState()
    val messages by Radio.acars.messages.collectAsState()
    val levels by Radio.acars.levels.collectAsState()
    val active = fn == Function.ACARS
    var query by rememberSaveable { mutableStateOf("") }
    var hideIdle by rememberSaveable { mutableStateOf(true) }
    val q = query.trim().uppercase()
    val shown = messages.filter { m ->
        (!hideIdle || (m.label != "_d" && m.label != "SQ" && m.label != "Q0")) &&
            (q.isEmpty() || m.registration.uppercase().contains(q) || (m.flight ?: "").uppercase().contains(q) ||
                m.text.uppercase().contains(q) || m.label.uppercase() == q)
    }
    val keys = uniqueKeys(shown) { "${it.time}-${it.freq}-${it.registration}-${it.label}-${it.text.hashCode()}" }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.AutoMirrored.Filled.Message,
                title = "ACARS",
                description = tr("Datenfunk Flugzeug–Boden, vier Kanäle gleichzeitig. Antenne ca. 55 cm (130 MHz), bis ca. 200 km."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startAcars() },
                onStop = { Radio.stop() },
                status = if (active) countMessages(messages.size) else null,
                trailing = { if (messages.isNotEmpty()) IconButton(onClick = { Radio.acars.clear() }) { Icon(Icons.Default.DeleteSweep, tr("Nachrichten leeren"), tint = TextDim) } },
            )
        }
        item {
            // channel activity
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                ACARS_CHANNELS_EU.forEachIndexed { i, f ->
                    val lv = levels.getOrNull(i)
                    val count = messages.count { it.freq == f }
                    Surface(
                        color = if (lv != null && lv > 6f) Selected else Surface1, border = selectedBorder(lv != null && lv > 6f),
                        shape = RoundedCornerShape(Corner.S),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(String.format(app.pocketspectra.i18n.I18n.locale, "%.3f", f / 1e6), fontSize = Type.Caption, fontWeight = FontWeight.SemiBold)
                            Text(tr("{0} Nachr.", count), color = TextDim, fontSize = Type.Caption)
                        }
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(tr("Kennzeichen, Flug oder Text suchen")) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, tr("Suche löschen")) } },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Leermeldungen und Bodenkennungen ausblenden"), fontSize = Type.Label, modifier = Modifier.weight(1f))
                androidx.compose.material3.Switch(checked = hideIdle, modifier = Modifier.padding(start = 12.dp), onCheckedChange = { hideIdle = it })
            }
        }
        item {
            SectionTitle(
                if (messages.isEmpty()) tr("Nachrichten") else tr("Nachrichten ({0} von {1})", shown.size, messages.size),
            )
        }
        if (shown.isEmpty()) {
            item {
                Text(
                    when {
                        !active && messages.isEmpty() -> tr("Starte den Empfang. Nachrichten kommen unregelmäßig, oft im Abstand von Sekunden bis Minuten.")
                        messages.isEmpty() -> tr("Warte auf Nachrichten …")
                        else -> tr("Keine passende Nachricht.")
                    },
                    color = TextDim, fontSize = Type.Body,
                )
            }
        }
        itemsIndexed(shown, key = { i, _ -> keys[i] }) { _, m ->
            MessageCard(m) { query = m.registration }
        }
    }
}

private val timeFmt get() = SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale)  // per use: language may change

/** One ACARS message: flight, registration (tap filters to this aircraft), label meaning and text. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MessageCard(m: AcarsMessage, onReg: () -> Unit) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // with large text on a narrow phone the badge goes to a second line, the filter button stays
                androidx.compose.foundation.layout.FlowRow(Modifier.weight(1f)) {
                    Text(
                        m.registration.ifEmpty { "—" },
                        fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(end = 6.dp).align(Alignment.CenterVertically),
                    )
                    m.flight?.let { Text(it, fontFamily = FontFamily.Monospace, color = Accent, modifier = Modifier.padding(end = 6.dp).align(Alignment.CenterVertically)) }
                    Box(Modifier.align(Alignment.CenterVertically)) { Badge(if (m.downlink) tr("↑ vom Flugzeug") else tr("↓ vom Boden"), if (m.downlink) Accent else TextDim) }
                }
                IconButton(onClick = onReg) { Icon(Icons.Default.FilterAlt, tr("Nur dieses Flugzeug zeigen"), tint = TextDim) }
            }
            Text(
                listOfNotNull(
                    timeFmt.format(Date(m.time)),
                    String.format(app.pocketspectra.i18n.I18n.locale, "%.3f MHz", m.freq / 1e6),
                    tr("Label {0}", m.label) + (AcarsParser.labelName(m.label)?.let { " · $it" } ?: ""),
                    if (m.more) tr("Fortsetzung folgt") else null,
                    if (m.parityErrors > 0) trCount(m.parityErrors, N("{0} Zeichen gestört||Einzahl"), N("{0} Zeichen gestört"), m.parityErrors) else null,
                ).joinToString(" · "),
                color = TextDim, fontSize = Type.Hint,
            )
            if (m.text.isNotEmpty()) {
                Text(m.text, fontFamily = FontFamily.Monospace, fontSize = Type.Caption, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
