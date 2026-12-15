// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.tr
import app.pocketspectra.sdr.Radio
import java.text.DateFormat
import java.util.Date

/** "123,4560 MHz" for a line of the factory calibration. */
internal fun factoryLineLabel(l: Radio.FactoryLine): String =
    if (l.moving) tr("{0} kHz neben der Stick-Mitte · {1} dB", String.format(I18n.locale, "%+.1f", l.hz / 1e3), l.promDb.toInt())
    else tr("{0} MHz · {1} dB", String.format(I18n.locale, "%.4f", l.hz / 1e6), l.promDb.toInt())

/**
 * Settings: the factory calibration ("Werksabgleich", Radio.startFactoryCal). With the antenna input
 * terminated the stick steps across its range and stores its own interference lines; the switch uses
 * them (notches on the fixed lines like on marked ones, the stick centre placed so the tuner filter
 * keeps them out), the list shows them, "Löschen" forgets them.
 */
@Composable
fun FactoryCalSection() {
    val st by Radio.factoryCalState.collectAsState()
    val cal by Radio.factoryCal.collectAsState()
    val on by Radio.factoryCalOn.collectAsState()
    // the device and the source decide whether it can start; read again with every recomposition
    val dev by Radio.device.collectAsState()
    val blocked = remember(dev, st.running) { Radio.factoryCalBlocked() }
    var ask by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }

    SectionTitle(tr("Werksabgleich"))
    Text(
        tr("Lernt die Störlinien des Sticks: Antenne ab, 50-Ω-Abschluss auf, starten (ca. 5 min). Danach filtert die App diese Linien – nie auf einem Träger oder unter einem stärkeren Signal – und legt die Stick-Mitte so, dass das Tunerfilter sie fernhält."),
        color = TextDim,
        fontSize = Type.Caption,
    )
    if (st.running) {
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    tr("{0} % · bei {1} MHz", (st.progress * 100).toInt(), String.format(I18n.locale, "%.1f", st.centerHz / 1e6)),
                    color = TextDim,
                    fontSize = Type.Caption,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { Radio.cancelFactoryCal() }) { Text(tr("Abbrechen")) }
            }
        }
    } else {
        FilledTonalButton(onClick = { ask = true }, enabled = blocked == null, modifier = Modifier.padding(vertical = 4.dp)) {
            Text(if (cal == null) tr("Werksabgleich starten") else tr("Werksabgleich wiederholen"))
        }
        blocked?.let { Text(it, color = TextDim, fontSize = Type.Caption) }
        st.error?.let { Text(tr("Abgebrochen: {0}", it), color = Warn, fontSize = Type.Caption) }
    }
    val c = cal
    if (c != null && !st.running) {
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM, I18n.locale).format(Date(c.atMs))
        Text(
            tr("Abgleich vom {0}: {1} feste Störlinien, {2} mitlaufende.", date, c.fixed.size, c.moving.size),
            fontSize = Type.Label,
        )
        if (c.antenna) Text(
            tr("Viele breite Signale: war noch eine Antenne dran? Mit Abschlusswiderstand wiederholen."),
            color = Warn,
            fontSize = Type.Caption,
        )
        SwitchRow(
            tr("Werksabgleich verwenden"),
            tr("Filtert feste Linien und wählt die Stick-Mitte danach. Aus: Messung bleibt gespeichert."),
            on,
        ) { v -> Radio.setFactoryCalOn(v) }
        val shown = if (showAll) c.lines else c.lines.take(5)
        shown.forEach { Text(factoryLineLabel(it), color = TextDim, fontSize = Type.Caption) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (c.lines.size > 5) TextButton(onClick = { showAll = !showAll }) {
                Text(if (showAll) tr("Weniger zeigen") else tr("Alle {0} zeigen", c.lines.size))
            }
            TextButton(onClick = { Radio.deleteFactoryCal() }) { Text(tr("Abgleich löschen")) }
        }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(tr("Werksabgleich starten?")) },
        text = {
            Text(tr("Antenne ab, 50-Ω-Abschluss drauf? Mit Antenne hält die App Sender für Störlinien. Laufender Empfang endet."))
        },
        confirmButton = { TextButton(onClick = { ask = false; Radio.startFactoryCal() }) { Text(tr("Starten")) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text(tr("Abbrechen")) } },
    )
}
