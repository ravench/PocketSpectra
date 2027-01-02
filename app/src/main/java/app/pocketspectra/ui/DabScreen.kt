// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio

/** DAB+ tab: channel scan, station list with favourites and search, now-playing card with text and slideshow. */
@Composable
fun DabScreen() {
    val s by Radio.dab.collectAsState()
    val fn by Radio.function.collectAsState()
    val active = fn == Function.DAB
    var query by rememberSaveable { mutableStateOf("") }

    val cols = listColumns()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s.scanning) {
            item {
                Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(tr("Sendersuchlauf …"), fontSize = Type.Large, fontWeight = FontWeight.SemiBold)
                        Text(
                            trCount(s.scanFound, N("Kanal {0} · {1} Sender gefunden||Einzahl"), N("Kanal {0} · {1} Sender gefunden"), s.scanChannel, s.scanFound),
                            color = TextDim,
                            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                        )
                        LinearProgressIndicator(progress = { s.scanProgress }, modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = { Radio.stop() }, modifier = Modifier.padding(top = 8.dp)) { Text(tr("Abbrechen")) }
                    }
                }
            }
        }

        s.current?.let { cur ->
            if (active && !s.scanning) item { NowPlaying() }
        }

        if (s.status.isNotEmpty() && !s.scanning) {
            item { Text(s.status, color = Warn, fontSize = Type.Body) }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                SectionTitle(tr("Sender ({0})", s.stations.size), Modifier.weight(1f))
                if (!s.scanning) {
                    OutlinedButton(onClick = { Radio.dabScan() }) {
                        Icon(Icons.Default.Search, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Suchlauf"))
                    }
                }
            }
        }

        if (s.stations.isEmpty() && !s.scanning) {
            item {
                Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Radio, null, Modifier.size(48.dp), tint = Accent)
                        Text(
                            tr("Noch keine DAB+-Sender gespeichert"),
                            fontSize = Type.Title,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        Text(
                            tr("Prüft 5A–13F in 1–2 Minuten und ergänzt die Senderliste. Beste Antenne: ca. 200 MHz (Band III)."),
                            color = TextDim,
                            fontSize = Type.Label,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                        Button(onClick = { Radio.dabScan() }) { Text(tr("Suchlauf starten")) }
                    }
                }
            }
        }

        if (s.stations.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(tr("Sender suchen")) },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, tr("Suche löschen")) } },
                )
            }
        }
        val q = query.trim().lowercase()
        val shown = if (q.isEmpty()) s.stations else s.stations.filter {
            it.label.lowercase().contains(q) || it.ensemble.lowercase().contains(q) || it.channel.lowercase() == q
        }
        val favs = shown.filter { it.sid in s.favorites }
        if (favs.isNotEmpty()) {
            item { SectionTitle(tr("Favoriten")) }
            cards(cols, favs, key = { "fav-${it.sid}" }) { st -> StationRow(st, active && s.current?.sid == st.sid, true, !s.scanning) }
            item { SectionTitle(tr("Alle Sender")) }
        }
        cards(cols, shown, key = { "${it.sid}-${it.channel}" }) { st ->
            StationRow(st, active && s.current?.sid == st.sid, st.sid in s.favorites, !s.scanning)
        }
        if (q.isNotEmpty() && shown.isEmpty()) {
            item { Text(tr("Kein Sender gefunden für „{0}“", query), color = TextDim, fontSize = Type.Body) }
        }
    }
}

/** One station in the list; tap plays it, the star marks it as favourite. */
@Composable
private fun StationRow(st: app.pocketspectra.data.DabStation, playing: Boolean, fav: Boolean, enabled: Boolean) {
    Surface(
        selected = playing,  // announced, not only drawn
        onClick = { Radio.dabPlay(st) },
        enabled = enabled,
        color = if (playing) Selected else Surface1, border = selectedBorder(playing),
        shape = RoundedCornerShape(Corner.M),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(Surface2), contentAlignment = Alignment.Center) {
                Text(st.label.take(1).uppercase(), fontWeight = FontWeight.Bold, color = Accent)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(st.label, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(st.ensemble, tr("Kanal {0}", st.channel)).filter { it.isNotBlank() }.joinToString(" · "),
                    color = TextDim, fontSize = Type.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Badge(if (st.plus) "DAB+" else "DAB", if (st.plus) Accent else TextDim)
            IconButton(onClick = { Radio.toggleDabFavorite(st.sid) }) {
                Icon(
                    if (fav) Icons.Default.Star else Icons.Default.StarBorder,
                    if (fav) tr("Aus Favoriten entfernen") else tr("Zu Favoriten"),
                    tint = if (fav) Warn else TextDim,
                )
            }
        }
    }
}

/** Card for the playing station: name, ensemble, signal quality, radio text (DLS) and slideshow picture. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun NowPlaying() {
    val autoGain by Radio.autoGainDb.collectAsState()
    val s by Radio.dab.collectAsState()
    val cur = s.current ?: return
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            // the slideshow picture only when the station sends one (an empty box took half the
            // screen and named the station a second time); 320x240 at most, so in landscape or on a
            // tablet it does not push the controls off the screen
            s.slide?.let { slide ->
                Box(
                    Modifier.align(Alignment.CenterHorizontally).padding(bottom = 12.dp).widthIn(max = 320.dp).fillMaxWidth().aspectRatio(4f / 3f)
                        .clip(RoundedCornerShape(Corner.M)).background(Surface2),
                    contentAlignment = Alignment.Center,
                ) { Image(slide, tr("Slideshow"), Modifier.fillMaxWidth(), contentScale = ContentScale.Fit) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(cur.label, fontSize = Type.Heading, fontWeight = FontWeight.Bold)
                    Text(
                        listOf(s.ensemble.ifBlank { cur.ensemble }, tr("Kanal {0}", cur.channel)).filter { it.isNotBlank() }.joinToString(" · "),
                        color = TextDim,
                        fontSize = Type.Label,
                    )
                }
                RecordButton(true)
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(onClick = { Radio.stop() }) {
                    Icon(Icons.Default.Stop, null)
                    Spacer(Modifier.width(4.dp))
                    Text(tr("Stopp"))
                }
            }
            if (s.dls.isNotBlank()) {
                Text(s.dls, fontSize = Type.Lead, modifier = Modifier.padding(top = 10.dp))
            }
            // wraps instead of cutting the audio format off
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(Modifier.align(Alignment.CenterVertically).size(10.dp).clip(CircleShape).background(if (s.sync) Good else Bad))
                Text(if (s.sync) tr("Synchron") else tr("Kein Sync"), color = TextDim, fontSize = Type.Caption)
                Text("SNR ${s.snr.toInt()} dB", color = TextDim, fontSize = Type.Caption)
                val stick by Radio.gainStick.collectAsState()
                if (stick) Text(tr("Gain auto (Stick)"), color = TextDim, fontSize = Type.Caption)
                else autoGain?.let { Text(tr("Gain auto {0} dB", Math.round(it)), color = TextDim, fontSize = Type.Caption) }
                if (s.audioMode.isNotBlank()) {
                    Text(s.audioMode, color = TextDim, fontSize = Type.Caption)
                }
            }
            if (s.status.isNotEmpty()) Spacer(Modifier.height(4.dp))
        }
    }
}
