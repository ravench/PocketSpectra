// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.pocketspectra.Diagnostics
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Engine
import app.pocketspectra.sdr.GainMode
import app.pocketspectra.sdr.Radio
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bottom sheet: stick connection (USB / rtl_tcp), gain, frequency correction, FM options, hardware (bias-T, direct sampling), stored data, help, "Über". */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(onIntro: () -> Unit = {}, onDismiss: () -> Unit) {
    var about by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val s by Radio.settings.collectAsState()
    val dev by Radio.device.collectAsState()
    val gains = (dev as? DeviceState.Connected)?.gains ?: emptyList()

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Surface1) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
        ) {
            Text(tr("Einstellungen"), fontSize = Type.Sheet, fontWeight = FontWeight.Bold)
            SectionTitle(tr("Verstärkung (Gain)"))
            SwitchRow(tr("Automatisch"), tr("Empfohlen für den Anfang"), s.gain == Engine.GAIN_AUTO) { auto ->
                Radio.updateSettings { it.copy(gain = if (auto) Engine.GAIN_AUTO else (gains.getOrNull(gains.size * 2 / 3) ?: 300)) }
            }
            if (s.gain == Engine.GAIN_AUTO) {
                // who regulates while "Automatisch" is on; a fixed value (switch off) overrides both
                Text(tr("Gain-Regelung"), modifier = Modifier.padding(top = 8.dp))
                // wraps with large fonts
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((mode, label) in listOf(GainMode.APP to tr("App"), GainMode.STICK to tr("Stick"))) {
                        FilterChip(
                            selected = s.gainMode == mode,
                            onClick = { Radio.updateSettings { it.copy(gainMode = mode) } },
                            label = { Text(label, maxLines = 1, softWrap = false) },
                        )
                    }
                }
                Text(
                    when (s.gainMode) {
                        GainMode.STICK -> tr("Der Tuner regelt seine Eingangsstufen selbst, schnell, wie bis Version 1.15.")
                        GainMode.APP -> tr("Die App regelt langsam, damit sie weder der Modulation eines AM-Senders folgt noch in Sprechpausen hochregelt.")
                    },
                    color = TextDim, fontSize = Type.Caption,
                )
                val agDb by Radio.autoGainDb.collectAsState()
                val agProfile by Radio.autoGainProfile.collectAsState()
                val stick by Radio.gainStick.collectAsState()
                val noAgc by Radio.stickAgcMissing.collectAsState()
                if (stick) {
                    Text(tr("Jetzt regelt der Stick selbst (Tuner-AGC)."), color = TextDim, fontSize = Type.Caption)
                } else if (noAgc) {
                    Text(tr("Dieser Tuner hat keine eigene Regelung: es regelt die App."), color = TextDim, fontSize = Type.Caption)
                }
                if (!stick) agDb?.let {
                    Text(
                        tr("Regelt die App selbst: {0} dB, Profil {1}", Math.round(it), app.pocketspectra.sdr.AutoGain.label(agProfile)),
                        color = TextDim, fontSize = Type.Caption,
                    )
                }
            }
            if (s.gain != Engine.GAIN_AUTO && gains.isNotEmpty()) {
                val idx = gains.indexOfFirst { it >= s.gain }.let { if (it < 0) gains.lastIndex else it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(
                        value = idx.toFloat(),
                        onValueChange = { v -> Radio.updateSettings { it.copy(gain = gains[v.roundToInt()]) } },
                        valueRange = 0f..gains.lastIndex.toFloat(),
                        steps = (gains.size - 2).coerceAtLeast(0),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        String.format(app.pocketspectra.i18n.I18n.locale, "%.1f dB", s.gain / 10.0),
                        modifier = Modifier.width(70.dp).padding(start = 8.dp),
                        color = TextDim,
                    )
                }
                Text(
                    tr("Zu viel Gain übersteuert (viele Geistersignale), zu wenig macht leise Sender unhörbar."),
                    color = TextDim,
                    fontSize = Type.Caption,
                )
            }

            SectionTitle(tr("Frequenzkorrektur"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { Radio.updateSettings { it.copy(ppm = it.ppm - 1) } }) {
                    Icon(Icons.Default.Remove, tr("weniger"))
                }
                Text("${s.ppm} ppm", fontSize = Type.Large, modifier = Modifier.padding(horizontal = 16.dp))
                FilledTonalIconButton(onClick = { Radio.updateSettings { it.copy(ppm = it.ppm + 1) } }) {
                    Icon(Icons.Default.Add, tr("mehr"))
                }
            }
            Text(
                tr("Wird pro Stick gespeichert. Sticks mit TCXO brauchen meist 0."),
                color = TextDim,
                fontSize = Type.Caption,
                modifier = Modifier.padding(top = 4.dp),
            )
            val cal by Radio.calibration.collectAsState()
            Spacer(Modifier.height(8.dp))
            SwitchRow(
                tr("Automatisch kalibrieren"),
                tr("Misst die Abweichung des Sticks nebenbei an UKW-Sendern mit RDS und an DAB+ und korrigiert sie"),
                cal.enabled,
            ) { Radio.setAutoCalibrate(it) }
            if (cal.enabled) {
                Text(
                    calibrationText(cal),
                    color = TextDim,
                    fontSize = Type.Caption,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            SectionTitle(tr("UKW"))
            SwitchRow(tr("Stereo"), tr("Stereo-Dekodierung bei gutem Empfang"), s.stereo) { v ->
                Radio.updateSettings { it.copy(stereo = v) }
            }
            Text(tr("Deemphasis"), modifier = Modifier.padding(top = 8.dp))
            Row {
                FilterChip(selected = !s.deemph75, onClick = { Radio.updateSettings { it.copy(deemph75 = false) } }, label = { Text(tr("50 µs (Europa)"), maxLines = 1, softWrap = false) })
                Spacer(Modifier.width(8.dp))
                FilterChip(selected = s.deemph75, onClick = { Radio.updateSettings { it.copy(deemph75 = true) } }, label = { Text(tr("75 µs (USA)"), maxLines = 1, softWrap = false) })
            }

            SectionTitle(tr("Störungen"))
            SwitchRow(
                tr("Tunerfilter eng stellen"),
                tr("Stellt das ZF-Filter im Tuner so eng wie die Funktion braucht und hält starke Nachbarsignale vom Wandler fern. Der Empfangskanal bleibt frei. Aus: volle Bandbreite."),
                s.tunerFilter,
            ) { v -> Radio.updateSettings { it.copy(tunerFilter = v) } }
            val tf by Radio.tunerFilter.collectAsState()
            tf?.let(::tunerFilterText)?.let { Text(it, color = TextDim, fontSize = Type.Caption) }
            SwitchRow(
                tr("Störlinien automatisch erkennen"),
                tr("Findet feste Linien ohne Sender (Quarz-Oberwellen, mitlaufende Linien), markiert sie und lässt den Scanner sie überspringen. Im gehörten Kanal nie entfernt (außer DAB+, AIS, ACARS außerhalb des Nutzsignals)."),
                s.spurFilter,
            ) { v -> Radio.updateSettings { it.copy(spurFilter = v) } }
            // shown with the switch off too: lines marked by hand are removed either way
            var spur by remember { mutableStateOf(spurNow()) }
            LaunchedEffect(Unit) {
                while (true) { spur = spurNow(); delay(1000) }
            }
            if (s.spurFilter || spur.second > 0) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        spurText(if (s.spurFilter) spur.first else null, spur.second),
                        color = TextDim,
                        fontSize = Type.Caption,
                        modifier = Modifier.weight(1f),
                    )
                    if (s.spurFilter && spur.first > 0) {
                        androidx.compose.material3.TextButton(onClick = { Radio.spurReset(); spur = spurNow() }) { Text(tr("Neu lernen")) }
                    }
                }
            }
            ManualSpurList()
            Text(tr("Von Hand markierte Linien werden überall entfernt, auch im gehörten Kanal – nur nicht auf dem Träger in AM/FM. Dicht neben starkem Träger hält der Filter sie manchmal nicht."), color = TextDim, fontSize = Type.Caption)

            FactoryCalSection()

            SectionTitle(tr("Hardware"))
            SwitchRow(
                tr("Bias-T (Antennenstrom)"),
                tr("Versorgt aktive Antennen/LNAs mit 4,5 V. Nur einschalten, wenn die Antenne das braucht!"),
                s.biasTee,
            ) { v -> Radio.updateSettings { it.copy(biasTee = v) } }
            SwitchRow(
                tr("Kurzwelle per Direct Sampling"),
                tr("Für RTL-SDR Blog V3 unter 24 MHz. Der V4 empfängt Kurzwelle ohne diese Option."),
                s.directSampling,
            ) { v -> Radio.updateSettings { it.copy(directSampling = v) } }

            StickSource(dev)
            (dev as? DeviceState.Connected)?.let {
                Text(it.shown, color = TextDim, fontSize = Type.Label, modifier = Modifier.padding(top = 4.dp))
            }

            SectionTitle(tr("Karten"))
            var tiles by rememberSaveable { mutableStateOf(Radio.prefs.tileServer) }
            val tilesOk = tiles.isEmpty() || app.pocketspectra.data.validTileServer(tiles)
            // the field appears on "Bearbeiten": a text field in the sheet would take the focus when it opens
            var editTiles by rememberSaveable { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Kachelserver"), fontSize = Type.Lead)
                    Text(Radio.prefs.tileServer.ifEmpty { "tile.openstreetmap.org" }.takeUnless { editTiles } ?: "", color = TextDim, fontSize = Type.Caption)
                }
                androidx.compose.material3.TextButton(onClick = { editTiles = !editTiles }) { Text(if (editTiles) tr("Schließen") else tr("Bearbeiten")) }
            }
            if (editTiles) {
                OutlinedTextField(
                    value = tiles,
                    onValueChange = { v -> tiles = v.trim(); if (v.isBlank() || app.pocketspectra.data.validTileServer(v.trim())) Radio.prefs.tileServer = v.trim() },
                    placeholder = { Text("https://tile.openstreetmap.org/{z}/{x}/{y}.png") },
                    singleLine = true,
                    isError = !tilesOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    tr("Kachelquelle für Karten (nur mit Internet). Leer: tile.openstreetmap.org. Eigene: https://…/{z}/{x}/{y}. Gilt ab dem nächsten Öffnen."),
                    color = if (tilesOk) TextDim else Bad,
                    fontSize = Type.Caption,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            SectionTitle(tr("Gespeicherte Daten"))
            var confirmDab by remember { mutableStateOf(false) }
            val dabCount = Radio.dab.collectAsState().value.stations.size
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(tr("DAB+-Senderliste"), fontSize = Type.Lead)
                    Text(tr("{0} Sender inkl. Favoriten. Ein neuer Suchlauf ergänzt die Liste nur.", dabCount), color = TextDim, fontSize = Type.Caption)
                }
                androidx.compose.material3.TextButton(onClick = { confirmDab = true }, enabled = dabCount > 0) {
                    Text(tr("Löschen"), color = if (dabCount > 0) Bad else TextDim)
                }
            }
            if (confirmDab) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmDab = false },
                    containerColor = Surface1,
                    title = { Text(tr("DAB+-Senderliste löschen?")) },
                    text = { Text(tr("Alle {0} gespeicherten Sender und Favoriten werden entfernt. Danach ist ein neuer Suchlauf nötig.", dabCount)) },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = { Radio.removeDabStations(); confirmDab = false }) { Text(tr("Löschen"), color = Bad) } },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmDab = false }) { Text(tr("Abbrechen")) } },
                )
            }

            SectionTitle(tr("Darstellung"))
            ThemePicker()

            SectionTitle(tr("Sprache") + if (app.pocketspectra.i18n.I18n.lang != "en") " · Language" else "")
            LanguagePicker()

            SectionTitle(tr("Hilfe"))
            androidx.compose.material3.OutlinedButton(onClick = onIntro) { Text(tr("Einführung anzeigen (Stick, Antennen, Offline)")) }

            SectionTitle(tr("Hilfe bei Problemen"))
            Text(
                tr("Absturz oder hängender Stick? Der Bericht enthält Log, Abstürze, Gerät, System, Stick und USB-Geräte – keinen Standort, keine Nachrichten. Du wählst, wem du ihn schickst."),
                color = TextDim,
                fontSize = Type.Caption,
            )
            ReportButton()
            var dev by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(Radio.prefs.devMode) }
            SwitchRow(tr("Entwicklermodus"), tr("Zeigt oben Frequenz, Abtastrate, Filter, Gain, Pegel und mehr."), dev) { dev = it; Radio.prefs.devMode = it; DevPanelState.on.value = it }

            SectionTitle(tr("Über"))
            androidx.compose.material3.OutlinedButton(onClick = { about = true }) { Text(tr("Über Pocket Spectra, Lizenzen, Datenschutz")) }
            UpdateCheck(auto = false)
            Spacer(Modifier.height(24.dp))
        }
    }
    if (about) AboutDialog { about = false }
}

