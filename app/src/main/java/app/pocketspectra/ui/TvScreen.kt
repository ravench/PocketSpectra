// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tv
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.MAX_FREQ_HZ
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.SstvImage
import app.pocketspectra.sdr.TvColour
import app.pocketspectra.sdr.TvPicture
import app.pocketspectra.sdr.TvRunner
import app.pocketspectra.sdr.TvStats

/**
 * Analogue television: FM as radio amateurs send it (23, 13 and 6 cm, with a HackRF only: the
 * signal is wider than an RTL stick's band) and AM as terrestrial and cable television did. PAL and
 * NTSC colour, 625 and 525 lines, polarity and sound carrier are found by themselves.
 */
@Composable
fun TvScreen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.tvSettings.collectAsState()
    val st by Radio.tv.stats.collectAsState()
    Radio.device.collectAsState().value  // another stick: FM possible or not
    val wide = Radio.tvWide
    val active = fn == Function.TV
    val fm = s.fm && wide != false
    var full by rememberSaveable { mutableStateOf(false) }
    var kept by remember { mutableStateOf<SstvImage?>(null) }
    KeepScreenOn(active)

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.Tv,
                title = tr("Analog-TV"),
                description = tr("Bild und Ton von analogem Fernsehen: Amateurfunk-Fernsehen (ATV) in FM und Fernsehsender in AM. Zeilenzahl, PAL oder NTSC, Polarität und Tonträger erkennt die App selbst."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startTv() },
                onStop = { Radio.stop() },
                status = if (active) tvStatusText(st) else null,
            ) {
                ChipRow(tr("Modulation"), listOf(true, false), fm, { if (it) "FM (ATV)" else "AM" }) { Radio.setTv(s.copy(fm = it)) }
                if (fm) ChipRow(tr("Deemphase"), listOf(true, false), s.deemphasis, { if (it) "CCIR 405" else tr("aus") }) { Radio.setTv(s.copy(deemphasis = it)) }
                val hint = when {
                    wide == false && s.fm -> tr("FM braucht 16 MHz Bandbreite und damit einen HackRF One oder rad1o. Dieser Stick empfängt nur AM, ohne Farbe und Ton.")
                    wide == false && s.freq > MAX_FREQ_HZ -> tr("Diese Frequenz erreicht nur ein HackRF One oder rad1o.")
                    fm -> tr("Frequenz: Mitte des Signals.")
                    else -> tr("Frequenz: Bildträger.")
                }
                Text(hint, color = TextDim, fontSize = Type.Hint)
            }
        }
        item { TvPictureBox(active, Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.M))) { full = true } }
        if (active || st.pictures > 0) item {
            OutlinedButton(onClick = { kept = Radio.tv.keep(s.freq) }, enabled = st.pictures > 0, modifier = Modifier.fillMaxWidth()) { Text(tr("Bild speichern")) }
        }
        if (active) item { SignalCard(st) }
    }
    if (full) FullScreenDialog({ full = false }) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            TvPictureBox(active, Modifier) { full = false }
            IconButton(onClick = { full = false }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) { Icon(Icons.Default.Close, tr("Schließen"), tint = Color.White) }
        }
    }
    kept?.let { img -> PictureDialog(img, tr("Fernsehbild teilen"), onDelete = { img.file.delete(); kept = null }, onDismiss = { kept = null }) }
}

/** Status line: the standard, or how far the receiver has come. */
internal fun tvStatusText(st: TvStats): String = when {
    st.lines == 0 -> tr("Kein Fernsehsignal")
    !st.picture -> tr("Zeilen erkannt, noch kein Bild")
    else -> tr("{0} Zeilen", st.lines) + " · " + when (st.colour) { TvColour.PAL -> "PAL"; TvColour.NTSC -> "NTSC"; TvColour.NONE -> tr("ohne Farbe") }
}

/** The picture, always 4:3; a tap opens or closes the full screen. */
@Composable
private fun TvPictureBox(active: Boolean, modifier: Modifier, onTap: () -> Unit) {
    val p by Radio.tv.picture.collectAsState()
    val what = tr("Fernsehbild")
    Box(modifier.aspectRatio(4f / 3f).background(Color.Black).clickable(onClick = onTap).semantics { contentDescription = what }, contentAlignment = Alignment.Center) {
        val pic = p
        if (pic == null) Text(if (active) tr("Warten auf ein Bild …") else tr("Das Bild erscheint hier."), color = Color(0xFF9AA4AF), fontSize = Type.Caption)
        else androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) { drawTv(pic) }
    }
}

private fun DrawScope.drawTv(p: TvPicture) = drawImage(
    p.image, IntOffset.Zero, IntSize(TvRunner.WIDTH, p.height), IntOffset.Zero, IntSize(size.width.toInt(), size.height.toInt()),
    filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
)

@Composable
private fun SignalCard(st: TvStats) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (st.lines > 0) {
                NetInfoRow(tr("Norm"), tvStatusText(st))
                NetInfoRow(tr("Zeilensprung"), if (st.interlaced) tr("ja") else tr("nein"))
                NetInfoRow(tr("Polarität"), if (st.inverted) tr("umgekehrt") else tr("normal"))
                NetInfoRow(tr("Bild-SNR"), String.format(app.pocketspectra.i18n.I18n.locale, "%.0f dB", st.snrDb))
            } else Text(tr("Kein Fernsehsignal"), fontSize = Type.Title)
            NetInfoRow(tr("Tonträger"), if (st.soundHz > 0) String.format(app.pocketspectra.i18n.I18n.locale, "%.1f MHz", st.soundHz / 1e6) else tr("keiner"))
            if (!st.fm && st.lines > 0) NetInfoRow(tr("Ablage des Bildträgers"), String.format(app.pocketspectra.i18n.I18n.locale, "%+.1f kHz", st.offsetHz / 1e3))
        }
    }
}

/** The display stays on while a picture runs. */
@Composable
private fun KeepScreenOn(on: Boolean) {
    androidx.compose.runtime.DisposableEffect(on) {
        ScreenAwake.apply?.invoke(on)
        onDispose { ScreenAwake.apply?.invoke(false) }
    }
}

/** The stick's whole band; FM: the 14 MHz around the carrier marked, AM: the vision carrier. */
@Composable
fun TvSpectrum() {
    val active = Radio.function.collectAsState().value == Function.TV
    val s by Radio.tvSettings.collectAsState()
    val fm = s.fm && Radio.tvWide != false
    val span = if (Radio.tvWide == false) 2_400_000 else TvRunner.RATE_WIDE
    val (zoom, onZoom) = rememberPinchZoom(1f, "TV")
    SpectrumWaterfall(
        modifier = Modifier.fillMaxWidth().height(110.dp),
        active = active,
        centerHz = Radio.tvCentre(s),
        spanHz = span,
        markerHz = s.freq,
        markerWidthHz = if (fm) 14_000_000 else 200_000,
        zoom = zoom,
        onZoom = onZoom,
        snapHz = if (fm) 100_000 else 10_000,
        snapToSignal = !fm,
        snapFromHz = s.freq,
        onTap = if (active) ({ hz -> Radio.setTv(s.copy(freq = hz)) }) else null,
        onDrag = if (active) ({ d -> Radio.tvSettings.value.let { Radio.setTv(it.copy(freq = it.freq + d)) } }) else null,
    )
}
