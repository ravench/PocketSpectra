// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.rtty.RttyDecoder
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.RttySettings
import app.pocketspectra.sdr.RttyStations
import app.pocketspectra.sdr.RttyTuning
import kotlin.math.roundToLong

/** RTTY sub-screen: frequency and presets, tuning display, received text, decoder settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RttyScreen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.rttySettings.collectAsState()
    val listen by Radio.rttyListen.collectAsState()
    val text by Radio.rtty.text.collectAsState()
    val tuning by Radio.rtty.tuning.collectAsState()
    val paused by Radio.rtty.paused.collectAsState()
    val active = fn == Function.RTTY
    var keypad by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Keyboard,
                title = "RTTY",
                description = tr("Funkfernschreiben (Kurzwelle): Wetter des Deutschen Wetterdienstes und Amateurfunk, 45,45–75 Baud, ITA2."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startRtty() },
                onStop = { Radio.stop() },
                status = if (active) statusText(tuning) else null,
                trailing = { ListenSwitch(listen) { Radio.setRttyListen(it) } },
            ) {
                FrequencyField(formatFreq(s.freq)) { keypad = true }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-1000L, -100L, 100L, 1000L).forEach { d ->
                        OutlinedButton(onClick = { Radio.setRtty(s.copy(freq = s.freq + d)) }, contentPadding = PaddingValues(horizontal = 4.dp), modifier = Modifier.weight(1f)) {
                            FitText((if (d > 0) "+" else "−") + if (kotlin.math.abs(d) >= 1000) "${kotlin.math.abs(d) / 1000} kHz" else "${kotlin.math.abs(d)} Hz")
                        }
                    }
                }
                Text(
                    tr("Mitte zwischen den Tönen. Empfang in USB auf {0} (1 kHz darunter).", formatFreq(RttyStations.dialHz(s.freq))) +
                        (RttyStations.stationAt(s.freq)?.let { " DWD ${it.call}." } ?: "") +
                        (RttyStations.segmentAt(s.freq)?.let { " " + tr("Amateurfunk {0}: Digimodes {1} bis {2}.", it.band, formatFreq(it.from), formatFreq(it.to)) } ?: ""),
                    color = TextDim,
                    fontSize = Type.Hint,
                )
                if (!hfCapable()) {
                    Text(tr("Unter 24 MHz nur mit V4 oder V3 mit Direct Sampling."), color = Warn, fontSize = Type.Hint)
                }
            }
        }
        if (active) {
            item { TuningDisplay(tuning, s) }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                SectionTitle(tr("Text"), Modifier.weight(1f))
                IconButton(onClick = { Radio.rtty.setPaused(!paused) }) {
                    Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) tr("Fortsetzen") else tr("Pause"), tint = Accent)
                }
                if (text.isNotEmpty()) {
                    IconButton(onClick = { copy(ctx, text) }) { Icon(Icons.Default.ContentCopy, tr("Kopieren"), tint = Accent) }
                    IconButton(onClick = { share(ctx, text) }) { Icon(Icons.Default.Share, tr("Teilen"), tint = Accent) }
                    IconButton(onClick = { Radio.rtty.clear() }) { Icon(Icons.Default.Delete, tr("Löschen"), tint = Accent) }
                }
            }
        }
        item {
            val scroll = rememberScrollState()
            // keyed on maxValue too: the new line is laid out before the scroll, so it is not left hidden
            LaunchedEffect(text.length, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
            Surface(color = CanvasBg, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                SelectionContainer(Modifier.heightIn(min = 120.dp, max = 320.dp).verticalScroll(scroll).padding(10.dp)) {
                    Text(
                        text.ifEmpty { if (active) tr("Warte auf Text …") else tr("Starte den Empfang, um Text zu sehen.") },
                        fontFamily = FontFamily.Monospace,
                        fontSize = Type.Body,
                        color = if (text.isEmpty()) TextDim else TextMain,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        if (paused) {
            item { Text(tr("Angehalten: Es wird weiter empfangen, der neue Text erscheint mit „Fortsetzen“."), color = Warn, fontSize = Type.Hint) }
        }
        item { SectionTitle(tr("Sender")) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(tr("Deutscher Wetterdienst (50 Baud)"), color = TextDim, fontSize = Type.Label)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RttyStations.DWD.forEach { st ->
                            FilterChip(
                                selected = s.freq == st.freq,
                                onClick = { Radio.setRtty(s.copy(freq = st.freq, baud = st.baud, shift = st.shift)) },
                                label = { Text(formatFreq(st.freq), maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(tr("Amateurfunk (45,45 Baud, 170 Hz)"), color = TextDim, fontSize = Type.Label)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RttyStations.HAM.forEach { seg ->
                            FilterChip(
                                selected = s.freq in seg.from..seg.to,
                                onClick = { Radio.setRtty(s.copy(freq = seg.from, baud = 45.45, shift = 170)) },
                                label = { Text(seg.band, maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                }
            }
        }
        item { SectionTitle(tr("Einstellungen")) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ChipRow(tr("Baud"), listOf(45.45, 50.0, 75.0), s.baud, { if (it == 45.45) app.pocketspectra.data.localDecimal("45,45") else it.toInt().toString() }) { Radio.setRtty(s.copy(baud = it)) }
                ChipRow(tr("Shift"), listOf(85, 170, 450, 850), s.shift, { "$it Hz" }) { Radio.setRtty(s.copy(shift = it)) }
                ChipRow(
                    tr("Polarität"), listOf(RttyDecoder.AUTO, RttyDecoder.NORMAL, RttyDecoder.REVERSE), s.polarity,
                    { when (it) { RttyDecoder.AUTO -> tr("Auto"); RttyDecoder.NORMAL -> tr("Normal"); else -> tr("Umgekehrt") } },
                ) { Radio.setRtty(s.copy(polarity = it)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Nach Leerzeichen Buchstaben"), fontSize = Type.Label)
                        Text(tr("„Unshift on Space“: Leerzeichen schaltet auf Buchstaben. Aus, falls danach Buchstaben statt Zahlen erscheinen."), color = TextDim, fontSize = Type.Hint)
                    }
                    Switch(checked = s.unshiftOnSpace, onCheckedChange = { Radio.setRtty(s.copy(unshiftOnSpace = it)) })
                }
            }
        }
        item {
            Text(
                tr("Normal: Mark ist der höhere Ton. Zeichensatz ITA2 (CCITT). Text bleibt bis zum Schließen."),
                color = TextDim,
                fontSize = Type.Hint,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(s.freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setRtty(s.copy(freq = it))
        }
    }
}

/** A label and one chip per choice. */
@Composable
private fun <T> ChipRow(label: String, choices: List<T>, selected: T, name: (T) -> String, onPick: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = TextDim, fontSize = Type.Label)
        choices.forEach { c -> FilterChip(selected = c == selected, onClick = { onPick(c) }, label = { Text(name(c), maxLines = 1, softWrap = false) }) }
    }
}

