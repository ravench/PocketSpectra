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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.pocketspectra.rtty.AudioBaseband
import app.pocketspectra.sdr.TextRunner

/** The received text of a text mode: pause, copy, share, delete, and the text itself in a scrolling box. */
internal fun LazyListScope.decodedText(ctx: Context, name: String, runner: TextRunner<*>, text: String, paused: Boolean, active: Boolean) {
    item {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            SectionTitle(tr("Text"), Modifier.weight(1f))
            IconButton(onClick = { runner.setPaused(!paused) }) {
                Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) tr("Fortsetzen") else tr("Pause"), tint = Accent)
            }
            if (text.isNotEmpty()) {
                IconButton(onClick = { copyText(ctx, name, text) }) { Icon(Icons.Default.ContentCopy, tr("Kopieren"), tint = Accent) }
                IconButton(onClick = { shareText(ctx, text) }) { Icon(Icons.Default.Share, tr("Teilen"), tint = Accent) }
                IconButton(onClick = { runner.clear() }) { Icon(Icons.Default.Delete, tr("Löschen"), tint = Accent) }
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
        item { Text(tr("Angehalten: Es wird weiter empfangen, der neue Text erscheint, sobald du ▶ antippst."), color = Warn, fontSize = Type.Hint) }
    }
}

/** A label and one chip per choice. */
@Composable
internal fun <T> ChipRow(label: String, choices: List<T>, selected: T, name: (T) -> String, onPick: (T) -> Unit) {
    ScrollRow(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = TextDim, fontSize = Type.Label)
        choices.forEach { c -> FilterChip(selected = c == selected, modifier = Modifier.keepVisible(c == selected), onClick = { onPick(c) }, label = { Text(name(c), maxLines = 1, softWrap = false) }) }
    }
}

/**
 * Audio spectrum of the receiver's passband (dB over its median) with the marks a decoder draws on
 * it; they get a function from Hz off the middle to x. [onTap] gets the Hz tapped; [key]: what it uses,
 * [span]: Hz shown.
 */
@Composable
internal fun AudioSpectrum(spectrum: FloatArray, key: Any?, onTap: (Double) -> Unit, span: Double = AudioBaseband.SPEC_SPAN, marks: DrawScope.((Double) -> Float) -> Unit) {
    val strongest = strongestAudioSignal(spectrum, span)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clip(RoundedCornerShape(Corner.M))
            .background(CanvasBg)
            .pointerInput(key) { detectTapGestures { p -> onTap((p.x / size.width - 0.5) * span) } }
            // for a screen reader: where the strongest signal is, and the tap on it as an action
            .semantics {
                contentDescription = audioSpectrumDescription(strongest)
                if (strongest != null) customActions = listOf(CustomAccessibilityAction(tr("Stärkstes Signal in die Mitte holen")) { onTap(strongest); true })
            },
    ) {
        val w = size.width
        val h = size.height
        val n = spectrum.size
        if (n > 0) {
            val bw = w / n
            for (i in 0 until n) {
                val v = (spectrum[i] / 30f).coerceIn(0f, 1f)
                drawRect(Accent.copy(alpha = 0.55f), Offset(i * bw, h * (1 - v)), Size(bw * 0.8f, h * v))
            }
        }
        marks { hz -> ((hz / span + 0.5) * w).toFloat() }
    }
}

/**
 * Hz off the middle of the strongest bin of an audio spectrum (dB over its median), if it stands
 * at least 6 dB over the median as the PSK tap needs (PskBands.snap); null = no signal.
 * [span]: Hz shown.
 */
internal fun strongestAudioSignal(spectrum: FloatArray, span: Double = AudioBaseband.SPEC_SPAN): Double? {
    if (spectrum.isEmpty()) return null
    val best = spectrum.indices.maxBy { spectrum[it] }
    if (spectrum[best] < 6f) return null
    val bin = span / spectrum.size
    return (best + 0.5) * bin - span / 2
}

/** What the audio spectrum shows, for a screen reader: the strongest signal, [hz] off the middle (null: none). */
internal fun audioSpectrumDescription(hz: Double?): String =
    if (hz == null) tr("Tonspektrum, kein Signal")
    else tr("Tonspektrum, stärkstes Signal {0} Hz neben der Mitte", String.format(app.pocketspectra.i18n.I18n.locale, "%+d", Math.round(hz / 10) * 10))

internal fun copyText(ctx: Context, name: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(name, text))
}

internal fun shareText(ctx: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(send, tr("Text teilen")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
