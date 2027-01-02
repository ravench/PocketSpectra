// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Textsms
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.OliviaBands
import app.pocketspectra.sdr.OliviaSettings
import app.pocketspectra.sdr.OliviaTuning
import app.pocketspectra.sdr.TextRunner
import kotlin.math.roundToLong

/** Olivia and Contestia sub-screen: frequency and bands, tuning display, received text, tones and bandwidth. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OliviaScreen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.oliviaSettings.collectAsState()
    val listen by Radio.oliviaListen.collectAsState()
    val text by Radio.olivia.text.collectAsState()
    val tuning by Radio.olivia.tuning.collectAsState()
    val paused by Radio.olivia.paused.collectAsState()
    val active = fn == Function.OLIVIA
    var keypad by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Textsms,
                title = "Olivia",
                description = tr("Geschriebene Funkgespräche der Funkamateure, langsam, aber noch lesbar, wenn das Signal im Rauschen kaum zu hören ist. Auch Contestia."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startOlivia() },
                onStop = { Radio.stop() },
                status = if (active) statusText(tuning) else null,
                trailing = { ListenSwitch(listen) { Radio.setOliviaListen(it) } },
            ) {
                FrequencyField(formatFreq(s.freq), s.freq) { keypad = true }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-100L, -10L, 10L, 100L).forEach { d ->
                        OutlinedButton(onClick = { Radio.setOlivia(s.copy(freq = s.freq + d)) }, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.weight(1f)) {
                            FitText((if (d > 0) "+" else "−") + "${kotlin.math.abs(d)} Hz")
                        }
                    }
                }
                Text(tr("Mitte des Signals. Empfang in USB auf {0} (1 kHz darunter).", formatFreq(TextRunner.dialHz(s.freq))), color = TextDim, fontSize = Type.Hint)
                if (!hfCapable()) {
                    Text(tr("Unter 24 MHz nur mit V4 oder V3 mit Direct Sampling."), color = Warn, fontSize = Type.Hint)
                }
            }
        }
        if (active) {
            item { TuningDisplay(tuning, s) }
        }
        decodedText(ctx, "Olivia", Radio.olivia, text, paused, active)
        item { SectionTitle(tr("Bänder")) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OliviaBands.HAM.forEach { b ->
                    FilterChip(
                        selected = OliviaBands.bandAt(s.freq) == b,
                        onClick = { Radio.setOlivia(s.copy(freq = b.freq, kind = b.kind, contestia = false)) },
                        label = { Text(b.band, maxLines = 1, softWrap = false) },
                    )
                }
            }
        }
        item { SectionTitle(tr("Einstellungen")) }
        item {
            ChipRow(tr("Art"), listOf(false, true), s.contestia, { if (it) "Contestia" else "Olivia" }) { Radio.setOlivia(s.copy(contestia = it)) }
        }
        item {
            ChipRow(tr("Töne/Hz"), OliviaBands.KINDS, s.kind, { it.label }) { Radio.setOlivia(s.copy(kind = it)) }
        }
        item {
            Text(
                tr("Zahl der Töne und Breite müssen stimmen, sonst kommt kein Text. Üblich sind 8/250, 16/500 und 32/1000: Schau im Spektrum, wie breit das Signal ist. Der erste Text braucht je nach Art 2 bis 30 Sekunden."),
                color = TextDim,
                fontSize = Type.Hint,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(s.freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setOlivia(s.copy(freq = it))
        }
    }
}

/** Audio spectrum with the place the decoder listens at; tapping a signal tunes to it. */
@Composable
private fun TuningDisplay(t: OliviaTuning, s: OliviaSettings) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AudioSpectrum(t.spectrum, s, { hz -> Radio.setOlivia(s.copy(freq = s.freq + hz.roundToLong())) }) { x ->
            for (sign in listOf(-1, 1)) {
                val at = x((if (t.open) t.offsetHz else 0.0) + sign * s.kind.bandwidth / 2.0)
                drawLine(if (t.open) Good else ScaleText, Offset(at, 0f), Offset(at, size.height), strokeWidth = 1.dp.toPx())
            }
        }
        Text(
            if (t.open) tr("Signal {0} Hz neben der Mitte, Güte {1} %", String.format(app.pocketspectra.i18n.I18n.locale, "%+d", t.offsetHz.roundToLong()), (t.quality * 100).toInt())
            else tr("Tippe auf die Mitte des Signals; die Linien zeigen, wie breit es sein soll."),
            color = TextDim,
            fontSize = Type.Hint,
        )
    }
}

private fun statusText(t: OliviaTuning): String = when {
    t.open -> tr("Text kommt")
    else -> tr("Suche Signal …")
}
