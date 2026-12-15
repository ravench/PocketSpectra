// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.CTCSS_TONES
import app.pocketspectra.sdr.DCS_CODES
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.ToneHeard
import app.pocketspectra.sdr.ToneSetting
import app.pocketspectra.sdr.ctcssLabel
import app.pocketspectra.sdr.dcsLabel
import kotlin.math.abs

/** What the receiver hears, short ("CTCSS 88,5 Hz", "DCS D023N"), or null. */
fun heardLabel(h: ToneHeard): String? = when {
    h.ctcss >= 0 -> "CTCSS ${ctcssLabel(h.ctcss)}"
    h.dcs != 0 -> "DCS ${dcsLabel(h.dcs)}"
    else -> null
}

/**
 * Squelch type for NFM like on a PMR or amateur radio: plain noise squelch, CTCSS (pilot tone) or
 * DCS (digital code). With a tone or code the speaker opens only for stations that send it. What
 * is heard right now is shown and can be taken over with one tap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToneSquelchControls(compact: Boolean = false) {
    val t by Radio.tone.collectAsState()
    val heard by Radio.toneHeard.collectAsState()
    var pick by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!compact) Text(tr("Squelch-Typ"), color = TextDim, fontSize = Type.Label)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(tr("Rauschen"), "CTCSS", "DCS").forEachIndexed { i, label ->
                FilterChip(selected = t.mode == i, onClick = { Radio.setTone(t.copy(mode = i)) }, label = { Text(label, maxLines = 1, softWrap = false) })
            }
            if (t.mode == 1) TextButton(onClick = { pick = true }) { Text(ctcssLabel(t.ctcss), maxLines = 1, softWrap = false) }
            if (t.mode == 2) {
                TextButton(onClick = { pick = true }) { Text(dcsLabel(abs(t.dcs)).dropLast(1), maxLines = 1, softWrap = false) }
                FilterChip(selected = t.dcs < 0, onClick = { Radio.setTone(t.copy(dcs = -t.dcs)) }, label = { Text(tr("invertiert"), maxLines = 1, softWrap = false) })
            }
        }
        val h = heardLabel(heard)
        if (h != null) {
            val mine = (t.mode == 1 && heard.ctcss == t.ctcss) || (t.mode == 2 && heard.dcs == t.dcs)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Empfangen: {0}", h), color = if (mine) Good else Warn, fontSize = Type.Caption, modifier = Modifier.weight(1f))
                if (!mine) TextButton(onClick = {
                    Radio.setTone(if (heard.ctcss >= 0) t.copy(mode = 1, ctcss = heard.ctcss) else t.copy(mode = 2, dcs = heard.dcs))
                }) { Text(tr("Übernehmen"), maxLines = 1, softWrap = false) }
            }
        } else if (!compact && t.mode != 0) {
            Text(
                tr("Öffnet nur bei Stationen mit diesem {0} (z. B. PMR446-Unterkanal, Relais). Der Ton wird herausgefiltert.", if (t.mode == 1) tr("Pilotton") else tr("Code")),
                color = TextDim, fontSize = Type.Hint,
            )
        }
    }
    if (pick) TonePicker(t, onDismiss = { pick = false }) { Radio.setTone(it); pick = false }
}

/** Grid of all 50 CTCSS tones or 104 DCS codes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TonePicker(t: ToneSetting, onDismiss: () -> Unit, onPick: (ToneSetting) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(if (t.mode == 1) tr("CTCSS-Ton") else tr("DCS-Code")) },
        text = {
            FlowRow(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (t.mode == 1) CTCSS_TONES.indices.forEach { i ->
                    FilterChip(selected = t.ctcss == i, onClick = { onPick(t.copy(ctcss = i)) }, label = { Text(ctcssLabel(i).removeSuffix(" Hz"), maxLines = 1, softWrap = false) })
                } else DCS_CODES.forEach { c ->
                    val signed = if (t.dcs < 0) -c else c
                    FilterChip(selected = abs(t.dcs) == c, onClick = { onPick(t.copy(dcs = signed)) }, label = { Text("%03d".format(c), maxLines = 1, softWrap = false) })
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
    )
}
