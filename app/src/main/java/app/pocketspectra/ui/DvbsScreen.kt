// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.tr
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatMhz
import app.pocketspectra.sdr.DvbsPhase
import app.pocketspectra.sdr.DvbsSettings
import app.pocketspectra.sdr.DvbsStats
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.MIN_FREQ_HZ
import app.pocketspectra.sdr.Radio
import kotlin.math.max

/**
 * Digital television of radio amateurs over DVB-S and DVB-S2: the wideband transponder of QO-100 behind a
 * converter, and repeaters on 23 and 13 cm. Standard, modulation and code rate are found by the
 * receiver, the symbol rate too unless one is chosen.
 */
@Composable
fun DvbsScreen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.dvbsSettings.collectAsState()
    val st by Radio.dvbs.stats.collectAsState()
    Radio.device.collectAsState().value  // another stick: other limits
    val active = fn == Function.DVBS
    var ownRate by remember { mutableStateOf(false) }
    var ownLo by remember { mutableStateOf(false) }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.LiveTv,
                title = "DVB-S/S2",
                description = tr("Digitales Amateurfunk-Fernsehen über DVB-S und DVB-S2: der Breitbandtransponder von QO-100 und Relais auf 23 und 13 cm. Norm, Modulation und Coderate erkennt die App selbst."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startDvbs() },
                onStop = { Radio.stop() },
                status = if (active) dvbsStatusText(st) else null,
            ) {
                val rates = DvbsSettings.SYMBOL_RATES.let { if (s.symbolRate in it) it else it + s.symbolRate }
                Choice(tr("Symbolrate"), rates + OTHER, s.symbolRate, { if (it == OTHER) tr("andere …") else if (it == 0) tr("Automatisch") else rateText(it) }) {
                    if (it == OTHER) ownRate = true else Radio.setDvbs(s.copy(symbolRate = it))
                }
                val los = DvbsSettings.LO.let { if (s.loHz in it) it else it + s.loHz }
                Choice(tr("LNB-Oszillator"), los + OTHER.toLong(), s.loHz, { if (it == OTHER.toLong()) tr("andere …") else loText(it) }) {
                    if (it == OTHER.toLong()) ownLo = true else Radio.setDvbs(withLo(s, it))
                }
                Choice(tr("Suchbereich"), DvbsSettings.RANGES, s.rangeHz, { "± " + if (it >= 1_000_000) "${it / 1_000_000} MHz" else "${it / 1000} kHz" }) { Radio.setDvbs(s.copy(rangeHz = it)) }
                val out = s.ifHz > Radio.dvbsMaxIf || s.ifHz < MIN_FREQ_HZ
                Text(
                    when {
                        out -> tr("Der Stick müsste auf {0} empfangen, das kann er nicht. Stimmt der LNB-Oszillator?", formatMhz(s.ifHz, 3))
                        s.loHz > 0 -> tr("Der Stick empfängt auf {0}.", formatMhz(s.ifHz, 3))
                        else -> tr("Ohne LNB: Der Stick empfängt genau diese Frequenz.")
                    },
                    color = if (out) Warn else TextDim, fontSize = Type.Hint,
                )
            }
        }
        item {
            TsPlayerView(
                active,
                when {
                    !active -> tr("Das Bild erscheint hier.")
                    st.kind == 2 && st.locked -> tr("Das Signal trägt andere Daten, kein Fernsehen.")
                    st.locked -> tr("Warten auf ein Bild …")
                    else -> dvbsStatusText(st)
                },
            )
        }
        if (active && st.locked) item { TsInfoCard() }
        if (active) item { DvbsSignalCard(s, st) }
    }
    if (ownRate) NumberDialog(tr("Symbolrate"), "kS/s", if (s.symbolRate > 0) s.symbolRate / 1e3 else 333.0, DvbsSettings.MIN_RATE / 1e3..DvbsSettings.MAX_RATE / 1e3, { ownRate = false }) { Radio.setDvbs(s.copy(symbolRate = Math.round(it * 1e3).toInt())) }
    if (ownLo) NumberDialog(tr("LNB-Oszillator"), "MHz", if (s.loHz > 0) s.loHz / 1e6 else 9750.0, 0.0..DvbsSettings.MAX_HZ / 1e6, { ownLo = false }) { Radio.setDvbs(withLo(s, Math.round(it * 1e6))) }
}

private const val OTHER = -1

/** A choice with its label above it: beside the chips it would scroll away with them. */
@Composable
private fun <T> Choice(label: String, choices: List<T>, selected: T, name: (T) -> String, onPick: (T) -> Unit) {
    Column {
        Text(label, color = TextDim, fontSize = Type.Label)
        ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { c -> FilterChip(selected = c == selected, modifier = Modifier.keepVisible(c == selected), onClick = { onPick(c) }, label = { Text(name(c), maxLines = 1, softWrap = false) }) }
        }
    }
}

/** Another oscillator: the stick stays where it is, the frequency on the air follows. */
internal fun withLo(s: DvbsSettings, lo: Long): DvbsSettings = s.copy(loHz = lo, freq = lo + s.ifHz)

/** "333 kS/s", "1,5 MS/s" */
internal fun rateText(r: Int): String =
    if (r >= 1_000_000) String.format(I18n.locale, if (r % 1_000_000 == 0) "%.0f MS/s" else if (r % 100_000 == 0) "%.1f MS/s" else "%.3f MS/s", r / 1e6)
    else String.format(I18n.locale, if (r % 1000 == 0) "%.0f kS/s" else "%.2f kS/s", r / 1e3)

