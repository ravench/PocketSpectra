// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.pocketspectra.data.formatFreq
import app.pocketspectra.rtty.HellDecoder
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.HellBands
import app.pocketspectra.sdr.HellLine
import app.pocketspectra.sdr.HellSettings
import app.pocketspectra.sdr.HellTuning
import app.pocketspectra.sdr.PskBands
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.TextRunner
import java.io.File
import kotlin.math.roundToLong

/** Hellschreiber sub-screen: frequency and bands, tuning display, the printed strip, mode. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HellScreen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.hellSettings.collectAsState()
    val listen by Radio.hellListen.collectAsState()
    val lines by Radio.hell.lines.collectAsState()
    val tuning by Radio.hell.tuning.collectAsState()
    val paused by Radio.hell.paused.collectAsState()
    val active = fn == Function.HELL
    var keypad by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Print,
                title = "Hellschreiber",
                description = tr("Fernschreiben als Bild: Die Buchstaben kommen als Punkte an und werden gedruckt, lesen tust du sie selbst. Funkamateure auf Kurzwelle."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startHell() },
                onStop = { Radio.stop() },
                status = if (active) statusText(tuning) else null,
                trailing = { ListenSwitch(listen) { Radio.setHellListen(it) } },
            ) {
                FrequencyField(formatFreq(s.freq), s.freq) { keypad = true }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-100L, -10L, 10L, 100L).forEach { d ->
                        OutlinedButton(onClick = { Radio.setHell(s.copy(freq = s.freq + d)) }, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.weight(1f)) {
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
        printedStrip(ctx, lines, paused, active)
        item { SectionTitle(tr("Bänder")) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HellBands.HAM.forEach { b ->
                    FilterChip(
                        selected = HellBands.bandAt(s.freq) == b,
                        onClick = { Radio.setHell(s.copy(freq = b.freq)) },
                        label = { Text(b.band, maxLines = 1, softWrap = false) },
                    )
                }
            }
        }
        item { SectionTitle(tr("Einstellungen")) }
        item {
            ChipRow(tr("Art"), HellDecoder.Mode.values().toList(), s.mode, { HellBands.label(it) }) { Radio.setHell(s.copy(mode = it)) }
        }
        item {
            SwitchRow(tr("Umkehren"), tr("Schwarz und Weiß tauschen"), s.inverted) { Radio.setHell(s.copy(inverted = it)) }
            SwitchRow(tr("Rauschsperre"), tr("Nur drucken, wenn ein Signal da ist"), s.squelch) { Radio.setHell(s.copy(squelch = it)) }
        }
        item {
            Text(
                tr("Jede Zeile wird zweimal übereinander gedruckt, eine davon ist immer ganz. Üblich ist Feld-Hell. Läuft die Schrift bei FSK-Hell weiß auf schwarz, schalte „Umkehren“ um. Der Streifen bleibt bis zum Schließen der App."),
                color = TextDim,
                fontSize = Type.Hint,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(s.freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setHell(s.copy(freq = it))
        }
    }
}

/** Audio spectrum with the place the decoder listens at; tapping a signal tunes to it. */
@Composable
private fun TuningDisplay(t: HellTuning, s: HellSettings) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AudioSpectrum(t.spectrum, s, { hz ->
            val to = if (s.mode.shift == 0.0) PskBands.snap(Radio.hell.tuning.value.spectrum, hz) else hz
            Radio.setHell(s.copy(freq = s.freq + to.roundToLong()))
        }) { x ->
            for (sign in listOf(-1, 1)) {
                val at = x((if (t.signal) t.offsetHz else 0.0) + sign * (if (s.mode.shift > 0) s.mode.shift / 2 else s.mode.columns * 7))
                drawLine(if (t.signal) Good else ScaleText, Offset(at, 0f), Offset(at, size.height), strokeWidth = 1.dp.toPx())
            }
        }
        Text(
            if (t.signal && s.mode.shift == 0.0) tr("Signal {0} Hz neben der Mitte", String.format(app.pocketspectra.i18n.I18n.locale, "%+d", t.offsetHz.roundToLong()))
            else tr("Tippe auf die Mitte des Signals, bei Feld-Hell auf die Spitze."),
            color = TextDim,
            fontSize = Type.Hint,
        )
    }
}

private fun statusText(t: HellTuning): String = when {
    t.signal -> tr("Es wird gedruckt")
    else -> tr("Suche Signal …")
}

/** The printed strip: pause, share, delete, and the lines in a box that follows the newest. */
private fun LazyListScope.printedStrip(ctx: Context, lines: List<HellLine>, paused: Boolean, active: Boolean) {
    item {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            SectionTitle(tr("Papierstreifen"), Modifier.weight(1f))
            IconButton(onClick = { Radio.hell.setPaused(!paused) }) {
                Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) tr("Fortsetzen") else tr("Pause"), tint = Accent)
            }
            if (lines.isNotEmpty()) {
                IconButton(onClick = { shareStrip(ctx) }) { Icon(Icons.Default.Share, tr("Teilen"), tint = Accent) }
                IconButton(onClick = { Radio.hell.clear() }) { Icon(Icons.Default.Delete, tr("Löschen"), tint = Accent) }
            }
        }
    }
    item {
        Surface(color = CanvasBg, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
            if (lines.isEmpty()) {
                Text(
                    if (active) tr("Warte auf ein Signal …") else tr("Starte den Empfang, um den Streifen zu sehen."),
                    color = TextDim,
                    fontSize = Type.Body,
                    modifier = Modifier.heightIn(min = 120.dp).padding(10.dp),
                )
            } else {
                // from the bottom up, newest first: the line being printed stays in view
                LazyColumn(Modifier.heightIn(min = 120.dp, max = 320.dp).padding(6.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(lines.asReversed(), key = { it.id }) { StripLine(it) }
                }
            }
        }
    }
    if (paused) {
        item { Text(tr("Angehalten: Es wird weiter empfangen, der Rest erscheint, sobald du ▶ antippst."), color = Warn, fontSize = Type.Hint) }
    }
}

@Composable
private fun StripLine(line: HellLine) {
    val bmp = remember(line) {
        Bitmap.createBitmap(line.pixels(INK, PAPER), HellLine.WIDTH, HellLine.HEIGHT, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(
        bmp,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        filterQuality = FilterQuality.Medium,
        modifier = Modifier.fillMaxWidth().aspectRatio(HellLine.WIDTH * HellLine.STRETCH / HellLine.HEIGHT.toFloat()),
    )
}

private const val INK = 0xFF101010.toInt()
private const val PAPER = 0xFFF2EEDF.toInt()

/** Shares the strip as a picture. */
private fun shareStrip(ctx: Context) {
    val f = File(ctx.cacheDir, "exports/hellschreiber.png")
    if (runCatching { Radio.hell.savePicture(f) }.isFailure || !f.exists()) return
    val send = Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, tr("Papierstreifen teilen")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
