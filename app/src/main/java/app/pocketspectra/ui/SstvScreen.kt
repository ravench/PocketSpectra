// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.pocketspectra.data.Demod
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.SstvImage
import coil.compose.AsyncImage
import java.util.Date
import java.util.Locale

/** Known SSTV frequencies (ISS, amateur radio calling frequencies); [hf] needs a HF-capable stick. */
private data class SstvPreset(val name: String, val freq: Long, val demod: Demod, val hf: Boolean = false)

private val SSTV_PRESETS = listOf(
    SstvPreset("ISS", 145_800_000, Demod.NFM),
    SstvPreset("2 m", 144_500_000, Demod.NFM),
    SstvPreset("70 cm", 433_400_000, Demod.NFM),
    SstvPreset("80 m", 3_735_000, Demod.LSB, true),
    SstvPreset("40 m", 7_165_000, Demod.LSB, true),
    SstvPreset("20 m", 14_230_000, Demod.USB, true),
    SstvPreset("15 m", 21_340_000, Demod.USB, true),
    SstvPreset("10 m", 28_680_000, Demod.USB, true),
)

/** SSTV sub-screen: frequency presets, live picture with mode and progress, gallery. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SstvScreen() {
    val fn by Radio.function.collectAsState()
    val freq by Radio.sstvFreq.collectAsState()
    val demod by Radio.sstvDemod.collectAsState()
    val listen by Radio.sstvListen.collectAsState()
    val live by Radio.sstv.live.collectAsState()
    val mode by Radio.sstv.mode.collectAsState()
    val progress by Radio.sstv.progress.collectAsState()
    val partial by Radio.sstv.partial.collectAsState()
    val level by Radio.sstv.level.collectAsState()
    val images by Radio.sstv.images.collectAsState()
    // a picture whose beginning was missed: nobody knows how much is still to come
    val how = if (partial) tr("Teilbild") else "${(progress * 100).toInt()} %"
    val active = fn == Function.SSTV
    var keypad by rememberSaveable { mutableStateOf(false) }
    var show by remember { mutableStateOf<SstvImage?>(null) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = androidx.compose.material.icons.Icons.Default.Image,
                title = "SSTV",
                description = tr("Slow-Scan-TV (Robot, Martin, Scottie, PD, Wraase), Modus automatisch. ISS zu Anlässen auf 145,800 MHz."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startSstv() },
                onStop = { Radio.stop() },
                status = if (active) (if (progress >= 0) "$mode · $how" else tr("warte auf Bild …")) else null,
                trailing = { ListenSwitch(listen) { Radio.setSstvListen(it) } },
            ) {
                FrequencyField(formatFreq(freq), freq) { keypad = true }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SSTV_PRESETS.forEach { p ->
                        FilterChip(
                            selected = freq == p.freq,
                            onClick = { Radio.setSstv(p.freq, p.demod) },
                            label = { Text("${p.name} · ${p.demod.label}" + if (p.hf && !hfCapable()) " · " + tr("KW-Stick") else "", maxLines = 1, softWrap = false) },
                        )
                    }
                }
                ScrollRow(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("Modulation"), color = TextDim, fontSize = Type.Label)
                    listOf(Demod.NFM, Demod.USB, Demod.LSB).forEach { d ->
                        FilterChip(selected = demod == d, modifier = Modifier.keepVisible(demod == d), onClick = { Radio.setSstv(freq, d) }, label = { Text(if (d == Demod.NFM) "FM" else d.label, maxLines = 1, softWrap = false) })
                    }
                }
            }
        }
        if (active) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Audio"), color = TextDim, fontSize = Type.Caption)
                    LinearProgressIndicator(
                        progress = { level },
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp).height(6.dp),
                        color = Accent,
                        trackColor = Surface2,
                        drawStopIndicator = {},
                        gapSize = 0.dp,
                    )
                    Text(
                        if (progress >= 0) "$mode · $how" else tr("warte auf Bild …"),
                        color = if (progress >= 0) Good else TextDim,
                        fontSize = Type.Caption,
                    )
                }
            }
        }
        live?.let { bmp ->
            item {
                Image(
                    bmp,
                    contentDescription = tr("SSTV-Bild"),
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.Low,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(bmp.width.toFloat() / bmp.height)
                        .clip(RoundedCornerShape(Corner.M))
                        .background(Surface1),
                )
            }
        }
        item { SectionTitle(tr("Empfangene Bilder ({0})", images.size)) }
        if (images.isEmpty()) {
            item { Text(tr("Noch keine Bilder. Sie werden automatisch gespeichert."), color = TextDim, fontSize = Type.Label) }
        }
        pictureGrid(images) { show = it }
    }

    if (keypad) {
        FrequencyKeypadDialog(freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setSstv(it, demod)
        }
    }
    show?.let { img ->
        PictureDialog(img, tr("SSTV-Bild teilen"), onDelete = { Radio.sstv.delete(img); show = null }, onDismiss = { show = null })
    }
}

/** Saved pictures as thumbnails, three in a row (SSTV and fax). */
fun LazyListScope.pictureGrid(images: List<SstvImage>, onOpen: (SstvImage) -> Unit) {
    items(images.chunked(3), key = { row -> row.first().file.name }) { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { img ->
                AsyncImage(
                    model = img.file,
                    contentDescription = listOfNotNull(img.mode, img.freqHz.takeIf { it > 0 }?.let { app.pocketspectra.data.formatFreq(it) }).joinToString(", "),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .weight(1f)
                        .aspectRatio(4f / 3f)
                        .clip(RoundedCornerShape(Corner.M))
                        .background(Surface1)
                        .clickable { onOpen(img) },
                )
            }
            repeat(3 - row.size) { Box(Modifier.weight(1f)) }
        }
    }
}

