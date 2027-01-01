// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import app.pocketspectra.data.countChannels

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.pocketspectra.data.Memory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.pocketspectra.data.bandAt
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Radio
import java.io.File

/** All stored channels, grouped, with tune / edit / scan flag / export / import. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemorySheet(currentFreq: Long, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val all by Radio.memories.collectAsState()
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf<Memory?>(null) }
    var saveNew by rememberSaveable { mutableStateOf(false) }
    val groups = Radio.memoryGroups
    val list = all.filter { group == null || it.group == group }
    val scope = rememberCoroutineScope()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // off the main thread and at most 1 MB: a raw recording picked by mistake (hundreds of
        // MB, the picker allows any file) must not freeze the app
        scope.launch {
            // reading the JSON (up to 1 MB) there too; only adding the channels is done here
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)!!.use { inp ->
                        val b = inp.readNBytesCompat(IMPORT_MAX + 1)
                        if (b.size > IMPORT_MAX) null else Radio.parseMemories(String(b, Charsets.UTF_8))
                    }
                }.getOrNull()
            }
            val n = read?.let { Radio.addMemories(it) } ?: -1
            Toast.makeText(ctx, if (n >= 0) trCount(n, N("{0} importiert||Einzahl"), N("{0} importiert"), countChannels(n)) else tr("Datei konnte nicht gelesen werden"), Toast.LENGTH_SHORT).show()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Surface1) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Speicherkanäle"), fontSize = Type.Sheet, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                FilledTonalButton(onClick = { saveNew = true }) { Text("+ ${formatFreq(currentFreq)}") }
            }
            ScrollRow(
                Modifier.padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(selected = group == null, modifier = Modifier.keepVisible(group == null), onClick = { group = null }, label = { Text(tr("Alle ({0})", all.size), maxLines = 1, softWrap = false) })
                groups.forEach { g ->
                    val n = all.count { it.group == g }
                    FilterChip(selected = group == g, modifier = Modifier.keepVisible(group == g), onClick = { group = g }, label = { Text("${Memory.groupLabel(g)} ($n)", maxLines = 1, softWrap = false) })
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (list.isEmpty()) {
                item {
                    Text(
                        tr("Noch keine Kanäle. Mit „+“ speicherst du die aktuelle Frequenz samt Modulation."),
                        color = TextDim,
                        fontSize = Type.Label,
                    )
                }
            }
            items(list, key = { it.id }) { m ->
                FrequencySurface(
                    m.freq,
                    selected = m.freq == currentFreq,  // announced, not only drawn
                    onClick = { Radio.tuneMemory(m); onDismiss() },
                    color = if (m.freq == currentFreq) Selected else Surface2, border = selectedBorder(m.freq == currentFreq),
                    shape = RoundedCornerShape(Corner.M),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(m.name, fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
                            Text(
                                "${formatFreq(m.freq)} · ${m.demod.label} · ${Memory.groupLabel(m.group)}",
                                color = TextDim,
                                fontSize = Type.Caption,
                            )
                        }
                        Checkbox(checked = m.scan, onCheckedChange = { Radio.updateMemory(m.copy(scan = it)) })
                        IconButton(onClick = { edit = m }) { Icon(Icons.Default.Edit, tr("Bearbeiten"), tint = TextDim) }
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("☑ = beim Speicher-Scan dabei"), color = TextDim, fontSize = Type.Hint, modifier = Modifier.weight(1f))
            TextButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text(tr("Import")) }
            TextButton(onClick = { scope.launch { exportMemories(ctx) } }, enabled = all.isNotEmpty()) { Text(tr("Export")) }
        }
    }

    if (saveNew) {
        SaveMemoryDialog(currentFreq, group ?: Memory.DEFAULT_GROUP, onDismiss = { saveNew = false })
    }
    edit?.let { m -> EditMemoryDialog(m, onDismiss = { edit = null }) }
}

/** Dialog to store the current frequency. */
@Composable
fun SaveMemoryDialog(freq: Long, defaultGroup: String, onDismiss: () -> Unit) {
    val ps = remember { Radio.rds.value.ps }  // station name at the moment the dialog opens
    var name by remember { mutableStateOf(ps.ifEmpty { bandAt(freq)?.name?.let { "$it ${formatFreq(freq)}" } ?: formatFreq(freq) }) }
    var group by remember { mutableStateOf(defaultGroup) }
    var scan by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(tr("Kanal speichern")) },
        text = { MemoryFields(name, { name = it }, group, { group = it }, scan, { scan = it }) },
        confirmButton = { TextButton(onClick = { Radio.saveMemory(name, group, scan, freq); onDismiss() }) { Text(tr("Speichern")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

/** Edit name, group and scan flag of a stored channel, or delete it. */
@Composable
private fun EditMemoryDialog(m: Memory, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(m.name) }
    var group by remember { mutableStateOf(m.group) }
    var scan by remember { mutableStateOf(m.scan) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text("${formatFreq(m.freq)} · ${m.demod.label}") },
        text = { MemoryFields(name, { name = it }, group, { group = it }, scan, { scan = it }) },
        confirmButton = {
            TextButton(onClick = {
                Radio.updateMemory(m.copy(name = name.ifBlank { m.name }, group = group.ifBlank { Memory.DEFAULT_GROUP }, scan = scan))
                onDismiss()
            }) { Text(tr("Speichern")) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmDelete = true }) { Text(tr("Löschen"), color = Bad) }
                TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) }
            }
        },
    )
    if (confirmDelete) {
        ConfirmDeleteDialog(tr("Kanal löschen?"), m.name, onConfirm = { Radio.deleteMemory(m); onDismiss() }, onDismiss = { confirmDelete = false })
    }
}

