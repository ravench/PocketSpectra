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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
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
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.fax.FaxDecoder
import app.pocketspectra.sdr.FaxStations
import app.pocketspectra.sdr.FaxStatus
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.SstvImage
import kotlin.math.roundToInt

/** Weather fax sub-screen: stations, live chart with edge and slant correction, gallery. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FaxScreen() {
    val fn by Radio.function.collectAsState()
    val freq by Radio.faxFreq.collectAsState()
    val listen by Radio.faxListen.collectAsState()
    val live by Radio.fax.live.collectAsState()
    val status by Radio.fax.status.collectAsState()
    val level by Radio.fax.level.collectAsState()
    val phase by Radio.fax.phase.collectAsState()
    val slant by Radio.fax.slant.collectAsState()
    val adjustable by Radio.fax.adjustable.collectAsState()
    val images by Radio.fax.images.collectAsState()
    val active = fn == Function.FAX
    var keypad by rememberSaveable { mutableStateOf(false) }
    var show by remember { mutableStateOf<SstvImage?>(null) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Map,
                title = tr("Wetterfax"),
                description = tr("Wetterkarten per Funkfax (Kurzwelle, 120 Zeilen/min), z. B. DWD. Start mit Startton oder „Jetzt starten“."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startFax() },
                onStop = { Radio.stop() },
                status = if (active) statusText(status) else null,
                trailing = { ListenSwitch(listen) { Radio.setFaxListen(it) } },
            ) {
                FrequencyField(formatFreq(freq)) { keypad = true }
                Text(
                    tr("Empfang in USB auf {0} (1,9 kHz unter der Sendefrequenz)", formatFreq(FaxStations.dialHz(freq))),
                    color = TextDim,
                    fontSize = Type.Hint,
                )
                if (!hfCapable()) {
                    Text(tr("Unter 24 MHz nur mit V4 oder V3 mit Direct Sampling."), color = Warn, fontSize = Type.Hint)
                }
                FaxStations.ALL.forEach { st ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(st.name, color = TextDim, fontSize = Type.Label)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            st.freqs.forEach { f ->
                                FilterChip(
                                    selected = freq == f,
                                    onClick = { Radio.setFax(f) },
                                    label = { Text(formatFreq(f), maxLines = 1, softWrap = false) },
                                )
                            }
                        }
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
                    if (status.state == FaxDecoder.RECEIVING) {
                        OutlinedButton(onClick = { Radio.fax.stopNow() }) { Text(tr("Bild beenden"), maxLines = 1, softWrap = false) }
                    } else {
                        OutlinedButton(onClick = { Radio.fax.startNow() }) { Text(tr("Jetzt starten"), maxLines = 1, softWrap = false) }
                    }
                }
            }
        }
        live?.let { bmp ->
            item {
                Image(
                    bmp,
                    contentDescription = tr("Wetterfax"),
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(bmp.width.toFloat() / bmp.height)
                        .clip(RoundedCornerShape(Corner.M))
                        .background(Surface1),
                )
            }
            item {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Linker Rand"), color = TextDim, fontSize = Type.Label, modifier = Modifier.width(96.dp))
                        Slider(
                            value = phase.toFloat(),
                            onValueChange = { Radio.fax.setPhase(it.roundToInt()) },
                            onValueChangeFinished = { if (adjustable) Radio.fax.saveAdjusted() },
                            valueRange = -FaxDecoder.WIDTH / 2f..FaxDecoder.WIDTH / 2f,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Schräglage"), color = TextDim, fontSize = Type.Label, modifier = Modifier.width(96.dp))
                        Slider(
                            value = slant,
                            onValueChange = { Radio.setFaxSlant(it) },
                            onValueChangeFinished = { if (adjustable) Radio.fax.saveAdjusted() },
                            valueRange = -400f..400f,
                            modifier = Modifier.weight(1f),
                        )
                        Text("${slant.roundToInt()} ppm", color = TextDim, fontSize = Type.Caption, modifier = Modifier.width(64.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr("Rand und Schräglage gelten für dieses Bild; die Schräglage auch für die nächsten."),
                            color = TextDim,
                            fontSize = Type.Hint,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            Radio.fax.setPhase(0)
                            Radio.setFaxSlant(0f)
                            if (adjustable) Radio.fax.saveAdjusted()
                        }) { Text(tr("Zurücksetzen"), maxLines = 1, softWrap = false) }
                    }
                }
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
            Radio.setFax(it)
        }
    }
    show?.let { img ->
        PictureDialog(img, tr("Wetterfax teilen"), onDelete = { Radio.fax.delete(img); show = null }, onDismiss = { show = null })
    }
}

/** Status line: waiting, start tone heard, or the lines received so far. */
private fun statusText(s: FaxStatus): String = when (s.state) {
    FaxDecoder.PHASING -> tr("Startton erkannt, warte auf Bild …")
    FaxDecoder.RECEIVING -> tr("Bild: {0} Zeilen", s.lines) + (if (s.ioc == 288) " · IOC 288" else "") + (if (s.manual) tr(" · von Hand") else "")
    else -> tr("warte auf Startton …")
}
