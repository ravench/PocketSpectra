// SPDX-License-Identifier: GPL-3.0-or-later
package app.pocketspectra.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.countOf
import app.pocketspectra.data.formatFreq
import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.tr
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.SAT_TLM_PRESETS
import app.pocketspectra.sdr.SatTlmFrame
import app.pocketspectra.sdr.SatTlmSettings
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Telemetry of amateur satellites in BPSK: the latest values of a FUNcube satellite, below them every
 * frame heard; a tap on one shows its bytes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SatTelemetryScreen() {
    val inFrame = LocalDigitalFrame.current  // the digital frame shows frequency and spectrum
    val fn by Radio.function.collectAsState()
    val s by Radio.satTlmSettings.collectAsState()
    val st by Radio.satTlm.state.collectAsState()
    val frames by Radio.satTlm.frames.collectAsState()
    val active = fn == Function.SATTLM
    var keypad by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    val clock = remember { SimpleDateFormat("HH:mm:ss", I18n.locale) }
    val latest = frames.firstOrNull { it.funcube != null }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.Sensors,
                title = tr("Sat-Telemetrie"),
                description = tr("Messwerte und Nachrichten von Amateurfunk-Satelliten in BPSK, nur während eines Überflugs. Unter Satelliten gestartet, folgt die Frequenz dem Doppler."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startSatTlm() },
                onStop = { Radio.stop() },
                status = when {
                    !active -> null
                    st.signal -> tr("Signal · {0} % · {1} Hz", (st.quality * 100).toInt(), if (st.offsetHz > 0) "+${st.offsetHz}" else "${st.offsetHz}")
                    else -> tr("Kein BPSK-Signal")
                },
            )
        }
        item {
            if (!inFrame) FrequencyField(formatFreq(s.freq), s.freq) { keypad = true }
            ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SAT_TLM_PRESETS.forEach { p ->
                    val on = s.freq == p.freq && s.baud == p.baud
                    FilterChip(
                        selected = on, modifier = Modifier.keepVisible(on), onClick = { Radio.setSatTlm(SatTlmSettings(p.freq, p.baud)) },
                        label = { Text(p.name, fontSize = Type.Caption, maxLines = 1, softWrap = false) },
                    )
                }
            }
            ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SatTlmSettings.BAUDS.forEach { b ->
                    FilterChip(
                        selected = s.baud == b, modifier = Modifier.keepVisible(s.baud == b), onClick = { Radio.setSatTlm(s.copy(baud = b)) },
                        label = { Text("$b Bd", fontSize = Type.Caption, maxLines = 1, softWrap = false) },
                    )
                }
            }
        }
        latest?.let { item { TelemetryCard(it, clock) } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        frames.isNotEmpty() -> tr("{0} · neueste zuerst", countOf(frames.size, tr("Paket"), tr("Pakete")))
                        active -> tr("Warte auf Pakete … FUNcube-Satelliten senden alle fünf Sekunden eines.")
                        else -> tr("Empfang starten, um Pakete zu sehen")
                    },
                    fontSize = Type.Label, color = TextDim, modifier = Modifier.weight(1f),
                )
                if (frames.isNotEmpty()) IconButton(onClick = { Radio.satTlm.clear() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) }
            }
        }
        items(frames, key = { it.id }) { f -> FrameRow(f, clock, open == f.id) { open = if (open == f.id) null else f.id } }
    }

    if (keypad) {
        FrequencyKeypadDialog(s.freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setSatTlm(s.copy(freq = it))
        }
    }
}

/** The latest values a FUNcube satellite sent. */
@Composable
private fun TelemetryCard(f: SatTlmFrame, clock: SimpleDateFormat) {
    val t = f.funcube ?: return
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t.satellite, fontSize = Type.Title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(clock.format(Date(f.time)), fontSize = Type.Label, color = TextDim)
            }
            if (t.values.size < 2) Text(tr("Die Messwerte dieses Satelliten sind nicht veröffentlicht; Nachrichten und Pakete stehen unten."), fontSize = Type.Hint, color = TextDim)
            t.values.forEach { NetInfoRow(it.label, it.value) }
        }
    }
}

@Composable
private fun FrameRow(f: SatTlmFrame, clock: SimpleDateFormat, open: Boolean, onClick: () -> Unit) {
    Surface(selected = open, onClick = onClick, color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.padding(start = 8.dp))
                Text(f.funcube?.kind ?: f.ax25?.summary ?: "", fontSize = Type.Label, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            Text(
                listOfNotNull(
                    clock.format(Date(f.time)),
                    "${f.baud} Bd",
                    tr("{0} Bytes", f.data.size),
                    if (f.errors > 0) tr("{0} berichtigt", f.errors) else null,
                ).joinToString(" · "),
                color = TextDim, fontSize = Type.Hint, maxLines = 2,
            )
            (f.funcube?.message ?: f.ax25?.takeIf { it.info.isNotEmpty() }?.text)?.let {
                Text(it, fontSize = Type.Label, maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
            }
            if (open) Text(f.hex, fontFamily = FontFamily.Monospace, fontSize = Type.Hint, color = TextDim, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
