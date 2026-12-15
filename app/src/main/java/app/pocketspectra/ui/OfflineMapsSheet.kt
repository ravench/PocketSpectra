// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.MAP_REGIONS
import app.pocketspectra.data.isOnline
import app.pocketspectra.sdr.Radio
import java.util.Locale
import kotlinx.coroutines.delay

/** Download / delete offline street maps per federal state or country. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineMapsSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val store = Radio.offlineMaps
    val installed by store.installed.collectAsState()
    val downloads by store.downloads.collectAsState()
    val sizes by store.sizes.collectAsState()
    var wifiOnly by remember { mutableStateOf(true) }
    var noSpace by remember { mutableStateOf<String?>(null) }
    val online = remember { isOnline(ctx) }
    LaunchedEffect(Unit) {
        store.loadSizes()
        while (true) {
            // DownloadManager query and folder scan: not on the main thread
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.refresh() }
            delay(1000)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Surface1) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(tr("Offline-Karten"), fontSize = Type.Sheet, fontWeight = FontWeight.Bold)
            Text(
                tr("Straßenkarten für offline (Mapsforge, © OpenStreetMap). Einmal laden. Belegt: {0}.", formatSize(installed.sumOf { it.length() })),
                color = TextDim,
                fontSize = Type.Caption,
            )
            noSpace?.let { Text(tr("Zu wenig freier Speicher für die Karte {0}.", it), color = Bad, fontSize = Type.Caption) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                Text(tr("Nur über WLAN laden"), modifier = Modifier.weight(1f))
                Switch(checked = wifiOnly, onCheckedChange = { wifiOnly = it })
            }
            if (!online) Text(tr("Keine Internetverbindung – Downloads starten, sobald eine besteht."), color = Warn, fontSize = Type.Caption)
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            var lastGroup = ""
            items(MAP_REGIONS, key = { it.id }) { r ->
                if (r.group != lastGroup) {
                    lastGroup = r.group
                }
                val dl = downloads[r.id]
                val have = installed.any { it.name == "${r.id}.map" }
                Surface(color = if (have) Selected else Surface2, border = selectedBorder(have), shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    r.group + " · " + when {
                                        have -> tr("installiert, {0}", formatSize(installed.first { it.name == "${r.id}.map" }.length()))
                                        dl?.failed == true -> tr("Download fehlgeschlagen")
                                        dl != null -> tr("lädt {0} von {1}", formatSize(dl.done), if (dl.total > 0) formatSize(dl.total) else "?")
                                        sizes[r.id] != null -> formatSize(sizes[r.id]!!)
                                        else -> tr("Größe unbekannt")
                                    },
                                    color = if (dl?.failed == true) Bad else TextDim,
                                    fontSize = Type.Caption,
                                )
                            }
                            when {
                                have -> TextButton(onClick = { store.delete(r) }) { Text(tr("Löschen"), color = Bad) }
                                dl != null && !dl.failed -> TextButton(onClick = { store.cancel(r) }) { Text(tr("Abbrechen")) }
                                else -> TextButton(onClick = {
                                    if (!store.download(r, wifiOnly)) noSpace = r.name
                                }) { Text(tr("Laden")) }
                            }
                        }
                        if (dl != null && !dl.failed && dl.total > 0) {
                            LinearProgressIndicator(
                                progress = { dl.done.toFloat() / dl.total },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                color = Accent,
                                trackColor = Surface1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** File size as "12,3 MB". */
private fun formatSize(b: Long): String = when {
    b >= 1L shl 30 -> String.format(app.pocketspectra.i18n.I18n.locale, "%.1f GB", b / 1073741824.0)
    b >= 1L shl 20 -> String.format(app.pocketspectra.i18n.I18n.locale, "%.0f MB", b / 1048576.0)
    else -> String.format(app.pocketspectra.i18n.I18n.locale, "%.0f KB", b / 1024.0)
}
