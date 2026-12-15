// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import app.pocketspectra.data.countOf

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketspectra.data.Demod
import app.pocketspectra.data.formatFreq
import app.pocketspectra.data.isOnline
import app.pocketspectra.sat.Observer
import app.pocketspectra.sat.Pass
import app.pocketspectra.sat.SATELLITES
import app.pocketspectra.sat.SatInfo
import app.pocketspectra.sat.SatMode
import app.pocketspectra.sat.Sgp4
import app.pocketspectra.sat.compass
import app.pocketspectra.sat.findPasses
import app.pocketspectra.sat.formatPosition
import app.pocketspectra.sat.lookAngle
import app.pocketspectra.sat.skyTrack
import app.pocketspectra.sdr.Radio
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A predicted pass together with the satellite it belongs to. */
private data class SatPass(val sat: SatInfo, val pass: Pass)

/** Starts reception of [sat]; with a pass the receiver stops by itself after it. */
private fun startReception(sat: SatInfo, pass: Pass?, northbound: Boolean = false) {
    when (sat.mode) {
        SatMode.FM -> Radio.setSstv(sat.freqHz, Demod.NFM)
        SatMode.APT -> Radio.startWx(sat.freqHz, sat.name, northbound, pass?.let { it.los + 60_000 })
        SatMode.LRPT -> Radio.startLrpt(sat.freqHz, sat.name, pass?.let { it.los + 30_000 })
    }
}