/** One saved picture large, with share and delete. */
@Composable
fun PictureDialog(img: SstvImage, shareTitle: String, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var zoom by remember { mutableStateOf(false) }
    if (zoom) ZoomImageDialog(img.file, img.mode) { zoom = false }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(img.mode) },
        text = {
            Column {
                // a weather chart of 1810 px is not readable at dialog width: a tap opens it full screen
                AsyncImage(
                    model = img.file, contentDescription = img.mode, contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).clickable { zoom = true },
                )
                Text(tr("Antippen: Vollbild, mit zwei Fingern zoomen"), color = TextDim, fontSize = Type.Hint)
                // where and when it was received (the frequency is not known for pictures of older versions)
                Text(
                    listOfNotNull(
                        img.freqHz.takeIf { it > 0 }?.let { app.pocketspectra.data.formatFreq(it) },
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.MEDIUM, app.pocketspectra.i18n.I18n.locale).format(Date(img.time)),
                    ).joinToString(" · "),
                    color = TextDim,
                    fontSize = Type.Caption,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { share(ctx, img, shareTitle) }) { Text(tr("Teilen")) } },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text(tr("Löschen"), color = Bad) }
                TextButton(onClick = onDismiss) { Text(tr("Schließen")) }
            }
        },
    )
}

/** Shares a picture via FileProvider. */
private fun share(ctx: Context, img: SstvImage, title: String) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", img.file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** A picture full screen: pinch to zoom (up to 8x), drag to move, double tap back to fit. */
@Composable
fun ZoomImageDialog(file: java.io.File, description: String, onDismiss: () -> Unit) {
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val state = androidx.compose.foundation.gestures.rememberTransformableState { z, pan, _ ->
        scale = (scale * z).coerceIn(1f, 8f)
        offset = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero else offset + pan
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
            AsyncImage(
                model = file, contentDescription = description, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = 1f; offset = androidx.compose.ui.geometry.Offset.Zero }) }
                    .transformable(state)
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            )
            androidx.compose.material3.IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.Close, tr("Schließen"), tint = androidx.compose.ui.graphics.Color.White)
            }
        }
    }
}