/** Choice USB stick / rtl_tcp server with address, port and connection state. */
@Composable
private fun StickSource(dev: DeviceState) {
    val src by Radio.source.collectAsState()
    var host by rememberSaveable(src.host) { mutableStateOf(src.host) }
    var port by rememberSaveable(src.port) { mutableStateOf(src.port.toString()) }
    val portNum = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val canConnect = host.isNotBlank() && portNum != null

    SectionTitle(tr("Stick-Anschluss"))
    Row {
        FilterChip(selected = !src.network, onClick = { if (src.network) Radio.setSource(false, src.host, src.port) }, label = { Text(tr("USB"), maxLines = 1, softWrap = false) })
        Spacer(Modifier.width(8.dp))
        FilterChip(
            selected = src.network,
            onClick = { if (!src.network) Radio.setSource(true, host, portNum ?: 1234) },
            label = { Text(tr("Netzwerk (rtl_tcp)"), maxLines = 1, softWrap = false) },
        )
    }
    if (!src.network) return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        OutlinedTextField(
            value = host,
            onValueChange = { host = it.trim() },
            label = { Text(tr("IP-Adresse oder Name")) },
            placeholder = { Text("192.168.1.20") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(
            value = port,
            onValueChange = { v -> port = v.filter { it.isDigit() }.take(5) },
            label = { Text(tr("Port")) },
            singleLine = true,
            isError = portNum == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            modifier = Modifier.width(96.dp),
        )
    }
    val same = host == src.host && portNum == src.port
    val link by Radio.netLink.collectAsState()
    val status = when {
        !same -> null
        dev is DeviceState.Connected -> link?.let {
            String.format(app.pocketspectra.i18n.I18n.locale, tr("Verbunden · %.1f von %.1f Mbit/s"), it.mbit, it.neededMbit) to (if (it.slow) Warn else Good)
        } ?: (tr("Verbunden") to Good)
        dev is DeviceState.Connecting || dev is DeviceState.Reconnecting -> tr("Verbinde …") to Warn
        dev is DeviceState.Error -> dev.message to Bad
        else -> null
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(enabled = canConnect, onClick = { Radio.setSource(true, host, portNum!!) }, modifier = Modifier.padding(top = 8.dp)) {
            Text(if (same && dev is DeviceState.Connected) tr("Neu verbinden") else tr("Verbinden"))
        }
        val linked = dev is DeviceState.Connected || dev is DeviceState.Connecting || dev is DeviceState.Reconnecting
        if (linked) {
            Spacer(Modifier.width(8.dp))
            androidx.compose.material3.OutlinedButton(onClick = { Radio.disconnectNet() }, modifier = Modifier.padding(top = 8.dp)) { Text(tr("Trennen")) }
        }
        status?.let { (t, c) ->
            Text(t, color = c, fontSize = Type.Label, modifier = Modifier.padding(start = 12.dp, top = 8.dp).weight(1f))
        }
    }
    Spacer(Modifier.height(8.dp))
    ServerSearch(portNum ?: 1234) { s -> host = s.host; port = s.port.toString(); Radio.setSource(true, s.host, s.port) }
    Text(
        tr("Stick an einem anderen Rechner mit rtl_tcp (rtl_tcp -a 0.0.0.0), im selben Netz. Sensoren, Meteor, ACARS gehen auch über schwaches WLAN; Analog, DAB+, ADS-B brauchen bis 40 Mbit/s. Kein Passwort: nur im eigenen Netz."),
        color = TextDim,
        fontSize = Type.Caption,
        modifier = Modifier.padding(top = 6.dp),
    )
}

/** Switch with title and explanation. */
@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = Type.Lead)
            Text(subtitle, color = TextDim, fontSize = Type.Caption)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Builds the error report in the background and opens the share sheet. */
