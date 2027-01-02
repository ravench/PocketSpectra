// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import app.pocketspectra.data.countOf

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.ISM_BANDS
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.IsmDevice
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.SignalCapture
import java.util.Locale
import kotlinx.coroutines.delay

/** 433 MHz tab: band choice, devices (rtl_433 decoders) or signal analysis of unknown transmitters. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IsmScreen() {
    val inFrame = LocalDigitalFrame.current  // the digital frame shows frequency and spectrum
    val fn by Radio.function.collectAsState()
    val freq by Radio.ismFreq.collectAsState()
    val analyze by Radio.ismAnalyze.collectAsState()
    val devices by Radio.rtl433.devices.collectAsState()
    val captures by Radio.rtl433.captures.collectAsState()
    val messages by Radio.rtl433.messages.collectAsState()
    val packets by Radio.rtl433.packets.collectAsState()
    val error by Radio.rtl433.error.collectAsState()
    val active = fn == Function.ISM
    var detail by remember { mutableStateOf<SignalCapture?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { delay(1000); now = System.currentTimeMillis() }
    }

    val cols = listColumns()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = androidx.compose.material.icons.Icons.Default.Sensors,
                title = if (analyze) tr("Signalanalyse") else tr("Funksensoren"),
                description = if (analyze) tr("Zeigt Modulation, Pulse, Pegel und Versatz jedes Signals. Unbekanntes wird als Rohdaten gespeichert.")
                else tr("Erkennt über 250 Gerätetypen: Thermometer, Wetterstationen, Funkschalter, Reifendruck."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startIsm() },
                onStop = { Radio.stop() },
                status = if (!active) null else if (analyze) "${countOf(captures.size, tr("Signal"), tr("Signale"))}" else "${countOf(messages, tr("Telegramm"), tr("Telegramme"))}",
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !analyze, onClick = { Radio.setIsmAnalyze(false) }, label = { Text(tr("Geräte erkennen"), maxLines = 1, softWrap = false) })
                    FilterChip(selected = analyze, onClick = { Radio.setIsmAnalyze(true) }, label = { Text(tr("Signalanalyse"), maxLines = 1, softWrap = false) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ISM_BANDS.forEach { b ->
                        FilterChip(selected = freq == b.freq, onClick = { Radio.setIsmFreq(b.freq) }, label = { Text(b.label, maxLines = 1, softWrap = false) })
                    }
                }
            }
        }
        error?.let { item { Text(it, color = Bad) } }
        if (!inFrame) item { IsmSpectrum() }
        if (analyze) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    SectionTitle(tr("Signale ({0})", captures.size), Modifier.weight(1f))
                    if (captures.isNotEmpty()) TextButton(onClick = { Radio.rtl433.clearCaptures() }) { Text(tr("Löschen")) }
                }
            }
            if (captures.isEmpty()) {
                item {
                    Text(
                        if (active) tr("Warte auf Signale … Drücke z. B. eine Funkfernbedienung in der Nähe.")
                        else tr("Starte den Empfang, um Funksignale zu analysieren."),
                        color = TextDim,
                        fontSize = Type.Body,
                    )
                }
            }
            cards(cols, captures, key = { it.id }) { c -> CaptureCard(c) { detail = c } }
        } else {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    SectionTitle(tr("Geräte ({0})", devices.size), Modifier.weight(1f))
                    if (devices.isNotEmpty()) TextButton(onClick = { Radio.rtl433.clear() }) { Text(tr("Liste leeren")) }
                }
            }
            if (devices.isEmpty()) {
                item {
                    Text(
                        if (active) tr("Warte auf Funksignale … Viele Sensoren senden nur alle 30–60 Sekunden.")
                        else tr("Starte den Empfang, um Geräte in der Umgebung zu finden."),
                        color = TextDim,
                        fontSize = Type.Body,
                    )
                }
            }
            // packets arrive, but no decoder knows them: say so, the receiver itself works
            if (active && packets.received > packets.decoded) {
                item {
                    Column {
                        Text(
                            trCount(packets.received, N("{0} Funksignal, {1} von bekannten Geräten. Unbekannte zeigt die Signalanalyse."), N("{0} Funksignale, {1} von bekannten Geräten. Unbekannte zeigt die Signalanalyse."), packets.received, packets.decoded),
                            color = TextDim,
                            fontSize = Type.Caption,
                        )
                        TextButton(onClick = { Radio.setIsmAnalyze(true) }) { Text(tr("Signalanalyse")) }
                    }
                }
            }
            cards(cols, devices, key = { it.key }) { d -> DeviceCard(d, now) }
        }
    }
    detail?.let { CaptureDetailDialog(it) { detail = null } }
}

/** One sensor/remote: model, id, last values (temperature, humidity, battery, ...), expandable raw fields. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(d: IsmDevice, now: Long) {
    var expanded by rememberSaveable(d.key) { mutableStateOf(false) }
    val fresh = now - d.lastSeen < 3000
    Surface(
        onClick = { expanded = !expanded },
        color = if (fresh) Selected else Surface1, border = selectedBorder(fresh),
        shape = RoundedCornerShape(Corner.M),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(d.model.replace('-', ' '), fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
                    val ids = listOfNotNull(d.id?.let { "ID $it" }, d.channel?.let { tr("Kanal {0}", it) })
                    if (ids.isNotEmpty()) Text(ids.joinToString(" · "), color = TextDim, fontSize = Type.Caption)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(ago(now - d.lastSeen), color = TextDim, fontSize = Type.Caption)
                    Text("${d.count}×", color = TextDim, fontSize = Type.Caption)
                }
            }
            val values = mainValues(d.fields)
            if (values.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    values.forEach { (label, value) ->
                        Column {
                            Text(value, fontSize = Type.Large, fontWeight = FontWeight.SemiBold)
                            Text(label, color = TextDim, fontSize = Type.Hint)
                        }
                    }
                }
            }
            if (expanded) {
                Column(Modifier.padding(top = 10.dp)) {
                    d.fields.forEach { (k, v) ->
                        Row {
                            Text(k, color = TextDim, fontSize = Type.Caption, fontFamily = FontFamily.Monospace, modifier = Modifier.width(150.dp))
                            Text(v.toString(), fontSize = Type.Caption, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}

/** Number from a JSON value that may be a number or a string. */
private fun num(v: Any?): Double? = (v as? Number)?.toDouble() ?: v?.toString()?.toDoubleOrNull()

