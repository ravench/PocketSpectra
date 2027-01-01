// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.pocketspectra.data.formatMhz
import app.pocketspectra.sdr.SignalCapture
import app.pocketspectra.sdr.modulationLabel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One analysed signal in the list: time, modulation, pulse count, duration, SNR, frequency offset. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CaptureCard(c: SignalCapture, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge(c.modulation, if (c.modulation == "FSK") Warn else Accent)
                Text(
                    "  " + modulationLabel(c.guess),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = Type.Lead,
                    modifier = Modifier.weight(1f),
                )
                Text(timeOf(c.time), color = TextDim, fontSize = Type.Caption)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 8.dp)) {
                Stat(tr("Pulse"), c.pulses.toString())
                Stat(tr("Dauer"), String.format(app.pocketspectra.i18n.I18n.locale, "%.1f ms", c.durationMs))
                c.snr?.let { Stat("SNR", String.format(app.pocketspectra.i18n.I18n.locale, "%.1f dB", it)) }
                c.freqOffsetKhz?.let { Stat(tr("Versatz"), String.format(app.pocketspectra.i18n.I18n.locale, "%+.1f kHz", it)) }
            }
            when {
                c.decodedAs != null -> Text(tr("Erkannt als {0}", c.decodedAs), color = Good, fontSize = Type.Caption, modifier = Modifier.padding(top = 6.dp))
                c.file != null -> Text(tr("Unbekanntes Signal · Rohdaten gespeichert"), color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** Label/value pair in the capture card. */
@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(value, fontSize = Type.Title, fontWeight = FontWeight.SemiBold)
        Text(label, color = TextDim, fontSize = Type.Hint)
    }
}

/** Detail dialog: pulse diagram from the saved raw file, analyzer report, share & flex decoder. */
@Composable
fun CaptureDetailDialog(c: SignalCapture, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text("${c.modulation} · ${modulationLabel(c.guess)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${formatMhz(c.freqHz, 2)} · ${timeOf(c.time)}", color = TextDim, fontSize = Type.Label)
                if (c.file != null && c.file.exists()) {
                    SectionTitle(if (c.modulation == "FSK") tr("Frequenzverlauf") else tr("Pulsdiagramm"))
                    PulsePlot(c.file, fsk = c.modulation == "FSK")
                }
                c.flex?.let { flex ->
                    SectionTitle(tr("Vorschlag für Decoder"))
                    Text(flex, fontFamily = FontFamily.Monospace, fontSize = Type.Caption)
                    TextButton(onClick = { copy(ctx, tr("rtl_433 -X '{0}'", flex)) }) { Text(tr("Als rtl_433-Befehl kopieren")) }
                }
                SectionTitle(tr("Analysebericht"))
                Text(
                    c.report.lines().filterNot { it.startsWith("view at") }.joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    fontSize = Type.Caption,
                    lineHeight = 15.sp,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
        dismissButton = {
            Row {
                c.triqUrl?.let { url ->
                    TextButton(onClick = {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text(tr("Pulse online")) }
                }
                if (c.file != null && c.file.exists()) {
                    TextButton(onClick = { share(ctx, c.file) }) { Text(tr("Teilen")) }
                }
            }
        },
    )
}

/** Envelope (OOK) or instantaneous frequency (FSK) of a 250 kS/s cu8 recording. */
@Composable
@Suppress("ProduceStateDoesNotAssignValue")  // lint misses the assignment of the withContext result
private fun PulsePlot(file: File, fsk: Boolean) {
    var zoom by remember { mutableIntStateOf(1) }
    val data by produceState<FloatArray?>(null, file, fsk) {
        value = withContext(Dispatchers.IO) { envelope(file, fsk) }
    }
    val d = data ?: return Text(tr("Lade …"), color = TextDim)
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 4, 16).forEach { z ->
                FilterChip(selected = zoom == z, onClick = { zoom = z }, label = { Text("${z}×", maxLines = 1, softWrap = false) })
            }
        }
        val widthDp = with(LocalDensity.current) { (d.size * zoom / 2).coerceAtMost(30000).toDp() }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Canvas(
                Modifier
                    .width(maxOf(widthDp, 280.dp))
                    .height(120.dp)
                    .clip(RoundedCornerShape(Corner.S))
                    .background(Bg)
                    .semantics { contentDescription = if (fsk) tr("Frequenzverlauf des Signals über die Zeit") else tr("Hüllkurve des Signals über die Zeit") },
            ) {
                val max = d.maxOrNull()?.takeIf { it > 0 } ?: 1f
                val min = d.minOrNull() ?: 0f
                val range = (max - min).takeIf { it > 1e-6f } ?: 1f
                val p = Path()
                d.forEachIndexed { i, v ->
                    val x = i.toFloat() / (d.size - 1) * size.width
                    val y = size.height - 8f - (v - min) / range * (size.height - 16f)
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                drawLine(Surface2, Offset(0f, size.height / 2), Offset(size.width, size.height / 2))
                drawPath(p, Accent, style = Stroke(width = 1.2.dp.toPx()))
            }
        }
        Text(
            tr("Gesamtdauer {0} ms · seitlich scrollen", String.format(app.pocketspectra.i18n.I18n.locale, "%.1f", d.size * kBucket / 250.0)),
            color = TextDim,
            fontSize = Type.Hint,
        )
    }
}

private const val kBucket = 8  // samples per plot point = 32 µs

private fun envelope(file: File, fsk: Boolean): FloatArray {
    val b = file.readBytes()
    val n = b.size / 2
    val out = FloatArray(n / kBucket)
    var pi = 0f
    var pq = 0f
    for (k in out.indices) {
        var acc = 0f
        for (j in 0 until kBucket) {
            val idx = (k * kBucket + j) * 2
            val i = ((b[idx].toInt() and 0xff) - 127.4f) / 128f
            val q = ((b[idx + 1].toInt() and 0xff) - 127.4f) / 128f
            acc += if (fsk) {
                // phase difference = instantaneous frequency
                val d = atan2(q * pi - i * pq, i * pi + q * pq)
                pi = i; pq = q
                d
            } else {
                sqrt(i * i + q * q)
            }
        }
        out[k] = acc / kBucket
    }
    return out
}

/** Time of day "HH:mm:ss". */
private fun timeOf(t: Long) = SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale).format(Date(t))

/** Copies text (e.g. the flex decoder string) to the clipboard. */
private fun copy(ctx: Context, text: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText("rtl_433", text))
}

/** Shares the saved raw recording (.cu8). */
private fun share(ctx: Context, f: File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/octet-stream")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, f.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, tr("Rohsignal teilen")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