/**
 * Tuning aid: the audio spectrum of the receiver's passband with the places where the decoder
 * expects the two tones (thin lines) and the tones it found (M, S). Tapping a point tunes there.
 */
@Composable
private fun TuningDisplay(t: RttyTuning, s: RttySettings) {
    val center = RttyDecoder.CENTER
    val span = RttyDecoder.SPEC_SPAN
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(72.dp)
                .clip(RoundedCornerShape(Corner.M))
                .background(CanvasBg)
                .pointerInput(s) {
                    detectTapGestures { p ->
                        val hz = (p.x / size.width - 0.5) * span
                        Radio.setRtty(s.copy(freq = s.freq + (hz / 10).roundToLong() * 10))
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            fun x(hzFromCenter: Double) = ((hzFromCenter / span + 0.5) * w).toFloat()
            val n = t.spectrum.size
            if (n > 0) {
                val bw = w / n
                for (i in 0 until n) {
                    val v = (t.spectrum[i] / 30f).coerceIn(0f, 1f)
                    drawRect(Accent.copy(alpha = 0.55f), Offset(i * bw, h * (1 - v)), Size(bw * 0.8f, h * v))
                }
            }
            for (sign in listOf(-1, 1)) {
                drawLine(ScaleText, Offset(x(sign * s.shift / 2.0), 0f), Offset(x(sign * s.shift / 2.0), h), strokeWidth = 1.dp.toPx())
            }
            for ((hz, c) in listOf(t.markHz to Good, t.spaceHz to Warn)) {
                if (!hz.isNaN()) drawRect(c, Offset(x(hz - center) - 2.dp.toPx(), 0f), Size(4.dp.toPx(), 8.dp.toPx()))
            }
        }
        Text(
            if (t.markHz.isNaN()) {
                tr("Keine zwei Töne im Abstand {0} Hz. Tippe auf ein Signal, um es in die Mitte zu holen.", s.shift)
            } else {
                tr("Mark {0} Hz (grün), Space {1} Hz (gelb), Ablage {2} Hz, {3}", t.markHz.roundToLong(), t.spaceHz.roundToLong(),
                    String.format(app.pocketspectra.i18n.I18n.locale, "%+d", t.offsetHz.roundToLong()), if (t.reversed) tr("umgekehrt") else tr("normal"))
            },
            color = TextDim,
            fontSize = Type.Hint,
        )
    }
}

private fun statusText(t: RttyTuning): String = when {
    t.open -> tr("Text kommt")
    !t.markHz.isNaN() -> tr("Töne gefunden, warte auf Text …")
    else -> tr("Suche Signal …")
}

private fun copy(ctx: Context, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("RTTY", text))
}

private fun share(ctx: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(send, tr("RTTY-Text teilen")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
