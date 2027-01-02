// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.Radio

/**
 * FreeDV on USB/LSB: switch, the mode held with its SNR, and the text the station sends beside its
 * speech. [overlay]: on the large spectrum (landscape), where the switch sits in the control column.
 */
@Composable
fun FreedvPanel(modifier: Modifier = Modifier, overlay: Boolean = false) {
    val f by Radio.freedv.collectAsState()
    Surface(
        color = if (overlay) Bg.copy(alpha = 0.72f) else Surface1,
        shape = RoundedCornerShape(if (overlay) Corner.S else Corner.L),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = if (f.on) 10.dp else 2.dp)) {
            Row(Modifier.heightIn(min = if (overlay) 32.dp else 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    listOfNotNull("FreeDV", f.mode).joinToString(" "), fontWeight = FontWeight.SemiBold,
                    fontSize = if (overlay) Type.Caption else Type.Body,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (f.mode != null) Text("SNR ${f.snrDb} dB", color = TextDim, fontSize = Type.Caption, maxLines = 1, modifier = Modifier.padding(end = 8.dp))
                if (!overlay) Switch(checked = f.on, onCheckedChange = { Radio.setFreedv(it) })
            }
            if (f.on) {
                if (f.mode == null) {
                    Text(tr("Sucht FreeDV: RADE V1 und V2, 700C, 700D, 700E und 1600. Bis dahin ist der Kanal als SSB zu hören."), color = TextDim, fontSize = Type.Caption)
                } else if (f.text.isNotEmpty()) {
                    Text(f.text, fontFamily = FontFamily.Monospace, fontSize = Type.Body)
                } else {
                    Text(tr("Digitale Sprache wird gespielt."), color = TextDim, fontSize = Type.Caption)
                }
            }
        }
    }
}