/**
 * Weather satellite sub-screen: location, next passes (SGP4 from the stored elements),
 * live reception with picture preview, gallery of received pictures, WAV import.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SatelliteScreen() {
    val ctx = LocalContext.current
    val tles by Radio.satellites.tles.collectAsState()
    val syncing by Radio.satellites.syncing.collectAsState()
    val lastSync by Radio.satellites.lastSync.collectAsState()
    var location by remember { mutableStateOf(Radio.lastLocation()) }
    var showInactive by remember { mutableStateOf(Radio.prefs.satShowInactive) }
    var minEl by remember { mutableIntStateOf(Radio.prefs.satMinEl) }
    var passes by remember { mutableStateOf<List<SatPass>?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var detail by remember { mutableStateOf<SatPass?>(null) }
    var editLocation by remember { mutableStateOf(false) }
    val online = remember(lastSync, syncing) { isOnline(ctx) }
    val fn by Radio.function.collectAsState()
    val wxLive by Radio.apt.live.collectAsState()
    val wxLines by Radio.apt.lines.collectAsState()
    val wxSync by Radio.apt.sync.collectAsState()
    val wxImages by Radio.apt.images.collectAsState()
    val wxStatus by Radio.apt.status.collectAsState()
    val lrpt by Radio.lrpt.status.collectAsState()
    var lrptRate by remember { mutableIntStateOf(Radio.prefs.lrptRate) }
    var wxShow by remember { mutableStateOf<app.pocketspectra.sdr.WxImage?>(null) }
    var manualSat by remember { mutableIntStateOf(SATELLITES.first { it.active }.catalog) }
    val receiving = fn == app.pocketspectra.sdr.Function.WXSAT || fn == app.pocketspectra.sdr.Function.LRPT
    val wavPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "Aufnahme.wav"
            Radio.apt.importWav(uri, name)
        }
    }

    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        location = Radio.lastLocation(fromPhone = true)  // «Bestimmen»: back to the phone's position
    }
    LaunchedEffect(Unit) {
        Radio.satellites.syncIfNeeded()
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis()
        }
    }
    // recompute passes when inputs change (and every 10 minutes)
    val tick = now / 600_000
    LaunchedEffect(tles, location, showInactive, minEl, tick) {
        val loc = location ?: return@LaunchedEffect
        val obs = Observer(loc.first, loc.second)
        passes = withContext(Dispatchers.Default) {
            val start = System.currentTimeMillis() - 20 * 60_000L  // include a pass in progress
            SATELLITES.filter { showInactive || it.active }.flatMap { s ->
                val tle = tles[s.catalog] ?: return@flatMap emptyList()
                findPasses(tle, obs, start, hours = 36, minElevation = minEl.toDouble()).map { SatPass(s, it) }
            }.filter { it.pass.los > System.currentTimeMillis() }.sortedBy { it.pass.aos }
        }
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(
                tr("Wann welcher Satellit über dir ist. 137 MHz, am besten V-Dipol oder QFH im Freien."),
                color = TextDim,
                fontSize = Type.Label,
            )
        }
        // ---- manual start: any satellite, now
        if (!receiving) {
            item {
                Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(tr("Empfang starten"), fontWeight = FontWeight.Bold, fontSize = Type.Title)
                        Text(
                            tr("Satellit wählen und sofort empfangen (Stopp von Hand). Beim Überflug startet und stoppt der Knopf selbst."),
                            color = TextDim, fontSize = Type.Caption,
                        )
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(vertical = 6.dp),
                        ) {
                            SATELLITES.filter { showInactive || it.active }.forEach { sat ->
                                FilterChip(
                                    selected = manualSat == sat.catalog,
                                    onClick = { manualSat = sat.catalog },
                                    label = { Text("${sat.name} · ${sat.mode.label}", maxLines = 1, softWrap = false) },
                                )
                            }
                        }
                        val chosen = SATELLITES.firstOrNull { it.catalog == manualSat }
                        val running = passes?.firstOrNull { it.sat.catalog == manualSat && now in it.pass.aos..it.pass.los }
                        BigActionButton(
                            if (chosen == null) tr("Satellit wählen") else tr("{0} empfangen", chosen.name),
                            false,
                            onClick = { chosen?.let { startReception(it, running?.pass, running?.pass?.aosAzimuth?.let { a -> a in 90.0..270.0 } ?: false) } },
                        )
                        if (chosen != null) {
                            Text(
                                String.format(app.pocketspectra.i18n.I18n.locale, "%.4f MHz · %s", chosen.freqHz / 1e6, chosen.mode.description) +
                                    if (running != null) tr(" · Überflug läuft gerade") else tr(" · gerade kein Überflug, Empfang nur bei Sicht zum Satelliten"),
                                color = if (running != null) Good else TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }
        // ---- live weather picture
        if (fn == app.pocketspectra.sdr.Function.WXSAT) {
            item {
                Surface(color = Selected, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(tr("Empfange {0}", Radio.wxTarget?.name ?: ""), fontWeight = FontWeight.Bold)
                                Text(
                                    tr("{0} · Sync {1} %", countOf(wxLines, tr("Zeile"), tr("Zeilen")), (wxSync * 100).toInt().coerceAtLeast(0)) +
                                        (Radio.wxTarget?.until?.let { tr(" · Stopp {0}", timeFmt.format(Date(it))) } ?: ""),
                                    color = TextDim,
                                    fontSize = Type.Caption,
                                )
                            }
                            BigActionButton(tr("Stopp"), true, onClick = { Radio.stop() })
                        }
                        wxLive?.let { bmp ->
                            androidx.compose.foundation.Image(
                                bmp, tr("Wetterbild"),
                                contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(Corner.S)),
                            )
                        } ?: Text(tr("Warte auf Signal … (Sync-Muster werden gesucht)"), color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 6.dp))
                        Text(tr("Das Bild wird nach dem Überflug automatisch gespeichert."), color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        // ---- Meteor LRPT reception / decoding status
        if (fn == app.pocketspectra.sdr.Function.LRPT || lrpt.message.isNotEmpty()) {
            item {
                Surface(color = if (fn == app.pocketspectra.sdr.Function.LRPT) Selected else Surface1, border = selectedBorder(fn == app.pocketspectra.sdr.Function.LRPT), shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (fn == app.pocketspectra.sdr.Function.LRPT) tr("Meteor LRPT · {0}", Radio.wxTarget?.name ?: "") else tr("Meteor LRPT"),
                                fontWeight = FontWeight.Bold,
                            )
                            Text(lrpt.message, color = if (lrpt.locked) Good else TextDim, fontSize = Type.Caption)
                            if (lrpt.running) {
                                Text(
                                    (lrpt.carrierHz?.let { String.format(app.pocketspectra.i18n.I18n.locale, tr("Träger %+.0f Hz · "), it) } ?: "") +
                                        String.format(app.pocketspectra.i18n.I18n.locale, tr("%.1f MB Daten"), lrpt.softBytes / 1e6) +
                                        (Radio.wxTarget?.until?.let { tr(" · Stopp {0}", timeFmt.format(Date(it))) } ?: ""),
                                    color = TextDim,
                                    fontSize = Type.Hint,
                                )
                            }
                        }
                        if (fn == app.pocketspectra.sdr.Function.LRPT) BigActionButton(tr("Stopp"), true, onClick = { Radio.stop() })
                    }
                }
            }
        }
        // ---- location
        item {
            Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                // value above, buttons below: the coordinates and two buttons do not fit into one
                // line on a small phone with a large font
                Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)) {
                    Text(tr("Standort"), color = TextDim, fontSize = Type.Hint)
                    Text(
                        location?.let { formatPosition(it.first, it.second, app.pocketspectra.i18n.I18n.locale) } ?: tr("unbekannt"),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row {
                        TextButton(onClick = { locLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }) { Text(tr("Bestimmen")) }
                        TextButton(onClick = { editLocation = true }) { Text(tr("Eingeben")) }
                    }
                }
            }
        }
        // ---- orbital elements
        item {
            val age = Radio.satellites.ageDays(now)
            Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Bahndaten"), color = TextDim, fontSize = Type.Hint)
                        Text(
                            String.format(app.pocketspectra.i18n.I18n.locale, tr("%.1f Tage alt"), age) +
                                if (lastSync > 0) tr(" · Abgleich ") + localFmt("ddMMHHmm").format(Date(lastSync)) else tr(" · eingebaut"),
                            fontWeight = FontWeight.SemiBold,
                            color = when {
                                age > 14 -> Bad
                                age > 5 -> Warn
                                else -> Good
                            },
                        )
                        Text(
                            when {
                                syncing -> tr("wird abgeglichen …")
                                !online -> tr("Offline: gespeicherte Bahndaten, Zeiten werden mit dem Alter ungenauer")
                                age > 5 -> tr("Bitte abgleichen, Vorhersage wird ungenau")
                                else -> tr("Vorhersage genau (± wenige Sekunden)")
                            },
                            color = TextDim,
                            fontSize = Type.Hint,
                        )
                    }
                    TextButton(onClick = { Radio.satellites.syncIfNeeded(force = true) }, enabled = online && !syncing) { Text(tr("Abgleichen")) }
                }
            }
        }
        // ---- filters
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0, 10, 20, 30).forEach { e ->
                    FilterChip(
                        selected = minEl == e,
                        onClick = { minEl = e; Radio.prefs.satMinEl = e },
                        label = { Text(if (e == 0) tr("alle Höhen") else tr("ab {0}°", e), maxLines = 1, softWrap = false) },
                    )
                }
                FilterChip(
                    selected = lrptRate == 80000,
                    onClick = { lrptRate = if (lrptRate == 80000) 72000 else 80000; Radio.prefs.lrptRate = lrptRate },
                    label = { Text(if (lrptRate == 80000) "LRPT 80k" else "LRPT 72k", maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = showInactive,
                    onClick = { showInactive = !showInactive; Radio.prefs.satShowInactive = showInactive },
                    label = { Text(tr("abgeschaltete NOAA"), maxLines = 1, softWrap = false) },
                )
            }
        }
        if (location == null) {
            item {
                Text(
                    tr("Die Vorhersage braucht deinen ungefähren Standort. „Eingeben“: von Hand. „Bestimmen“ (am Handy): letzter bekannter Standort (offline)."),
                    color = Warn,
                    fontSize = Type.Label,
                )
            }
        }
        val list = passes
        if (location != null && list == null) item { Text(tr("Berechne Überflüge …"), color = TextDim) }
        if (list != null) {
            item { SectionTitle(tr("Nächste Überflüge ({0})", list.size)) }
            items(list, key = { "${it.sat.catalog}-${it.pass.aos}" }) { sp -> PassCard(sp, now, receiving) { detail = sp } }
        }
        // ---- weather pictures
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("Wetterbilder ({0})", wxImages.size), Modifier.weight(1f))
                TextButton(onClick = { wavPicker.launch(arrayOf("audio/*", "application/octet-stream")) }) { Text(tr("WAV dekodieren")) }
            }
        }
        wxStatus?.let { st ->
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(st, color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f))
                    TextButton(onClick = { Radio.apt.clearStatus() }) { Text("OK") }
                }
            }
        }
        if (wxImages.isEmpty()) {
            item {
                Text(
                    tr("Noch keine Bilder. NOAA (APT) ist seit 2025 aus, APT nur noch aus alten WAV-Aufnahmen. Neue Bilder: Meteor (LRPT) beim Überflug."),
                    color = TextDim,
                    fontSize = Type.Caption,
                )
            }
        }
        items(wxImages, key = { it.file.name }) { img ->
            Surface(onClick = { wxShow = img }, color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                Column {
                    coil.compose.AsyncImage(
                        model = img.file, contentDescription = img.title,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().aspectRatio(3f).clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                    )
                    Text(
                        "${img.title} · ${localFmt("ddMMyyyyHHmm").format(Date(img.time))}",
                        fontSize = Type.Caption,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
    wxShow?.let { img -> WxImageDialog(img) { wxShow = null } }

    if (editLocation) {
        var lat by remember { mutableStateOf(location?.first?.let { String.format(Locale.US, "%.4f", it) } ?: "") }
        var lon by remember { mutableStateOf(location?.second?.let { String.format(Locale.US, "%.4f", it) } ?: "") }
        var invalid by remember { mutableStateOf(false) }
        // keyboards for unsigned decimals have no minus: a sign button for south and west
        val sign: @Composable (() -> Unit) -> Unit = { flip ->
            TextButton(onClick = flip, modifier = Modifier.semantics { contentDescription = tr("Vorzeichen wechseln (Süden, Westen)") }) { Text("±") }
        }
        AlertDialog(
            onDismissRequest = { editLocation = false },
            containerColor = Surface1,
            title = { Text(tr("Standort eingeben")) },
            text = {
                Column {
                    OutlinedTextField(lat, { lat = it; invalid = false }, label = { Text(tr("Breite (z. B. 52.52)")) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), trailingIcon = { sign { lat = app.pocketspectra.sat.flipSign(lat) } })
                    OutlinedTextField(lon, { lon = it; invalid = false }, label = { Text(tr("Länge (z. B. 13.40)")) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), trailingIcon = { sign { lon = app.pocketspectra.sat.flipSign(lon) } },
                        modifier = Modifier.padding(top = 8.dp))
                    if (invalid) Text(tr("Breite −90 bis 90, Länge −180 bis 180. Süden und Westen sind negativ (Taste ±)."), color = Bad, fontSize = Type.Caption, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val a = app.pocketspectra.sat.parseCoordinate(lat, 90.0)
                    val o = app.pocketspectra.sat.parseCoordinate(lon, 180.0)
                    if (a != null && o != null) {
                        Radio.setManualLocation(a, o)
                        location = a to o
                        editLocation = false
                    } else invalid = true
                }) { Text(tr("Übernehmen")) }
            },
            dismissButton = { TextButton(onClick = { editLocation = false }) { Text(tr("Abbrechen")) } },
        )
    }
    detail?.let { sp -> PassDetailDialog(sp, location!!, tles[sp.sat.catalog]!!) { detail = null } }
}

// per use, in the date order of the language (the language may change while the app runs)
private val dayFmt get() = localFmt("EEEddMM")
private val timeFmt get() = SimpleDateFormat("HH:mm", app.pocketspectra.i18n.I18n.locale)
private fun localFmt(skeleton: String) = app.pocketspectra.i18n.I18n.locale.let { SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(it, skeleton), it) }

/** One pass: time, maximum elevation, direction; highlighted while it is being received. */
@Composable
private fun PassCard(sp: SatPass, now: Long, receiving: Boolean, onClick: () -> Unit) {
    val p = sp.pass
    val live = now in p.aos..p.los
    val soon = p.aos - now in 0..15 * 60_000
    Surface(
        onClick = onClick,
        color = if (live) Selected else Surface1, border = selectedBorder(live),
        shape = RoundedCornerShape(Corner.M),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(sp.sat.name, fontWeight = FontWeight.Bold, fontSize = Type.Title)
                    Text("  ", fontSize = Type.Tiny)
                    Badge(sp.sat.mode.label, if (sp.sat.mode == SatMode.FM) Accent else Warn)
                }
                Text(
                    "${dayFmt.format(Date(p.aos))} ${timeFmt.format(Date(p.aos))}–${timeFmt.format(Date(p.los))} · " +
                        "${p.durationSec / 60} min · ${compass(p.aosAzimuth)} → ${compass(p.losAzimuth)}",
                    color = TextDim,
                    fontSize = Type.Caption,
                )
                if (!sp.sat.active) Text(sp.sat.note + tr(" – kein Signal"), color = Bad, fontSize = Type.Hint)
                if ((live || soon) && !receiving) {
                    FilledTonalButton(onClick = { startReception(sp.sat, p, northbound = p.aosAzimuth in 90.0..270.0) }, modifier = Modifier.padding(top = 6.dp)) {
                        Text(if (live) tr("Jetzt empfangen") else tr("Empfang starten (wartet auf Aufgang)"))
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${p.maxElevation.toInt()}°", fontWeight = FontWeight.Bold, fontSize = Type.Large, color = if (p.maxElevation > 40) Good else TextDim)
                Text(
                    when {
                        live -> tr("jetzt")
                        p.aos - now < 3_600_000 -> tr("in {0} min", (p.aos - now) / 60_000)
                        else -> tr("max. Höhe")
                    },
                    color = if (live) Good else TextDim,
                    fontSize = Type.Hint,
                )
            }
        }
    }
}

