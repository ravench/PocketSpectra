// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.Dvbt2Settings
import app.pocketspectra.sdr.Dvbt2Stats
import app.pocketspectra.sdr.DvbtSettings
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio

/**
 * Digital terrestrial television of the second generation (DVB-T2 and T2-Lite). The receiver finds
 * everything but the channel's width; a signal may carry several streams (PLPs), one is received.
 */
@Composable
fun Dvbt2Screen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.dvbt2Settings.collectAsState()
    val st by Radio.dvbt2.stats.collectAsState()
    Radio.device.collectAsState().value  // another stick: other limits
    val active = fn == Function.DVBT2
    val possible = Radio.dvbt2Possible(s) != false

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.LiveTv,
                title = "DVB-T2",
                description = tr("Digitales Antennenfernsehen über DVB-T2, wie es die Fernsehsender heute meist nutzen, und T2-Lite. Die App erkennt alles außer der Kanalbreite selbst. Breite Kanäle fordern das Handy stark."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startDvbt2() },
                onStop = { Radio.stop() },
                status = if (active) dvbt2StatusText(st) else null,
            ) {
                ChipRow(tr("Kanalbreite"), Dvbt2Settings.WIDTHS, s.widthHz, { t2WidthText(it) }) { Radio.setDvbt2(s.copy(widthHz = it)) }
                if (s.widthHz == 8_000_000) ChipRow(tr("UHF-Kanal"), (21..48).toList(), s.channel ?: 0, { "$it" }) { Radio.setDvbt2(s.copy(freq = DvbtSettings.channelHz(it))) }
                if (active && st.choices.size > 1) ChipRow(tr("Datenstrom (PLP)"), st.choices.map { it.id }, if (s.plp >= 0) s.plp else st.plp, { id -> "$id · ${st.plps.first { it.id == id }.mode}" }) { Radio.setDvbt2(s.copy(plp = it)) }
                Text(
                    if (possible) tr("Frequenz: Mitte des Kanals.") else tr("Kanäle über 2 MHz Breite und Frequenzen über 1766 MHz brauchen einen HackRF One oder rad1o."),
                    color = if (possible) TextDim else Warn, fontSize = Type.Hint,
                )
            }
        }
        item { TsPlayerView(active, if (!active) tr("Das Bild erscheint hier.") else if (st.locked) tr("Warten auf ein Bild …") else dvbt2StatusText(st)) }
        if (active && st.locked) item { TsInfoCard() }
        if (active) item { Dvbt2SignalCard(st) }
    }
}

/** "8 MHz", "1.7 MHz" */
internal fun t2WidthText(hz: Int): String = if (hz % 1_000_000 == 0) widthText(hz) else String.format(I18n.locale, "%.1f MHz", hz / 1e6)

internal fun dvbt2StatusText(st: Dvbt2Stats): String = when (st.stage) {
    0 -> tr("Suche ein Signal …")
    1 -> if (st.miso) tr("DVB-T2-Signal mit zwei Sendeantennen (MISO): das empfängt die App nicht.") else tr("DVB-T2-Signal gefunden, Kennung noch nicht gelesen")
    2 -> "${st.name} · ${st.mode} · " + tr("zu schwach oder gestört")
    else -> "${st.name} · ${st.mode} · ${st.fft / 1024}K"
}

@Composable
private fun Dvbt2SignalCard(st: Dvbt2Stats) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(dvbt2StatusText(st), fontSize = Type.Title)
            if (st.stage >= 2) {
                NetInfoRow("SNR", String.format(I18n.locale, "%.1f dB", st.snrDb))
                NetInfoRow(tr("Schutzabstand"), st.guard)
                NetInfoRow(tr("Pilotmuster"), "PP${st.pilots}")
                if (st.echoUs >= 1f) NetInfoRow(tr("Echos bis"), String.format(I18n.locale, "%.0f µs", st.echoUs))
                if (st.blocks > 0) NetInfoRow(tr("Fehlerhafte Blöcke"), "${st.bad} / ${st.blocks}")
                if (st.bitrate > 0) NetInfoRow(tr("Datenrate"), String.format(I18n.locale, "%.1f Mbit/s", st.bitrate / 1e6))
                NetInfoRow(tr("Ablage"), String.format(I18n.locale, "%+.1f kHz", st.offsetHz / 1e3))
                if (st.network > 0 || st.cell > 0) NetInfoRow(tr("Sender-Kennung"), "${st.network} / ${st.cell}")
            }
            if (st.dropped > 0) Text(tr("Das Handy ist für diesen Kanal zu langsam: Teile des Signals gehen verloren."), color = Warn, fontSize = Type.Hint)
        }
    }
}

/** The stick's band with the channel marked. */
@Composable
fun Dvbt2Spectrum() {
    val active = Radio.function.collectAsState().value == Function.DVBT2
    val s by Radio.dvbt2Settings.collectAsState()
    val (zoom, onZoom) = rememberPinchZoom(1f, "DVBT2")
    SpectrumWaterfall(
        modifier = Modifier.fillMaxWidth().height(110.dp),
        active = active,
        centerHz = s.freq,
        spanHz = s.inputRate,
        markerHz = s.freq,
        markerWidthHz = s.widthHz,
        zoom = zoom,
        onZoom = onZoom,
        snapHz = 10_000,
        snapToSignal = false,
        snapFromHz = s.freq,
        onTap = if (active) ({ hz -> Radio.setDvbt2(s.copy(freq = hz)) }) else null,
        onDrag = if (active) ({ d -> Radio.dvbt2Settings.value.let { Radio.setDvbt2(it.copy(freq = it.freq + d)) } }) else null,
    )
}