@Composable
fun ReportButton(label: String = tr("Fehlerbericht teilen"), onDone: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    FilledTonalButton(
        enabled = !busy,
        onClick = {
            busy = true
            scope.launch {
                val f = withContext(Dispatchers.IO) { runCatching { Diagnostics.buildReport() }.getOrNull() }
                busy = false
                if (f != null) Diagnostics.share(ctx, f)
                onDone()
            }
        },
        modifier = Modifier.padding(top = 8.dp),
    ) { Text(if (busy) tr("Erstelle Bericht …") else label) }
}

/** [automatic lines found now, lines being removed now] (0, 0 without a stick). */
private fun spurNow(): Pair<Int, Int> {
    val st = Radio.spurStatus()
    return Radio.spurLines().count { !it.manual } to st.second
}

/**
 * Status of the interference lines: [auto] lines found automatically (null: the search is off),
 * [removed] lines removed from the signal right now (marked ones, those of the factory calibration,
 * and in DAB+/AIS/ACARS automatic ones outside the decoder's spectrum).
 */
private fun spurText(auto: Int?, removed: Int): String {
    // one line or several: whole sentences per number, the languages inflect the participle too
    val head = when (auto) {
        null -> null
        0 -> tr("Keine Störlinien erkannt.")
        1 -> tr("1 Störlinie erkannt")
        else -> tr("{0} Störlinien erkannt", auto)
    }
    val tail = when {
        removed == 1 -> tr("1 Kerbe filtert gerade eine Störlinie heraus")
        removed > 1 -> tr("{0} Kerben filtern gerade Störlinien heraus", removed)
        else -> null
    }
    return listOfNotNull(head, tail).joinToString("\n")
}

