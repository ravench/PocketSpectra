// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.pocketspectra.data.Recording
import app.pocketspectra.data.RecordingInfo
import app.pocketspectra.data.RecordingStore
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** German name of a function for the recordings list. */
/** "12,3 MB" */
internal fun formatBytes(b: Long): String = when {
    b >= 1_000_000_000 -> String.format(app.pocketspectra.i18n.I18n.locale, "%.2f GB", b / 1e9)
    b >= 1_000_000 -> String.format(app.pocketspectra.i18n.I18n.locale, "%.1f MB", b / 1e6)
    else -> String.format(app.pocketspectra.i18n.I18n.locale, "%.0f kB", b / 1e3)
}

/** "1:05:12" / "4:07" */
internal fun formatDuration(s: Long): String =
    if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) else String.format(Locale.US, "%d:%02d", s / 60, s % 60)

/**
 * Extras → Aufnahmen: start/stop recordings of what is running, list of all recordings with
 * play (raw recordings as sample source), share and delete.
 */
@Composable
fun RecordingsScreen() {
    val ctx = LocalContext.current
    val fn by Radio.function.collectAsState()
    val rec by Radio.rec.collectAsState()
    val playback by Radio.playback.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var files by remember { mutableStateOf(emptyList<RecordingInfo>()) }
    var confirmDelete by remember { mutableStateOf<Recording?>(null) }
    // folder listing, sizes, dates and WAV headers: not on the main thread
    LaunchedEffect(refresh, rec.audio, rec.raw) {
        val list = withContext(Dispatchers.IO) { RecordingStore.listInfo(ctx.filesDir) }
        // the lazy list's items are set on the main thread: a list changed from another thread while
        // the main thread measures it breaks the list (IndexOutOfBoundsException). The app's effects
        // already go on there; under the UI tests' unconfined dispatcher they stay on the IO thread
        withContext(Dispatchers.Main.immediate) { files = list }
    }
    // the running recording grows: refresh the list every few seconds
    LaunchedEffect(rec.audio != null || rec.raw != null) {
        while (rec.audio != null || rec.raw != null) {
            delay(3000)
            refresh++
        }
    }

    val cols = listColumns()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionTitle(tr("Aufnehmen"))
            RecordControls(fn, rec, playback != null)
        }
        item { SectionTitle(tr("Gespeicherte Aufnahmen")) }
        if (files.isEmpty()) {
            item { Text(tr("Noch keine Aufnahmen."), color = TextDim, fontSize = Type.Body) }
        }
        cards(cols, files, key = { it.file.name }) { info ->
            val r = info.rec
            RecordingRow(
                info,
                playing = playback?.file == r.file,
                recording = r.file == rec.audio || r.file == rec.raw,
                onPlay = { Radio.playRecording(r) },
                onStopPlay = { Radio.stopPlayback() },
                onShare = { shareRecording(ctx, r.file) },
                onDelete = { confirmDelete = r },
            )
        }
        item {
            Text(
                tr("Rohsignale (.cu8) spielt die App ab wie einen Stick; auch für rtl_433, SDR++, SDR#. Analog ca. 230 MB/min, Sensoren ca. 30 MB/min."),
                color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(vertical = 12.dp),
            )
        }
    }
    confirmDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = Surface1,
            title = { Text(tr("Aufnahme löschen?")) },
            text = { Text(r.file.name) },
            confirmButton = {
                TextButton(onClick = {
                    if (Radio.playback.value?.file == r.file) Radio.stopPlayback()
                    r.file.delete()
                    confirmDelete = null
                    refresh++
                }) { Text(tr("Löschen"), color = Bad) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(tr("Abbrechen")) } },
        )
    }
}

