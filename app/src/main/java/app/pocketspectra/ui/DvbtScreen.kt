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
import app.pocketspectra.sdr.DvbtSettings
import app.pocketspectra.sdr.DvbtStats
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio

/**
 * Digital terrestrial television (DVB-T): stations where they still send it, and the narrow signals of
 * radio amateurs. The receiver finds everything but the channel's width.
 */
@Composable
fun DvbtScreen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.dvbtSettings.collectAsState()
    val st by Radio.dvbt.stats.collectAsState()
    Radio.device.collectAsState().value  // another stick: other limits
    val active = fn == Function.DVBT
    val possible = Radio.dvbtPossible(s) != false

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.LiveTv,
                title = "DVB-T",
                description = tr("Digitales Antennenfernsehen über DVB-T: Fernsehsender, wo es sie noch gibt, und schmale Aussendungen von Funkamateuren. Modulation, Coderate und Schutzabstand erkennt die App selbst."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startDvbt() },
                onStop = { Radio.stop() },
                status = if (active) dvbtStatusText(st) else null,
            ) {
                ChipRow(tr("Kanalbreite"), DvbtSettings.WIDTHS, s.widthHz, { widthText(it) }) { Radio.setDvbt(s.copy(widthHz = it)) }
                if (s.widthHz == 8_000_000) ChipRow(tr("UHF-Kanal"), (21..48).toList(), s.channel ?: 0, { "$it" }) { Radio.setDvbt(s.copy(freq = DvbtSettings.channelHz(it))) }
                if (s.low || active && st.hierarchy > 0) ChipRow(tr("Programmstrom"), listOf(false, true), s.low, { if (it) tr("zweiter, empfindlicher") else tr("erster, robuster") }) { Radio.setDvbt(s.copy(low = it)) }
                Text(
                    if (possible) tr("Frequenz: Mitte des Kanals.") else tr("Kanäle über 2 MHz Breite und Frequenzen über 1766 MHz brauchen einen HackRF One oder rad1o."),
                    color = if (possible) TextDim else Warn, fontSize = Type.Hint,
                )
            }
        }
        item { TsPlayerView(active, if (!active) tr("Das Bild erscheint hier.") else if (st.locked) tr("Warten auf ein Bild …") else dvbtStatusText(st)) }
        if (active && st.locked) item { TsInfoCard() }
        if (active) item { DvbtSignalCard(st) }
    }
}

/** "8 MHz", "333 kHz" */
internal fun widthText(hz: Int): String = if (hz >= 1_000_000) "${hz / 1_000_000} MHz" else "${hz / 1000} kHz"

internal fun dvbtStatusText(st: DvbtStats): String = when (st.stage) {
    0 -> tr("Suche ein Signal …")
    1 -> tr("DVB-T-Signal gefunden, Kennung noch nicht gelesen")
    2 -> "DVB-T · ${st.mode} · " + tr("zu schwach oder gestört")
    else -> "DVB-T · ${st.mode} · ${st.fft / 1024}K"
}

@Composable
private fun DvbtSignalCard(st: DvbtStats) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(dvbtStatusText(st), fontSize = Type.Title)
            if (st.stage >= 1) {
                NetInfoRow("SNR", String.format(I18n.locale, "%.1f dB", st.snrDb))
                NetInfoRow(tr("Schutzabstand"), "1/${st.guard}")
                if (st.echoUs >= 1f) NetInfoRow(tr("Echos bis"), String.format(I18n.locale, "%.0f µs", st.echoUs))
                if (st.packets > 0) NetInfoRow(tr("Fehlerhafte Pakete"), "${st.bad} / ${st.packets}")
                NetInfoRow(tr("Ablage"), String.format(I18n.locale, "%+.1f kHz", st.offsetHz / 1e3))
                if (st.cell > 0) NetInfoRow(tr("Sender-Kennung"), "${st.cell}")
            }
            if (st.dropped > 0) Text(tr("Das Handy ist für diesen Kanal zu langsam: Teile des Signals gehen verloren."), color = Warn, fontSize = Type.Hint)
        }
    }
}

/** The stick's band with the channel marked. */
@Composable
fun DvbtSpectrum() {
    val active = Radio.function.collectAsState().value == Function.DVBT
    val s by Radio.dvbtSettings.collectAsState()
    val (zoom, onZoom) = rememberPinchZoom(1f, "DVBT")
    SpectrumWaterfall(
        modifier = Modifier.fillMaxWidth().height(110.dp),
        active = active,
        centerHz = s.freq - s.offset,
        spanHz = s.inputRate,
        markerHz = s.freq,
        markerWidthHz = s.widthHz,
        zoom = zoom,
        onZoom = onZoom,
        snapHz = 10_000,
        snapToSignal = false,
        snapFromHz = s.freq,
        onTap = if (active) ({ hz -> Radio.setDvbt(s.copy(freq = hz)) }) else null,
        onDrag = if (active) ({ d -> Radio.dvbtSettings.value.let { Radio.setDvbt(it.copy(freq = it.freq + d)) } }) else null,
    )
}