private fun loText(lo: Long): String = if (lo == 0L) tr("ohne") else String.format(I18n.locale, if (lo % 1_000_000 == 0L) "%.0f MHz" else "%.3f MHz", lo / 1e6)

internal fun dvbsStatusText(st: DvbsStats): String = when (st.phase) {
    DvbsPhase.SEARCH -> tr("Suche ein Signal …")
    DvbsPhase.FOUND -> tr("Signal mit {0}, noch nicht erkannt", rateText(st.symbolRate))
    DvbsPhase.LOCKED -> (if (st.standard == 1) "DVB-S" else "DVB-S2") + " · ${st.mode} · ${rateText(st.symbolRate)}"
}

@Composable
private fun DvbsSignalCard(s: DvbsSettings, st: DvbsStats) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(dvbsStatusText(st), fontSize = Type.Title)
                if (st.locked) {
                    fun db(v: Float, sign: Boolean = false) = String.format(I18n.locale, if (sign) "%+.1f dB" else "%.1f dB", v)
                    NetInfoRow("MER", db(st.merDb))
                    NetInfoRow(tr("Reserve"), db(st.marginDb, true))
                    if (st.standard == 2) NetInfoRow(tr("Rahmen"), listOfNotNull(if (st.shortFrames) tr("kurz") else tr("normal"), if (st.pilots) tr("mit Piloten") else null).joinToString(" · "))
                    if (st.rolloff > 0) NetInfoRow("Roll-off", String.format(I18n.locale, "%.2f", st.rolloff / 100f))
                    if (st.standard == 1) NetInfoRow(tr("Bitfehler vor der Korrektur"), String.format(I18n.locale, "%.1e", st.ber))
                    NetInfoRow(tr("Fehlerhafte Blöcke"), "${st.badFrames} / ${st.frames}")
                    if (st.bitrate > 0) NetInfoRow(tr("Datenrate"), bitrateText(st.bitrate))
                }
                if (st.phase != DvbsPhase.SEARCH) {
                    val off = (st.offsetHz - remember(s.symbolRate) { Radio.dvbsPlan(s).second }).let { if (s.mirrored) -it else it }
                    NetInfoRow(tr("Ablage"), String.format(I18n.locale, "%+.1f kHz", off / 1e3))
                }
                if (st.dropped > 0) Text(tr("Das Handy ist für diese Symbolrate zu langsam: Teile des Signals gehen verloren."), color = Warn, fontSize = Type.Hint)
            }
            Constellation()
        }
    }
}

/** The received symbols; four, eight or more tight clouds are a good signal. */
@Composable
private fun Constellation() {
    val p by Radio.dvbs.points.collectAsState()
    val what = tr("Konstellation")
    Canvas(Modifier.size(104.dp).clip(RoundedCornerShape(Corner.M)).background(CanvasBg).semantics { contentDescription = what }) {
        val c = Offset(size.width / 2, size.height / 2)
        val k = size.width / 3.4f
        drawLine(TextDim, Offset(0f, c.y), Offset(size.width, c.y), alpha = 0.3f)
        drawLine(TextDim, Offset(c.x, 0f), Offset(c.x, size.height), alpha = 0.3f)
        val r = max(1.5f, 1.1.dp.toPx())
        for (i in 0 until p.size / 2) {
            val x = p[2 * i]; val y = p[2 * i + 1]
            if (x * x + y * y < 2.8f) drawCircle(Accent, r, Offset(c.x + k * x, c.y - k * y), alpha = 0.6f)
        }
    }
}

/** A number typed in. */
@Composable
private fun NumberDialog(title: String, unit: String, start: Double, range: ClosedFloatingPointRange<Double>, onDismiss: () -> Unit, onOk: (Double) -> Unit) {
    var text by remember { mutableStateOf(String.format(I18n.locale, if (start % 1.0 == 0.0) "%.0f" else "%.3f", start)) }
    val v = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in range }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, label = { Text(unit) }, singleLine = true, isError = v == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)) },
        confirmButton = { TextButton(onClick = { v?.let(onOk); onDismiss() }, enabled = v != null) { Text(tr("Übernehmen")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

/** The stick's band with the frequencies on the air, the searched stretch or the signal marked. */
@Composable
fun DvbsSpectrum() {
    val active = Radio.function.collectAsState().value == Function.DVBS
    val s by Radio.dvbsSettings.collectAsState()
    val st by Radio.dvbs.stats.collectAsState()
    val dev = Radio.device.collectAsState().value
    val (rate, offset) = remember(s.symbolRate, dev) { Radio.dvbsPlan(s) }
    // a mirrored band is shown as the stick has it
    val shift = if (s.mirrored) 0L else s.loHz
    val centre = s.ifHz - offset
    val found = active && st.phase != DvbsPhase.SEARCH
    val (zoom, onZoom) = rememberPinchZoom(1f, "DVBS")
    SpectrumWaterfall(
        modifier = Modifier.fillMaxWidth().height(110.dp),
        active = active,
        centerHz = centre + shift,
        spanHz = rate,
        markerHz = if (found) centre + st.offsetHz + shift else s.ifHz + shift,
        markerWidthHz = if (found) (st.symbolRate * 1.2).toInt() else 2 * s.rangeHz,
        zoom = zoom,
        onZoom = onZoom,
        snapHz = 10_000,
        snapToSignal = false,
        snapFromHz = s.ifHz + shift,
        onTap = if (active) ({ hz -> Radio.setDvbs(s.copy(freq = if (s.mirrored) s.loHz - hz else hz)) }) else null,
        onDrag = if (active) ({ d -> Radio.dvbsSettings.value.let { Radio.setDvbs(it.copy(freq = it.freq + if (it.mirrored) -d else d)) } }) else null,
    )
}