/** Buttons for the audio and raw recording of the running function, with time and size. */
@Composable
private fun RecordControls(fn: Function, rec: app.pocketspectra.sdr.RecState, playing: Boolean) {
    val ctx = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(rec.started, rec.audio != null || rec.raw != null) {
        while (rec.audio != null || rec.raw != null) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    if (fn == Function.IDLE) {
        Text(tr("Starte zuerst eine Funktion (Analog, Sensoren, DAB+, ADS-B …), dann kannst du sie hier aufnehmen."), color = TextDim, fontSize = Type.Body)
        return
    }
    if (!Radio.rawRecordingAllowed(fn)) {
        Text(tr("Wireless M-Bus wird nicht aufgenommen: ein Rohsignal enthielte die Zählernummern und Zählerstände."), color = TextDim, fontSize = Type.Body)
        return
    }
    val audioPossible = fn == Function.RADIO || fn == Function.DAB
    ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (audioPossible) {
            FilledTonalButton(onClick = { if (rec.audio != null) Radio.stopAudioRecording() else Radio.startAudioRecording() }) {
                Icon(if (rec.audio != null) Icons.Default.Stop else Icons.Default.FiberManualRecord, null, tint = if (rec.audio != null) Bad else TextMain)
                Text(if (rec.audio != null) tr(" Ton stoppen") else tr(" Ton (WAV)"), maxLines = 1, softWrap = false)
            }
        }
        FilledTonalButton(enabled = !playing, onClick = { if (rec.raw != null) Radio.stopRawRecording() else Radio.startRawRecording() }) {
            Icon(if (rec.raw != null) Icons.Default.Stop else Icons.Default.FiberManualRecord, null, tint = if (rec.raw != null) Bad else TextMain)
            Text(if (rec.raw != null) tr(" Rohsignal stoppen") else tr(" Rohsignal"), maxLines = 1, softWrap = false)
        }
    }
    if (rec.audio != null || rec.raw != null) {
        val secs = (now - rec.started) / 1000
        val parts = buildList {
            if (rec.audio != null) add(tr("Ton {0}", formatBytes(rec.audioBytes)))
            if (rec.raw != null) add(tr("Rohsignal {0}", formatBytes(rec.rawBytes)))
        }
        Text("● ${formatDuration(secs)} · ${parts.joinToString(" · ")}", color = Bad, fontSize = Type.Body, modifier = Modifier.padding(top = 6.dp))
        if (rec.raw != null) {
            // asked every few seconds off the main thread, not with every redraw
            @SuppressLint("UsableSpace")  // only a rough estimate for the display
            val free by androidx.compose.runtime.produceState(-1L) {
                while (true) {
                    value = withContext(Dispatchers.IO) { ctx.filesDir.usableSpace }
                    delay(3000)
                }
            }
            val perSec = (rec.rawBytes / secs.coerceAtLeast(1)).coerceAtLeast(1)
            if (free >= 0) Text(tr("Speicher reicht noch für etwa {0}", formatDuration(free / perSec)), color = TextDim, fontSize = Type.Caption)
        }
        if (rec.dropped > 0) Text(tr("Speicher zu langsam: {0} verloren", formatBytes(rec.dropped)), color = Warn, fontSize = Type.Caption)
    } else if (playing) {
        Text(tr("Während der Wiedergabe einer Aufnahme kann kein Rohsignal aufgenommen werden."), color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 4.dp))
    }
}

/** One recording: name, function, frequency, length, size; play/stop, share, delete. */
@Composable
private fun RecordingRow(
    info: RecordingInfo,
    playing: Boolean,
    recording: Boolean,
    onPlay: () -> Unit,
    onStopPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val r = info.rec
    val date = SimpleDateFormat("dd.MM.yyyy HH:mm", app.pocketspectra.i18n.I18n.locale).format(Date(info.modified))
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val title = r.title
                Text(title, fontSize = Type.Lead, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val kind = if (r.isRaw) tr("Rohsignal") else tr("Ton||Aufnahme")
                Text(
                    "$kind · $date · ${formatDuration(info.seconds)} · ${formatBytes(info.sizeBytes)}" + if (recording) tr(" · läuft") else "",
                    color = if (recording) Bad else TextDim, fontSize = Type.Caption,
                )
            }
            if (r.isRaw && r.playable && !recording) {
                IconButton(onClick = if (playing) onStopPlay else onPlay) {
                    Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, if (playing) tr("Wiedergabe beenden") else tr("Abspielen"), tint = Accent)
                }
            }
            if (!recording) {
                IconButton(onClick = onShare) { Icon(Icons.Default.Share, tr("Teilen")) }
                IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, tr("Löschen")) }
            } else {
                Spacer(Modifier.width(12.dp))
            }
        }
    }
}

private fun shareRecording(ctx: Context, f: File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    val send = Intent(Intent.ACTION_SEND)
        .setType(if (f.name.endsWith(".wav")) "audio/wav" else "application/octet-stream")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, f.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, tr("Aufnahme teilen")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Round record button for radio and DAB+: WAV of what is heard; red while recording. */
@Composable
fun RecordButton(active: Boolean) {
    val rec by Radio.rec.collectAsState()
    val on = rec.audio != null
    androidx.compose.material3.FilledTonalIconButton(
        onClick = { if (on) Radio.stopAudioRecording() else Radio.startAudioRecording() },
        enabled = active || on,
        modifier = Modifier.padding(0.dp).then(Modifier.width(48.dp)),
    ) {
        Icon(if (on) Icons.Default.Stop else Icons.Default.FiberManualRecord, if (on) tr("Aufnahme stoppen") else tr("Ton aufnehmen"), tint = if (on || active) Bad else TextDim)
    }
}
