// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.MfskBands
import app.pocketspectra.sdr.MfskPicture
import app.pocketspectra.sdr.MfskSettings
import app.pocketspectra.sdr.MfskTuning
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.SstvImage
import app.pocketspectra.sdr.TextRunner
import kotlin.math.roundToLong

/** MFSK sub-screen: frequency, tuning display, the picture coming in, received text, stations, kind and saved pictures. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MfskScreen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.mfskSettings.collectAsState()
    val listen by Radio.mfskListen.collectAsState()
    val text by Radio.mfsk.text.collectAsState()
    val tuning by Radio.mfsk.tuning.collectAsState()
    val paused by Radio.mfsk.paused.collectAsState()
    val live by Radio.mfsk.live.collectAsState()
    val images by Radio.mfsk.images.collectAsState()
    val active = fn == Function.MFSK
    var keypad by rememberSaveable { mutableStateOf(false) }
    var show by remember { mutableStateOf<SstvImage?>(null) }
    val ctx = LocalContext.current

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Newspaper,
                title = "MFSK",
                description = tr("Texte und Bilder auf Kurzwelle: die Sendung „Shortwave Radiogram“ der Rundfunksender WINB und WRMI, dazu geschriebene Gespräche der Funkamateure (MFSK8 bis MFSK64)."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startMfsk() },
                onStop = { Radio.stop() },
                status = if (active) statusText(tuning, live) else null,
                trailing = { ListenSwitch(listen) { Radio.setMfskListen(it) } },
            ) {
                FrequencyField(formatFreq(s.freq), s.freq) { keypad = true }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-100L, -10L, 10L, 100L).forEach { d ->
                        OutlinedButton(onClick = { Radio.setMfsk(s.copy(freq = s.freq + d)) }, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.weight(1f)) {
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
        live?.let { p ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Image(
                        p.image,
                        contentDescription = tr("Bild"),
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.Medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(p.image.width.toFloat() / p.image.height)
                            .clip(RoundedCornerShape(Corner.M))
                            .background(Surface1),
                    )
                    OutlinedButton(onClick = { Radio.mfsk.endPicture() }) { Text(tr("Bild beenden"), maxLines = 1, softWrap = false) }
                }
            }
        }
        decodedText(ctx, "MFSK", Radio.mfsk, text, paused, active)
        item { SectionTitle(tr("Sender")) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Shortwave Radiogram (WINB, WRMI)", color = TextDim, fontSize = Type.Label)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MfskBands.RADIOGRAM.forEach { f ->
                            FilterChip(
                                selected = s.freq == f + MfskBands.AM_AUDIO,
                                onClick = { Radio.setMfsk(MfskSettings(f + MfskBands.AM_AUDIO)) },
                                label = { Text(formatFreq(f), maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                    Text(tr("Der Knopf stellt die Mitte der Töne ein, 1,5 kHz über der Sendefrequenz. Sendezeiten: swradiogram.net."), color = TextDim, fontSize = Type.Hint)
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(tr("Amateurfunk"), color = TextDim, fontSize = Type.Label)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MfskBands.HAM.forEach { b ->
                            FilterChip(
                                selected = MfskBands.bandAt(s.freq) == b,
                                onClick = { Radio.setMfsk(s.copy(freq = b.freq)) },
                                label = { Text(b.band, maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                }
            }
        }
        item { SectionTitle(tr("Einstellungen")) }
        item {
            ChipRow(tr("Art"), MfskBands.KINDS, s.kind, { if (it == MfskBands.AUTO) tr("Auto") else "MFSK$it" }) { Radio.setMfsk(s.copy(kind = it)) }
        }
        item {
            Text(
                tr("„Auto“ erkennt MFSK16, MFSK32 und MFSK64, auch wenn sie sich in einer Sendung abwechseln. MFSK8 stellst du von Hand ein."),
                color = TextDim,
                fontSize = Type.Hint,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        item { SectionTitle(tr("Empfangene Bilder ({0})", images.size)) }
        if (images.isEmpty()) {
            item { Text(tr("Noch keine Bilder. Sie werden automatisch gespeichert."), color = TextDim, fontSize = Type.Label) }
        }
        pictureGrid(images) { show = it }
    }

    if (keypad) {
        FrequencyKeypadDialog(s.freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setMfsk(s.copy(freq = it))
        }
    }
    show?.let { img ->
        PictureDialog(img, tr("Bild teilen"), onDelete = { Radio.mfsk.delete(img); show = null }, onDismiss = { show = null })
    }
}

/** Audio spectrum with the place the decoder listens at; tapping a signal tunes to it. */
@Composable
private fun TuningDisplay(t: MfskTuning, s: MfskSettings) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AudioSpectrum(t.spectrum, s, { hz -> Radio.setMfsk(s.copy(freq = s.freq + hz.roundToLong())) }) { x ->
            for (sign in listOf(-1, 1)) {
                val at = x((if (t.open) t.offsetHz else 0.0) + sign * t.bandwidth / 2)
                drawLine(if (t.open) Good else ScaleText, Offset(at, 0f), Offset(at, size.height), strokeWidth = 1.dp.toPx())
            }
        }
        Text(
            if (t.open) "MFSK${t.kind} · " + tr("Signal {0} Hz neben der Mitte, Güte {1} %", String.format(app.pocketspectra.i18n.I18n.locale, "%+d", t.offsetHz.roundToLong()), (t.quality * 100).toInt())
            else tr("Tippe auf die Mitte des Signals; bis etwa 60 Hz daneben findet die App es selbst."),
            color = TextDim,
            fontSize = Type.Hint,
        )
    }
}

private fun statusText(t: MfskTuning, p: MfskPicture?): String = when {
    p != null -> tr("Bild: Zeile {0} von {1}", p.lines, p.height)
    t.open -> tr("Text kommt")
    else -> tr("Suche Signal …")
}
