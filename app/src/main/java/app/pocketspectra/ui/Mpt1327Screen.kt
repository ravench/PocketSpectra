// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Mpt1327Channel
import app.pocketspectra.sdr.Mpt1327Message
import app.pocketspectra.sdr.Mpt1327Stats
import app.pocketspectra.sdr.Radio

/**
 * MPT1327: display of a trunked radio channel. Shows only whether a control channel is locked, the
 * kind of channel, the system identity code and how many codewords of each message type it
 * carries; no units, fleets, groups, channels or calls.
 */
@Composable
fun Mpt1327Screen() {
    val inFrame = LocalDigitalFrame.current  // the digital frame shows frequency and spectrum
    val fn by Radio.function.collectAsState()
    val freq by Radio.mpt1327Freq.collectAsState()
    val st by Radio.mpt1327.stats.collectAsState()
    val active = fn == Function.MPT1327
    var keypad by rememberSaveable { mutableStateOf(false) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.CellTower,
                title = "MPT1327",
                description = tr("MPT1327-Kanalanzeige: Steuerkanal, Systemkennung und Nachrichtenarten. Ohne Teilnehmer, Gruppen und Gespräche."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startMpt1327() },
                onStop = { Radio.stop() },
                status = when {
                    !active -> null
                    st.locked -> tr("Steuerkanal eingerastet")
                    st.channel == Mpt1327Channel.TRAFFIC -> tr("MPT1327-Nachrichten mit SYNT, kein Steuerkanal")
                    st.good > 0 -> tr("MPT1327-Codewörter, warte auf den Steuerkanal …")
                    else -> tr("Kein MPT1327-Signal")
                },
            )
        }
        item {
            FrequencyField(formatFreq(freq)) { keypad = true }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                OutlinedButton(onClick = { Radio.setMpt1327Freq(freq - 12_500) }, modifier = Modifier.weight(1f)) { Text("−12,5 kHz") }
                OutlinedButton(onClick = { Radio.setMpt1327Freq(freq + 12_500) }, modifier = Modifier.weight(1f)) { Text("+12,5 kHz") }
            }
        }
        if (!inFrame) item { Mpt1327Spectrum() }
        if (active || st.good + st.bad > 0) item { ChannelCard(st) }
        if (st.messages.any { it > 0 }) {
            item { SectionTitle(tr("Nachrichtenarten")) }
            item {
                Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Mpt1327Message.entries.forEach { m ->
                            val n = st.messages[m.ordinal]
                            if (n > 0) NetInfoRow("${m.mnemonic} · ${tr(m.description)}", "$n")
                        }
                    }
                }
            }
        }
        item {
            Text(
                tr("Liest nur die Art jeder Nachricht und die Systemkennung. Keine Adressen, Gruppen, Kanäle oder Gespräche."),
                color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setMpt1327Freq(it)
        }
    }
}

/** Lock, channel kind, system identity code and the codeword counts. */
@Composable
private fun ChannelCard(st: Mpt1327Stats) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                st.sys?.let { tr("System {0}", "$it (0x%04X)".format(it)) } ?: tr("Systemkennung noch nicht empfangen"),
                fontSize = Type.Title, fontWeight = FontWeight.SemiBold,
            )
            NetInfoRow(tr("Steuerkanal eingerastet"), if (st.locked) tr("ja") else tr("nein"))
            NetInfoRow(
                tr("Kanalart"),
                when (st.channel) {
                    Mpt1327Channel.CONTROL -> tr("Steuerkanal (SYNC)")
                    Mpt1327Channel.TRAFFIC -> tr("Verkehrs- oder Datenkanal (SYNT)")
                    Mpt1327Channel.NONE -> "–"
                },
            )
            NetInfoRow(tr("Gute Codewörter"), "${st.good}")
            NetInfoRow(tr("Fehlerhafte Codewörter"), "${st.bad}")
            NetInfoRow(tr("Systemcodewörter"), "${st.systemCodewords}")
            NetInfoRow(tr("Datencodewörter (nicht gelesen)"), "${st.dataCodewords}")
        }
    }
}

/** The MPT1327 channel in the stick's band, on the 12.5 kHz raster. */
@Composable
fun Mpt1327Spectrum() {
    val active = Radio.function.collectAsState().value == Function.MPT1327
    val freq by Radio.mpt1327Freq.collectAsState()
    NetworkSpectrum(active, freq, 12_500, 12_500, { Radio.mpt1327Freq.value }) { Radio.setMpt1327Freq(it) }
}