/** Sky track of a pass (polar plot, green = rise, red = set) and the button to receive it. */
@Composable
private fun PassDetailDialog(sp: SatPass, loc: Pair<Double, Double>, tle: app.pocketspectra.sat.Tle, onDismiss: () -> Unit) {
    val obs = Observer(loc.first, loc.second)
    val track = remember(sp) { skyTrack(tle, obs, sp.pass) }
    val sgp = remember(tle) { Sgp4(tle) }
    val aos = lookAngle(sgp, obs, sp.pass.aos)
    val tca = lookAngle(sgp, obs, sp.pass.tca)
    val los = lookAngle(sgp, obs, sp.pass.los)
    val measurer = rememberTextMeasurer()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text("${sp.sat.name} · ${formatFreq(sp.sat.freqHz)}") },
        text = {
            Column {
                // polar sky plot: centre = zenith, edge = horizon, north up
                Canvas(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(Corner.M)).background(Bg)) {
                    val r = min(size.width, size.height) / 2f - 16f
                    val c = Offset(size.width / 2, size.height / 2)
                    for (e in listOf(0, 30, 60)) drawCircle(Accent.copy(alpha = 0.2f), r * (90 - e) / 90f, c, style = Stroke(1.5f))
                    drawLine(GridLineDim, Offset(c.x, c.y - r), Offset(c.x, c.y + r))
                    drawLine(GridLineDim, Offset(c.x - r, c.y), Offset(c.x + r, c.y))
                    val st = TextStyle(color = TextDim, fontSize = Type.Hint)
                    drawText(measurer.measure(compass(0.0), st), topLeft = Offset(c.x - 4, c.y - r - 14))
                    drawText(measurer.measure(compass(180.0), st), topLeft = Offset(c.x - 4, c.y + r))
                    drawText(measurer.measure(compass(90.0), st), topLeft = Offset(c.x + r + 2, c.y - 7))
                    drawText(measurer.measure(compass(270.0), st), topLeft = Offset(c.x - r - 14, c.y - 7))
                    fun pos(az: Double, el: Double): Offset {
                        val d = r * (90 - el.coerceAtLeast(0.0)) / 90.0
                        val a = Math.toRadians(az)
                        return Offset((c.x + d * sin(a)).toFloat(), (c.y - d * cos(a)).toFloat())
                    }
                    val path = Path()
                    track.forEachIndexed { i, l -> val o = pos(l.azimuth, l.elevation); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
                    drawPath(path, Warn, style = Stroke(3f))
                    track.firstOrNull()?.let { drawCircle(Good, 7f, pos(it.azimuth, it.elevation)) }
                    track.lastOrNull()?.let { drawCircle(Bad, 7f, pos(it.azimuth, it.elevation)) }
                }
                Text(
                    tr("Aufgang {0} im {1} ({2}°)\nHöchster Punkt {3}: {4}° im {5}\nUntergang {6} im {7} ({8}°)\n", timeFmt.format(Date(sp.pass.aos)), compass(aos.azimuth), aos.azimuth.toInt(), timeFmt.format(Date(sp.pass.tca)), tca.elevation.toInt(), compass(tca.azimuth), timeFmt.format(Date(sp.pass.los)), compass(sp.pass.losAzimuth), sp.pass.losAzimuth.toInt()) +
                        String.format(app.pocketspectra.i18n.I18n.locale, tr("Doppler: %+.1f kHz beim Aufgang, %+.1f kHz beim Untergang"), aos.doppler(sp.sat.freqHz) / 1000, los.doppler(sp.sat.freqHz) / 1000),
                    fontSize = Type.Label,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text("${sp.sat.mode.label}: ${sp.sat.mode.description}" + if (sp.sat.note.isNotEmpty()) " · ${sp.sat.note}" else "", color = TextDim, fontSize = Type.Caption, modifier = Modifier.padding(top = 4.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (sp.sat.mode) {
                    SatMode.FM -> Radio.setSstv(sp.sat.freqHz, Demod.NFM)
                    // northbound passes rise in the south; their pictures are rotated by 180°
                    SatMode.APT -> Radio.startWx(sp.sat.freqHz, sp.sat.name, aos.azimuth in 90.0..270.0, sp.pass.los + 60_000)
                    SatMode.LRPT -> Radio.startLrpt(sp.sat.freqHz, sp.sat.name, sp.pass.los + 30_000)
                }
                onDismiss()
            }) {
                Text(
                    when (sp.sat.mode) {
                        SatMode.FM -> tr("Für SSTV einstellen")
                        SatMode.APT -> tr("APT empfangen")
                        SatMode.LRPT -> tr("LRPT empfangen")
                    },
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
    )
}

/** Full-screen picture with channel choice (A/B/both), rotation and sharing. */
@Composable
private fun WxImageDialog(img: app.pocketspectra.sdr.WxImage, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var rotate by remember { mutableStateOf(false) }
    var channel by remember { mutableIntStateOf(0) }  // 0 = both, 1 = A, 2 = B
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(img.title) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("A + B", tr("Kanal A"), tr("Kanal B")).forEachIndexed { i, t ->
                        FilterChip(selected = channel == i, onClick = { channel = i }, label = { Text(t, maxLines = 1, softWrap = false) })
                    }
                }
                val bmp = remember(img, rotate, channel) { wxBitmap(img.file, rotate, channel) }
                if (bmp != null) {
                    androidx.compose.foundation.Image(
                        bmp, img.title,
                        contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(Corner.S)),
                    )
                }
                Text(tr("Kanal A: meist sichtbares Licht (tagsüber), Kanal B: Infrarot (auch nachts)."), color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 4.dp))
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { rotate = !rotate }) { Text(tr("Drehen")) }
                TextButton(onClick = { shareImage(ctx, img.file) }) { Text(tr("Teilen")) }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { Radio.apt.delete(img); onDismiss() }) { Text(tr("Löschen"), color = Bad) }
                TextButton(onClick = onDismiss) { Text(tr("Schließen")) }
            }
        },
    )
}

/** Loads a saved APT picture, optionally only one channel and rotated by 180°. */
private fun wxBitmap(f: java.io.File, rotate: Boolean, channel: Int): androidx.compose.ui.graphics.ImageBitmap? {
    val src = android.graphics.BitmapFactory.decodeFile(f.absolutePath) ?: return null
    val half = src.width / 2
    var bmp = when (channel) {
        1 -> android.graphics.Bitmap.createBitmap(src, 0, 0, half, src.height)
        2 -> android.graphics.Bitmap.createBitmap(src, half, 0, src.width - half, src.height)
        else -> src
    }
    if (rotate) {
        val m = android.graphics.Matrix().apply { postRotate(180f) }
        bmp = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
    return bmp.asImageBitmap()
}

/** Shares a picture via FileProvider. */
private fun shareImage(ctx: android.content.Context, f: java.io.File) {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(android.content.Intent.createChooser(send, tr("Wetterbild teilen")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}
