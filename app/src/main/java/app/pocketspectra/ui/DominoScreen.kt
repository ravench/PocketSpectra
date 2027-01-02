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
import androidx.compose.material.icons.filled.Casino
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
import app.pocketspectra.rtty.DominoDecoder
import app.pocketspectra.sdr.DominoBands
import app.pocketspectra.sdr.DominoSettings
import app.pocketspectra.sdr.DominoTuning
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.TextRunner
import kotlin.math.roundToLong

/** DominoEX and Thor sub-screen: frequency and bands, tuning display, received text, kind and speed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DominoScreen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.dominoSettings.collectAsState()
    val listen by Radio.dominoListen.collectAsState()
    val text by Radio.domino.text.collectAsState()
    val tuning by Radio.domino.tuning.collectAsState()
    val paused by Radio.domino.paused.collectAsState()
    val active = fn == Function.DOMINO
    var keypad by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Casino,
                title = "DominoEX / Thor",
                description = tr("Geschriebene Funkgespräche der Funkamateure mit 18 Tönen, unempfindlich gegen Echos und ungenaues Abstimmen. Thor ist dasselbe mit Fehlerkorrektur."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startDomino() },
                onStop = { Radio.stop() },
                status = if (active) statusText(tuning) else null,
                trailing = { ListenSwitch(listen) { Radio.setDominoListen(it) } },
            ) {
                FrequencyField(formatFreq(s.freq), s.freq) { keypad = true }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-100L, -10L, 10L, 100L).forEach { d ->
                        OutlinedButton(onClick = { Radio.setDomino(s.copy(freq = s.freq + d)) }, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.weight(1f)) {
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
        decodedText(ctx, "DominoEX", Radio.domino, text, paused, active)
        if (active && tuning.second.isNotBlank()) {
            item { Text(tr("Nebentext der Station: {0}", tuning.second.trim()), color = TextDim, fontSize = Type.Label) }
        }
        item { SectionTitle(tr("Bänder")) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DominoBands.HAM.forEach { b ->
                    FilterChip(
                        selected = DominoBands.bandAt(s.freq) == b,
                        onClick = { Radio.setDomino(s.copy(freq = b.freq)) },
                        label = { Text(b.band, maxLines = 1, softWrap = false) },
                    )
                }
            }
        }
        item { SectionTitle(tr("Einstellungen")) }
        item {
            ChipRow(tr("Art"), DominoDecoder.Family.entries, s.mode.family, { DominoBands.name(it) }) { Radio.setDomino(s.copy(mode = DominoBands.inFamily(it, s.mode))) }
        }
        item {
            ChipRow(tr("Tempo"), DominoBands.speeds(s.mode.family), s.mode, { it.speed }) { Radio.setDomino(s.copy(mode = it)) }
        }
        item {
            Text(
                tr("Art und Tempo müssen stimmen, sonst kommt kein Text. Üblich sind DominoEX 8, 11 und 16 sowie Thor 11, 16 und 22. „DominoEX FEC“ ist die Fehlerkorrektur aus MultiPSK. Bei langsamem Thor kommt der Text bis zu einer halben Minute verspätet."),
                color = TextDim,
                fontSize = Type.Hint,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(s.freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setDomino(s.copy(freq = it))
        }
    }
}

/** Audio spectrum with the place the decoder listens at; tapping a signal tunes to it. */
@Composable
private fun TuningDisplay(t: DominoTuning, s: DominoSettings) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AudioSpectrum(t.spectrum, s, { hz -> Radio.setDomino(s.copy(freq = s.freq + hz.roundToLong())) }) { x ->
            for (sign in listOf(-1, 1)) {
                val at = x((if (t.open) t.offsetHz else 0.0) + sign * s.mode.bandwidth() / 2)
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

private fun statusText(t: DominoTuning): String = when {
    t.open -> tr("Text kommt")
    else -> tr("Suche Signal …")
}
