// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Anchor
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.countMessages
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.NavtexFreqs
import app.pocketspectra.sdr.NavtexMessage
import app.pocketspectra.sdr.NavtexTuning
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.roundToLong

/** NAVTEX sub-screen: frequencies, tuning display, the messages and the running text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NavtexScreen() {
    val fn by Radio.function.collectAsState()
    val freq by Radio.navtexFreq.collectAsState()
    val listen by Radio.navtexListen.collectAsState()
    val text by Radio.navtex.text.collectAsState()
    val messages by Radio.navtex.messages.collectAsState()
    val tuning by Radio.navtex.tuning.collectAsState()
    val paused by Radio.navtex.paused.collectAsState()
    val active = fn == Function.NAVTEX
    var keypad by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current
    val keys = uniqueKeys(messages) { "${it.time}-${it.freq}-${it.id}" }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Anchor,
                title = "NAVTEX",
                description = tr("Warnungen und Wetterberichte der Küstenstationen für die Schifffahrt, als Text auf Mittelwelle."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startNavtex() },
                onStop = { Radio.stop() },
                status = if (active) statusText(tuning, messages.size) else null,
                trailing = { ListenSwitch(listen) { Radio.setNavtexListen(it) } },
            ) {
                FrequencyField(formatFreq(freq), freq) { keypad = true }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(
                        NavtexFreqs.INTERNATIONAL to tr("518 kHz (englisch)"), NavtexFreqs.NATIONAL to tr("490 kHz (Landessprache)"),
                        NavtexFreqs.HF to formatFreq(NavtexFreqs.HF),
                    ).forEach { (f, name) ->
                        FilterChip(selected = freq == f, onClick = { Radio.setNavtex(f) }, label = { Text(name, maxLines = 1, softWrap = false) })
                    }
                }
                Text(
                    tr("Jede Station sendet alle 4 Stunden etwa 10 Minuten lang, abends und nachts reicht der Empfang am weitesten. Braucht eine lange Drahtantenne oder eine Aktivantenne."),
                    color = TextDim,
                    fontSize = Type.Hint,
                )
                if (!hfCapable()) {
                    Text(tr("Unter 24 MHz nur mit V4 oder V3 mit Direct Sampling."), color = Warn, fontSize = Type.Hint)
                }
            }
        }
        if (active) {
            item { TuningDisplay(tuning, freq) }
        }
        item { SectionTitle(if (messages.isEmpty()) tr("Nachrichten") else tr("Nachrichten") + " (${messages.size})") }
        if (messages.isEmpty()) {
            item {
                Text(
                    if (active) tr("Warte auf Nachrichten …") else tr("Starte den Empfang. Jede Nachricht erscheint hier, sobald sie ganz da ist."),
                    color = TextDim, fontSize = Type.Body,
                )
            }
        }
        itemsIndexed(messages, key = { i, _ -> keys[i] }) { _, m -> MessageCard(m) { shareText(ctx, "NAVTEX ${m.id}\n${m.text}") } }
        decodedText(ctx, "NAVTEX", Radio.navtex, text, paused, active)
        item { SectionTitle(tr("Kurzwelle (Seesicherheit)")) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                NavtexFreqs.MSI.forEach { f ->
                    FilterChip(selected = freq == f, onClick = { Radio.setNavtex(f) }, label = { Text(formatFreq(f), maxLines = 1, softWrap = false) })
                }
            }
        }
        item {
            Text(
                tr("Gleiche Sendeart (SITOR-B), für die hohe See. Ein * steht für ein unlesbares Zeichen. Nachrichten und Text bleiben bis zum Schließen der App. Nicht zur Navigation verwenden."),
                color = TextDim,
                fontSize = Type.Hint,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setNavtex(it)
        }
    }
}

/** One message: subject, station and number, time, text. */
@Composable
private fun MessageCard(m: NavtexMessage, onShare: () -> Unit) {
    val vital = m.subject != null && m.subject in NavtexMessage.VITAL
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.subjectName(), fontWeight = FontWeight.Bold, color = if (vital) Warn else TextMain, modifier = Modifier.weight(1f))
                Text(m.id, fontFamily = FontFamily.Monospace, color = Accent)
                IconButton(onClick = onShare) { Icon(Icons.Default.Share, tr("Teilen"), tint = TextDim) }
            }
            Text(
                listOfNotNull(
                    SimpleDateFormat("dd.MM. HH:mm", app.pocketspectra.i18n.I18n.locale).format(Date(m.time)),
                    formatFreq(m.freq),
                    m.station?.let { tr("Station {0}", it) },
                    if (m.complete) null else tr("unvollständig"),
                    if (m.errors > 0) trCount(m.errors, N("{0} Zeichen gestört||Einzahl"), N("{0} Zeichen gestört"), m.errors) else null,
                ).joinToString(" · "),
                color = TextDim, fontSize = Type.Hint,
            )
            SelectionContainer {
                Text(m.text, fontFamily = FontFamily.Monospace, fontSize = Type.Caption, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** Audio spectrum with the places of the two tones; tapping between two tones tunes there. */
@Composable
private fun TuningDisplay(t: NavtexTuning, freq: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AudioSpectrum(t.spectrum, freq, { hz -> Radio.setNavtex(freq + (hz / 10).roundToLong() * 10) }) { x ->
            for (sign in listOf(-1, 1)) {
                val at = x((if (t.tones) t.offsetHz else 0.0) + sign * 85.0)
                drawLine(if (t.open) Good else ScaleText, Offset(at, 0f), Offset(at, size.height), strokeWidth = 1.dp.toPx())
            }
        }
        Text(
            when {
                t.open -> tr("Gleichlauf, Ablage {0} Hz, Güte {1} %", String.format(app.pocketspectra.i18n.I18n.locale, "%+d", t.offsetHz.roundToLong()), (t.quality * 100).toInt())
                t.tones -> tr("Zwei Töne im Abstand 170 Hz gefunden, suche den Zeichentakt …")
                else -> tr("Kein Sender zu hören. Die Stationen wechseln sich ab, zwischendurch ist es still.")
            },
            color = TextDim,
            fontSize = Type.Hint,
        )
    }
}

private fun statusText(t: NavtexTuning, messages: Int): String = when {
    t.open -> tr("Text kommt")
    messages > 0 -> countMessages(messages)
    else -> tr("Warte auf Sender …")
}
