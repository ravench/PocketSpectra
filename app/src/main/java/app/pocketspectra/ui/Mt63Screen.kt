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
import androidx.compose.material.icons.filled.GridOn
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
import app.pocketspectra.rtty.Mt63Decoder
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.Mt63Bands
import app.pocketspectra.sdr.Mt63Settings
import app.pocketspectra.sdr.Mt63Tuning
import kotlin.math.roundToLong

/** MT63 sub-screen: frequency and bands, tuning display, received text, bandwidth and interleave. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Mt63Screen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.mt63Settings.collectAsState()
    val listen by Radio.mt63Listen.collectAsState()
    val text by Radio.mt63.text.collectAsState()
    val tuning by Radio.mt63.tuning.collectAsState()
    val paused by Radio.mt63.paused.collectAsState()
    val active = fn == Function.MT63
    var keypad by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.GridOn,
                title = "MT63",
                description = tr("Geschriebene Funkgespräche der Funkamateure auf 64 Trägern zugleich: Knackser und Störungen auf einzelnen Frequenzen schaden dem Text kaum."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startMt63() },
                onStop = { Radio.stop() },
                status = if (active) statusText(tuning) else null,
                trailing = { ListenSwitch(listen) { Radio.setMt63Listen(it) } },
            ) {
                FrequencyField(formatFreq(s.freq), s.freq) { keypad = true }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-100L, -10L, 10L, 100L).forEach { d ->
                        OutlinedButton(onClick = { Radio.setMt63(s.copy(freq = s.freq + d)) }, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.weight(1f)) {
                            FitText((if (d > 0) "+" else "−") + "${kotlin.math.abs(d)} Hz")
                        }
                    }
                }
                Text(tr("Mitte des Signals. Empfang in USB auf {0} (1,5 kHz darunter).", formatFreq(Mt63Bands.dialHz(s.freq))), color = TextDim, fontSize = Type.Hint)
                if (!hfCapable()) {
                    Text(tr("Unter 24 MHz nur mit V4 oder V3 mit Direct Sampling."), color = Warn, fontSize = Type.Hint)
                }
            }
        }
        if (active) {
            item { TuningDisplay(tuning, s) }
        }
        decodedText(ctx, "MT63", Radio.mt63, text, paused, active)
        item { SectionTitle(tr("Bänder")) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Mt63Bands.HAM.forEach { b ->
                    FilterChip(
                        selected = Mt63Bands.bandAt(s.freq) == b,
                        onClick = { Radio.setMt63(s.copy(freq = b.freq)) },
                        label = { Text(b.band, maxLines = 1, softWrap = false) },
                    )
                }
            }
        }
        item { SectionTitle(tr("Einstellungen")) }
        item {
            ChipRow(tr("Bandbreite"), Mt63Bands.BANDWIDTHS, s.bandwidth, { "$it Hz" }) { Radio.setMt63(s.copy(bandwidth = it)) }
        }
        item {
            ChipRow(tr("Verschachtelung"), listOf(false, true), s.longInterleave, { if (it) tr("Lang") else tr("Kurz") }) { Radio.setMt63(s.copy(longInterleave = it)) }
        }
        item {
            Text(
                tr("Bandbreite und Verschachtelung müssen stimmen, sonst kommt kein Text. Die Breite zeigt das Spektrum; üblich sind 1000 Hz und „Lang“. Der erste Text braucht je nach Bandbreite 2 bis 15 Sekunden."),
                color = TextDim,
                fontSize = Type.Hint,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(s.freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setMt63(s.copy(freq = it))
        }
    }
}

/** Audio spectrum with the place the decoder listens at; tapping a signal tunes to it. */
@Composable
private fun TuningDisplay(t: Mt63Tuning, s: Mt63Settings) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AudioSpectrum(t.spectrum, s, { hz -> Radio.setMt63(s.copy(freq = s.freq + hz.roundToLong())) }, Mt63Decoder.DISPLAY_SPAN) { x ->
            for (sign in listOf(-1, 1)) {
                val at = x((if (t.open) t.offsetHz else 0.0) + sign * s.bandwidth / 2.0)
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

private fun statusText(t: Mt63Tuning): String = when {
    t.open -> tr("Text kommt")
    else -> tr("Suche Signal …")
}