private fun fmt(v: Double, decimals: Int = 1) = String.format(app.pocketspectra.i18n.I18n.locale, "%.${decimals}f", v)

/** Picks the most interesting fields and formats them for humans. */
internal fun mainValues(f: Map<String, Any>): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    num(f["temperature_C"])?.let { out += tr("Temperatur") to "${fmt(it)} °C" }
    num(f["temperature_1_C"])?.let { out += tr("Temperatur 1") to "${fmt(it)} °C" }
    num(f["temperature_2_C"])?.let { out += tr("Temperatur 2") to "${fmt(it)} °C" }
    num(f["humidity"])?.let { out += tr("Luftfeuchte") to "${fmt(it, 0)} %" }
    num(f["pressure_hPa"])?.let { out += tr("Luftdruck") to "${fmt(it, 0)} hPa" }
    num(f["pressure_kPa"])?.let { out += tr("Druck") to "${fmt(it / 100.0, 2)} bar" }
    num(f["wind_avg_km_h"])?.let { out += tr("Wind") to "${fmt(it)} km/h" }
    num(f["wind_avg_m_s"])?.let { out += tr("Wind") to "${fmt(it * 3.6)} km/h" }
    num(f["wind_max_m_s"])?.let { out += tr("Böen") to "${fmt(it * 3.6)} km/h" }
    num(f["wind_dir_deg"])?.let { out += tr("Windrichtung") to "${fmt(it, 0)}°" }
    num(f["rain_mm"])?.let { out += tr("Regen") to "${fmt(it)} mm" }
    num(f["uv"])?.let { out += "UV" to fmt(it) }
    num(f["light_lux"])?.let { out += tr("Licht") to "${fmt(it, 0)} lx" }
    num(f["moisture"])?.let { out += tr("Bodenfeuchte") to "${fmt(it, 0)} %" }
    f["state"]?.let { out += tr("Zustand") to it.toString() }
    f["cmd"]?.let { out += tr("Befehl") to it.toString() }
    f["button"]?.let { out += tr("Taste") to it.toString() }
    f["event"]?.let { out += tr("Ereignis") to it.toString() }
    num(f["battery_ok"])?.let { out += tr("Batterie") to if (it >= 1.0) "OK" else if (it > 0) "${fmt(it * 100, 0)} %" else tr("Schwach") }
    num(f["rssi"])?.let { out += tr("Pegel") to "${fmt(it)} dB" }
    return out
}

/** "vor 12 s" / "vor 3 min" style age text. */
private fun ago(ms: Long): String {
    val s = ms / 1000
    return when {
        s < 5 -> tr("gerade eben")
        s < 60 -> tr("vor {0} s", s)
        s < 3600 -> tr("vor {0} min", s / 60)
        else -> tr("vor {0} h", s / 3600)
    }
}

/** 250 kHz around the sensor band. */
@Composable
fun IsmSpectrum() {
    val fn by Radio.function.collectAsState()
    val freq by Radio.ismFreq.collectAsState()
    val analyze by Radio.ismAnalyze.collectAsState()
    val (zoom, onZoom) = rememberPinchZoom(1f)  // only the view: the decoder keeps the whole band
    SpectrumWaterfall(
        modifier = Modifier.fillMaxWidth().height(if (analyze) 150.dp else 120.dp),
        active = fn == Function.ISM,
        centerHz = freq,
        spanHz = 250_000,
        markerHz = null,
        zoom = zoom,
        onZoom = onZoom,
    )
}