/** Shared input fields of the save and edit dialogs. */
@Composable
private fun MemoryFields(
    name: String, onName: (String) -> Unit,
    group: String, onGroup: (String) -> Unit,
    scan: Boolean, onScan: (Boolean) -> Unit,
) {
    // scrolls: with the keyboard open (or a phone held sideways) the dialog is lower than its fields
    Column(Modifier.verticalScroll(rememberScrollState())) {
        OutlinedTextField(value = name, onValueChange = onName, label = { Text(tr("Name")) }, singleLine = true)
        OutlinedTextField(
            // the built-in groups are stored in German and shown (and typed) in the app language
            value = Memory.groupLabel(group),
            onValueChange = { onGroup(Memory.groupOfLabel(it)) },
            label = { Text(tr("Gruppe")) },
            singleLine = true,
            modifier = Modifier.padding(top = 8.dp),
        )
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Radio.memoryGroups.forEach { g ->
                FilterChip(selected = g == group, onClick = { onGroup(g) }, label = { Text(Memory.groupLabel(g), fontSize = Type.Caption, maxLines = 1, softWrap = false) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Text(tr("Beim Scannen dabei"), modifier = Modifier.weight(1f))
            Switch(checked = scan, modifier = Modifier.padding(start = 12.dp), onCheckedChange = onScan)
        }
    }
}

/** Writes the memory channels to a JSON file (off the main thread) and opens the share sheet. */
private suspend fun exportMemories(ctx: Context) {
    val f = withContext(Dispatchers.IO) { writeMemoriesExport(ctx.cacheDir, Radio.exportMemories()) }
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/json")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, tr("Pocket Spectra Speicherkanäle"))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, tr("Kanäle exportieren")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** The export file with [json] in the "exports" folder of [cacheDir] (shared through the FileProvider). */
internal fun writeMemoriesExport(cacheDir: File, json: String): File {
    val dir = File(cacheDir, "exports").apply { mkdirs() }
    return File(dir, "pocketspectra-kanaele.json").apply { writeText(json) }
}

private const val IMPORT_MAX = 1 shl 20

/** Up to [max] bytes (InputStream.readNBytes needs Android 13). */
internal fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size())); if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

