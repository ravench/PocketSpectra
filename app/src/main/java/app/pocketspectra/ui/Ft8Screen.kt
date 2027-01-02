// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.countMessages
import app.pocketspectra.data.countStations
import app.pocketspectra.data.formatFreq
import app.pocketspectra.i18n.I18n
import app.pocketspectra.sdr.FT8_BANDS
import app.pocketspectra.sdr.Ft8Message
import app.pocketspectra.sdr.Ft8Mode
import app.pocketspectra.sdr.Ft8Station
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Js8Speed
import app.pocketspectra.sdr.Q65Setup
import app.pocketspectra.sdr.Radio
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.delay

/** UTC time of day, as the slots are counted. */
private fun utc(ms: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

private fun distance(km: Double?, bearing: Int?): String? =
    km?.let { String.format(I18n.locale, "%.0f km", it) + (bearing?.let { b -> " · $b°" } ?: "") }

/**
 * FT8 / FT4 / WSPR / JS8 / Q65 / MSK144 / FST4 sub-screen: dial frequency with the working frequencies of the bands, the UTC clock
 * with the running time slot, the decoded messages per slot and the stations heard.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Ft8Screen() {
    val ctx = LocalContext.current
    val fn by Radio.function.collectAsState()
    val freq by Radio.ft8Freq.collectAsState()
    val mode by Radio.ft8Mode.collectAsState()
    val q65 by Radio.q65.collectAsState()
    val period by Radio.ft8Period.collectAsState()
    val listen by Radio.ft8Listen.collectAsState()
    val msgs by Radio.ft8.messages.collectAsState()
    val stations by Radio.ft8.stations.collectAsState()
    val paused by Radio.ft8.paused.collectAsState()
    val active = fn == Function.FT8
    var keypad by rememberSaveable { mutableStateOf(false) }
    var showStations by rememberSaveable { mutableStateOf(false) }
    val keys = uniqueKeys(msgs) { if (it.speed == null) "${it.time}-${it.freq}-${it.text}" else it.id }

    // the position only gives distance and bearing; reception works without it
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Radio.startFt8() }
    fun start() {
        val granted = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (granted) Radio.startFt8() else locLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    val cols = listColumns()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Public,
                title = "FT8 / FT4 / WSPR / JS8 / Q65 / MSK144 / FST4",
                description = tr("Amateurfunk-Digimode: Rufzeichen, Locator, Rapport in 15-s- (FT8) oder 7,5-s-Schlitzen (FT4). WSPR: Baken kleiner Leistung, alle 2 min. JS8: Unterhaltungen im Klartext. Q65: schwache Signale ab 6 m, Streuausbreitung und Mondecho. MSK144: Meteorscatter ab 6 m. FST4 und FST4W (Baken): Lang- und Mittelwelle. Geräteuhr auf ±1 s genau."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { start() },
                onStop = { Radio.stop() },
                status = if (active) countStations(stations.size) else null,
                trailing = { ListenSwitch(listen) { Radio.setFt8Listen(it) } },
            ) {
                FrequencyField(formatFreq(freq), freq) { keypad = true }
                ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Ft8Mode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            modifier = Modifier.keepVisible(mode == m),
                            // a band stays selected: its working frequency differs between the modes
                            onClick = { Radio.setFt8(FT8_BANDS.firstOrNull { it.freq(mode) == freq }?.freq(m) ?: freq, m) },
                            label = { Text(m.label, maxLines = 1, softWrap = false) },
                        )
                    }
                    Text("USB", color = TextDim, fontSize = Type.Label, modifier = Modifier.align(Alignment.CenterVertically))
                }
                if (mode == Ft8Mode.Q65) {
                    // as the other station sends: neither can be told from the signal
                    Text(tr("Zeitschlitz"), color = TextDim, fontSize = Type.Caption)
                    ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Q65Setup.PERIODS.forEach { p ->
                            FilterChip(selected = q65.period == p, onClick = { Radio.setQ65(Q65Setup.of(p, q65.submode)) }, label = { Text("$p s", maxLines = 1, softWrap = false) })
                        }
                    }
                    Text(tr("Tonabstand (Submodus)"), color = TextDim, fontSize = Type.Caption)
                    ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Q65Setup.submodes(q65.period).forEach { s ->
                            FilterChip(selected = q65.submode == s, onClick = { Radio.setQ65(Q65Setup(q65.period, s)) }, label = { Text("$s", maxLines = 1, softWrap = false) })
                        }
                    }
                }
                if (mode.periods.isNotEmpty()) ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    mode.periods.forEach { s ->
                        FilterChip(selected = period == s, modifier = Modifier.keepVisible(period == s), onClick = { Radio.setFt8Period(s) }, label = { Text(periodName(s), maxLines = 1, softWrap = false) })
                    }
                }
                ScrollRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FT8_BANDS.forEach { b ->
                        val f = b.freq(mode) ?: return@forEach
                        FilterChip(selected = freq == f, modifier = Modifier.keepVisible(freq == f), onClick = { Radio.setFt8(f, mode) }, label = { Text(b.name, maxLines = 1, softWrap = false) })
                    }
                }
                if (freq < 24_000_000 && !hfCapable()) {
                    Text(tr("Unter 24 MHz nur mit V4 oder V3 mit Direct Sampling."), color = Warn, fontSize = Type.Hint)
                }
            }
        }
        if (active) item { SlotClock(if (mode == Ft8Mode.Q65) q65.slotMs else mode.slotMs(period), if (mode == Ft8Mode.Q65) "Q65-${q65.label}" else mode.label) }
        item {
            // wraps on narrow phones and with large fonts
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FilterChip(selected = !showStations, onClick = { showStations = false }, label = { Text(tr("Nachrichten ({0})", msgs.size), maxLines = 1, softWrap = false) })
                FilterChip(selected = showStations, onClick = { showStations = true }, label = { Text(tr("Stationen ({0})", stations.size), maxLines = 1, softWrap = false) })
                if (active) TextButton(onClick = { Radio.ft8.setPaused(!paused) }) { Text(if (paused) tr("Fortsetzen") else tr("Pause"), maxLines = 1, softWrap = false) }
                if (msgs.isNotEmpty() || stations.isNotEmpty()) TextButton(onClick = { Radio.ft8.clear() }) { Text(tr("Löschen"), maxLines = 1, softWrap = false) }
            }
        }
        if (msgs.isEmpty() && stations.isEmpty()) {
            item {
                Text(
                    if (active && mode == Ft8Mode.MSK144) tr("Noch nichts dekodiert. Eine Meldung erscheint, sobald eine Meteorspur sie herüberträgt; das kann Minuten dauern.")
                    else if (active) tr("Noch nichts dekodiert. Die Meldungen erscheinen am Ende jedes Zeitschlitzes.") else tr("Empfang starten, um Stationen zu sehen"),
                    color = TextDim, fontSize = Type.Body,
                )
            }
        }
        if (showStations) {
            cards(cols, stations, key = { "s-${it.call}" }) { StationRow(it) }
        } else {
            itemsIndexed(msgs, key = { i, _ -> keys[i] }) { i, m ->
                Column {
                    // first message of a slot: its time above
                    if (i == 0 || msgs[i - 1].time != m.time) {
                        Text(
                            "${utc(m.time)} UTC · ${countMessages(msgs.count { it.time == m.time })}",
                            color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
                        )
                    }
                    MessageRow(m)
                }
            }
        }
    }

    if (keypad) {
        FrequencyKeypadDialog(freq, onDismiss = { keypad = false }) {
            keypad = false
            Radio.setFt8(it, mode)
        }
    }
}

/** A slot length: "60 s", from two minutes on "5 min". */
private fun periodName(s: Int) = if (s < 120) "$s s" else "${s / 60} min"

/** UTC clock and how far the running slot is: decoding happens when the bar is full. Slots of a minute and more show what is left of them. */
@Composable
private fun SlotClock(slotMs: Long, label: String) {
    var now by remember { mutableLongStateOf(Radio.ft8.clock()) }
    val paused by Radio.ft8.paused.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            now = Radio.ft8.clock()
            delay(200)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${utc(now)} UTC", fontFamily = FontFamily.Monospace, fontSize = Type.Label, maxLines = 1, softWrap = false)
        LinearProgressIndicator(
            progress = { Ft8Mode.progress(now, slotMs) },
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).height(6.dp),
            color = Accent,
            trackColor = Surface2,
            drawStopIndicator = {},
            gapSize = 0.dp,
        )
        val left = (slotMs - Math.floorMod(now, slotMs) + 999) / 1000
        val text = if (slotMs < 60_000) label else label + String.format(Locale.US, " −%d:%02d", left / 60, left % 60)
        Text(if (paused) tr("angehalten") else text, color = if (paused) Warn else TextDim, fontSize = Type.Caption, maxLines = 1)
    }
}

