// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.tr
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.TsInfo
import app.pocketspectra.sdr.TsService

/**
 * The picture of the transport stream the engine plays (Radio.ts), for every television receiver; a
 * tap fills the screen with it and back. [waiting]: what stands there before a picture comes.
 */
@Composable
fun TsPlayerView(active: Boolean, waiting: String, modifier: Modifier = Modifier) {
    val info by Radio.ts.info.collectAsState()
    var full by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(active) {
        ScreenAwake.apply?.invoke(active)
        onDispose { ScreenAwake.apply?.invoke(false) }
    }
    TsPicture(active, info, waiting, modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.M)), drawn = !full) { full = true }
    if (full) FullScreenDialog({ full = false }) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            TsPicture(active, info, waiting, Modifier, drawn = true) { full = false }
            IconButton(onClick = { full = false }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) { Icon(Icons.Default.Close, tr("Schließen"), tint = Color.White) }
        }
    }
}

/** What to say in place of a picture; null: there is one, or it is on its way. */
@Composable
internal fun tsProblem(i: TsInfo): String? {
    val failed by TsVideo.error.collectAsState()
    return when {
        i.current?.scrambled == true -> tr("Verschlüsselt: Dieses Programm lässt sich nicht zeigen.")
        i.video == "" && i.audio != "" -> tr("Nur Ton")
        i.video != "" && !i.softVideo && i.video != "H.264" && i.video != "H.265" -> tr("Für {0} gibt es keinen Decoder.", i.video)
        i.video != "" && !i.softVideo && !TsVideo.PLATFORM -> tr("{0}: Die Linux-Ausgabe zeigt hier kein Bild.", i.video)
        failed != null -> tr("Das Handy kann dieses Bild nicht dekodieren ({0}).", failed ?: "")
        else -> null
    }
}

@Composable
private fun TsPicture(active: Boolean, info: TsInfo, waiting: String, modifier: Modifier, drawn: Boolean, onTap: () -> Unit) {
    val what = tr("Fernsehbild")
    Box(modifier.aspectRatio(info.aspect).background(Color.Black).clickable(onClick = onTap).semantics { contentDescription = what }, contentAlignment = Alignment.Center) {
        val problem = tsProblem(info)
        if (drawn && info.softVideo) {
            val pic by Radio.ts.picture.collectAsState()
            pic?.let { p -> Canvas(Modifier.fillMaxSize()) { drawImage(p, IntOffset.Zero, IntSize(p.width, p.height), IntOffset.Zero, IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Low) } }
        } else if (drawn && active && info.width > 0 && problem == null) TsVideoSurface(Modifier.fillMaxSize())
        val text = problem ?: if (info.width == 0) waiting else null
        if (text != null) Text(text, color = Color(0xFF9AA4AF), fontSize = Type.Caption, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
    }
}

/** Programme, picture and sound; with several programmes a choice of them. */
@Composable
fun TsInfoCard() {
    val i by Radio.ts.info.collectAsState()
    if (i.packets == 0L) return
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val s = i.current
            Text(s?.let(::serviceTitle) ?: tr("Kein Programm im Datenstrom"), fontSize = Type.Title)
            if (i.services.size > 1) ChipRow(tr("Programm"), i.services, s, { it?.let { p -> serviceTitle(p) + if (p.scrambled) " · " + tr("verschlüsselt") else "" } ?: "" }) { it?.let { p -> Radio.ts.select(p.id) } }
            if (s != null && s.provider.isNotBlank()) NetInfoRow(tr("Anbieter"), s.provider)
            if (i.network.isNotBlank()) NetInfoRow(tr("Netz"), i.network)
            NetInfoRow(tr("Bild"), listOfNotNull(i.video.ifEmpty { tr("keins") }, if (i.width > 0) "${i.width} × ${i.height}" else null, if (i.fps > 0) String.format(I18n.locale, "%.0f/s", i.fps) else null).joinToString(" · "))
            NetInfoRow(tr("Ton"), listOfNotNull(i.audio.ifEmpty { tr("keiner") }, if (i.audioRate > 0) String.format(I18n.locale, "%.1f kHz", i.audioRate / 1e3) else null, if (i.audio in NO_SOUND) tr("ohne Decoder") else null).joinToString(" · "))
            if (i.bitrate > 0) NetInfoRow(tr("Datenrate"), bitrateText(i.bitrate))
            if (i.gaps > 0) NetInfoRow(tr("Lücken"), i.gaps.toString())
        }
    }
}

private val NO_SOUND = setOf("AC-3", "E-AC-3", "Opus", "DTS")

internal fun serviceTitle(s: TsService): String = s.name.ifBlank { tr("Programm {0}", s.id) }

internal fun bitrateText(b: Int): String = if (b >= 1_000_000) String.format(I18n.locale, "%.2f Mbit/s", b / 1e6) else String.format(I18n.locale, "%.0f kbit/s", b / 1e3)