/** The tuner filter now, e.g. "Jetzt 0,90 MHz breit, eng …", or why it cannot be set; null without a stick. */
internal fun tunerFilterText(t: app.pocketspectra.sdr.TunerFilter): String? {
    val w = String.format(app.pocketspectra.i18n.I18n.locale, "%.2f", t.widthHz / 1e6)
    return when (t.state) {
        1 -> tr("Jetzt {0} MHz breit. Außerhalb der gestrichelten Linien ist das Band gedämpft.", w)
        0 -> tr("Jetzt {0} MHz breit: automatisch, so breit wie die Abtastrate", w)
        -1 -> tr("Dieser Tuner hat kein einstellbares Filter.")
        -2 -> tr("Über rtl_tcp nicht einstellbar.")
        -3 -> tr("Bei Direct Sampling liegt kein Tuner im Signalweg.")
        -4 -> tr("Bei der Wiedergabe gibt es keinen Tuner.")
        -6 -> tr("Der Stick hat die Filterbreite nicht übernommen; sie ist gerade unbekannt.")
        else -> null
    }
}

private fun calibrationText(c: app.pocketspectra.sdr.CalState): String {
    val step = c.lastStep ?: return tr("Noch keine Messung. Hör kurz einen UKW-Sender mit RDS oder ein DAB+-Programm.")
    val src = c.sources.take(3).joinToString().let { if (c.sources.size > 3) "$it …" else it }
    val head = if (step == 0) tr("Stick stimmt") else tr("Zuletzt {0}{1} ppm korrigiert", if (step > 0) "+" else "−", kotlin.math.abs(step))
    return tr("{0} · gemessen an {1}", head, src)
}