/** The speed of a JS8 station with the length of its time slots. */
private fun speedName(s: Js8Speed): String = when (s) {
    Js8Speed.SLOW -> tr("Langsam")
    Js8Speed.NORMAL -> tr("Normal")
    Js8Speed.FAST -> tr("Schnell")
    Js8Speed.TURBO -> "Turbo"
} + " ${s.slotMs / 1000} s"

/** One message: SNR (dB), audio frequency (Hz), text; below it distance and bearing when it carries a locator. */
@Composable
private fun MessageRow(m: Ft8Message) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    String.format(Locale.US, "%+3d %4d", m.snr, m.freq),
                    color = TextDim, fontFamily = FontFamily.Monospace, fontSize = Type.Label, maxLines = 1, softWrap = false,
                )
                Text(
                    m.text,
                    color = if (m.cq) Good else TextMain, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = Type.Label,
                    // a message of JS8 runs over many time slots
                    maxLines = if (m.speed == null) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 10.dp),
                )
            }
            val more = listOfNotNull(
                distance(m.distanceKm, m.bearing), m.speed?.let { speedName(it) }, if (m.done) null else tr("läuft noch"),
                if (m.slots > 1) tr("{0}× gemittelt", m.slots) else null, if (m.ping) tr("Ping bei {0} s", String.format(I18n.locale, "%.1f", m.dt)) else null,
            )
            if (more.isNotEmpty()) Text(more.joinToString(" · "), color = TextDim, fontSize = Type.Hint, maxLines = 1)
        }
    }
}

/** A station heard: callsign, locator, how often; last time (UTC), best SNR, distance and bearing. */
@Composable
private fun StationRow(s: Ft8Station) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.call, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(
                    listOfNotNull(s.grid, countMessages(s.count)).joinToString(" · "),
                    color = TextDim, fontSize = Type.Hint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${utc(s.lastHeard)} · ${String.format(Locale.US, "%+d dB", s.bestSnr)}", fontSize = Type.Label, maxLines = 1)
                Text(distance(s.distanceKm, s.bearing) ?: "", color = TextDim, fontSize = Type.Hint, maxLines = 1)
            }
        }
    }
}
