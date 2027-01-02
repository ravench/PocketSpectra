// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import app.pocketspectra.data.countAircraft
import app.pocketspectra.data.countMessages

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Radar
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketspectra.sat.compass
import app.pocketspectra.sdr.AdsbRunner
import app.pocketspectra.sdr.Aircraft
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import java.util.Locale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.launch

/** Selectable radar ranges in km. */
private val RANGES = listOf(25, 50, 100, 200, 400)

/** "ADS-B" tab: ADS-B start/stop, map or radar view, list of aircraft with details. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdsbScreen() {
    val ctx = LocalContext.current
    val fn by Radio.function.collectAsState()
    val aircraft by Radio.adsb.aircraft.collectAsState()
    val tracks by Radio.adsb.tracks.collectAsState()
    val rate by Radio.adsb.messageRate.collectAsState()
    val autoGain by Radio.autoGainDb.collectAsState()
    val gainStick by Radio.gainStick.collectAsState()
    val error by Radio.adsb.error.collectAsState()
    val allInfos by Radio.aircraftDb.infos.collectAsState()
    val routes by Radio.aircraftDb.routes.collectAsState()
    val active = fn == Function.ADSB
    var rangeIdx by rememberSaveable { mutableIntStateOf(2) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var view by rememberSaveable { mutableIntStateOf(Radio.prefs.adsbView) }
    var online by rememberSaveable { mutableStateOf(Radio.prefs.adsbOnline) }
    var chosen by rememberSaveable { mutableStateOf(Radio.prefs.adsbOnlineChosen) }
    val setOnline: (Boolean) -> Unit = { online = it; chosen = true; Radio.setAdsbOnline(it) }
    val infos = remember(allInfos, online) { app.pocketspectra.sdr.shownInfos(allInfos, online) }
    val home = Radio.adsb.home
    val sel = aircraft.firstOrNull { it.hex == selected }

    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Radio.startAdsb() }
    // ADS-B also starts without location permission; with it, distances and the map centre work
    fun start() {
        val granted = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (granted) Radio.startAdsb() else locLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    Column(Modifier.fillMaxSize()) {
        // ---- header: start/stop and view switch, counters below (no squeezed text); away while
        // the list is pulled all the way up
        val sheetUp by MapSheet.expanded
        val wide = mapWide()
        val status: @Composable (Modifier) -> Unit = { m ->
            Text(
                if (active) "${countAircraft(aircraft.count { !it.stale })} · ${countMessages(rate.toInt())}/s" + (if (gainStick) " · " + tr("Gain auto (Stick)") else autoGain?.let { " · " + tr("Gain auto {0} dB", Math.round(it)) } ?: "") else tr("1090 MHz · ADS-B · Antenne ca. 7 cm, frei am Fenster"),
                color = TextDim, fontSize = Type.Caption, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = m,
            )
        }
        if (!sheetUp || view != 0) Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = if (wide) 8.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            // wide windows: a button of normal size, not across the whole screen, the counters beside it
            BigActionButton(if (active) tr("Stopp") else tr("Empfang starten"), active, onClick = { if (active) Radio.stop() else start() }, modifier = if (wide) Modifier.widthIn(max = 420.dp).fillMaxWidth() else Modifier.weight(1f))
            if (wide) status(Modifier.weight(1f).padding(horizontal = 16.dp)) else Spacer(Modifier.width(12.dp))
            // view switch as two icons in one box: fits beside the button in every language
            androidx.compose.material3.Surface(color = Surface1, shape = RoundedCornerShape(Corner.M)) {
                Row(Modifier.padding(4.dp)) {
                    listOf(
                        Triple(0, androidx.compose.material.icons.Icons.Default.Map, tr("Karte")),
                        Triple(1, androidx.compose.material.icons.Icons.Default.Radar, tr("Radar")),
                    ).forEach { (v, icon, label) ->
                        androidx.compose.material3.IconButton(
                            onClick = { view = v; Radio.prefs.adsbView = v },
                            colors = androidx.compose.material3.IconButtonDefaults.iconButtonColors(
                                containerColor = if (view == v) Selected else androidx.compose.ui.graphics.Color.Transparent,
                                contentColor = if (view == v) Accent else TextDim,
                            ),
                        ) { androidx.compose.material3.Icon(icon, label) }
                    }
                }
            }
        }
        if (!wide && (!sheetUp || view != 0)) status(Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp))
        error?.let { Text(it, color = Bad, modifier = Modifier.padding(horizontal = 16.dp)) }
        // above the map the card leaves the map its closed sheet and room for its buttons: its text
        // scrolls then, and where not even its question and answers fit (sideways) it waits for the portrait view
        // (wide window with the map: in the list beside it, see MapView)
        if (!chosen && !(view == 0 && wide)) OnlineLookupHint(
            onEnable = { setOnline(true) }, onDismiss = { setOnline(false) },
            modifier = if (view == 0) Modifier.leaveRoomBelow(adsbSheetPeek(sel != null) + MapMinHeight, least = adsbSheetPeek(sel != null) + MapLeastHeight) else Modifier,
        )

        if (view == 0) {
            MapView(
                aircraft, tracks, home, active, selected, infos, routes,
                question = if (chosen) null else { { OnlineLookupHint(onEnable = { setOnline(true) }, onDismiss = { setOnline(false) }, inList = true) } },
            ) { selected = it }
        } else {
            val radarBox: @Composable () -> Unit = {
                Box {
                    Radar(aircraft, home, RANGES[rangeIdx], selected) { selected = it }
                    if (home == null && active) {
                        Text(
                            tr("Ohne Standort: Ansicht um die Flugzeuge zentriert"),
                            color = TextDim,
                            fontSize = Type.Hint,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp),
                        )
                    }
                }
            }
            val listItems: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RANGES.forEachIndexed { i, r ->
                            FilterChip(selected = rangeIdx == i, onClick = { rangeIdx = i }, label = { Text("$r km", maxLines = 1, softWrap = false) })
                        }
                    }
            }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Fotos & Details online"), fontSize = Type.Body)
                            Text(tr("Sendet ICAO-Adresse und Rufzeichen an adsbdb.com (Typ, Kennzeichen, Route, Foto), ohne Foto dort die ICAO-Adresse an planespotters.net"), color = TextDim, fontSize = Type.Hint)
                        }
                        Switch(checked = online, modifier = Modifier.padding(start = 12.dp), onCheckedChange = setOnline)
                    }
            }
                // the number of the status line: aircraft heard in the last minute (the faded rows are not counted)
                item { SectionTitle(tr("Flugzeuge ({0})", aircraft.count { !it.stale })) }
                if (aircraft.isEmpty()) {
                    item {
                        Text(
                            if (active) tr("Warte auf Flugzeuge …") else tr("Empfang starten, um Flugzeuge zu sehen"),
                            color = TextDim,
                            fontSize = Type.Body,
                        )
                    }
            }
                items(aircraft, key = { it.hex }) { a ->
                    if (a.hex == selected) {
                        Box(Modifier.fillMaxWidth().clickable { selected = null }) {
                            AircraftDetail(a, infos[a.hex], a.callsign?.let { routes[it] })
                        }
                    } else {
                        AircraftCard(a, infos[a.hex]?.type, false) { selected = a.hex }
                    }
            }
            }
            if (mapWide()) {
                // wide window: the radar as large as the height allows, the list beside it
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().padding(16.dp)) {
                        val side = minOf(maxWidth, maxHeight)
                        Box(Modifier.size(side).align(Alignment.Center)) { radarBox() }
                    }
                    LazyColumn(Modifier.width(400.dp).fillMaxHeight(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { listItems() }
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { radarBox() }
                    listItems()
                }
            }
        }
    }
}

/**
 * What a screen reader says for the radar picture: how many aircraft it shows and, when the
 * receiver's place is known, how far the nearest one is. The list below has each aircraft.
 */
internal fun radarDescription(shown: Int, nearestKm: Double?): String =
    if (nearestKm == null) tr("Radar: Flugzeuge mit Position: {0}", shown)
    else tr("Radar: Flugzeuge mit Position: {0}, das nächste {1} km entfernt", shown, nearestKm.roundToInt())

/** "6,25 km" / "12,5 km" / "25 km": ring [k] of four up to [rangeKm], not cut to whole kilometres. */
internal fun ringLabel(rangeKm: Int, k: Int): String =
    java.math.BigDecimal(rangeKm * k).divide(java.math.BigDecimal(4)).stripTrailingZeros().toPlainString()
        .replace('.', java.text.DecimalFormatSymbols.getInstance(app.pocketspectra.i18n.I18n.locale).decimalSeparator) + " km"

/** Classic radar view: aircraft by bearing and distance around the receiver, rings every quarter of [rangeKm]. */
@Composable
private fun Radar(list: List<Aircraft>, home: Pair<Double, Double>?, rangeKm: Int, selected: String?, onSelect: (String?) -> Unit) {
    val measurer = rememberTextMeasurer()
    val positioned = list.filter { it.lat != null && it.lon != null }
    // centre: receiver or centroid of all aircraft
    val centre = home ?: positioned.takeIf { it.isNotEmpty() }?.let { p ->
        p.sumOf { it.lat!! } / p.size to p.sumOf { it.lon!! } / p.size
    }
    // (x,y) in km east/north of centre
    val points = positioned.map { a ->
        val (d, b) = if (centre != null) AdsbRunner.distanceBearing(centre.first, centre.second, a.lat!!, a.lon!!) else 0.0 to 0.0
        Triple(a, d * sin(Math.toRadians(b)), d * cos(Math.toRadians(b)))
    }
    val described = radarDescription(points.size, if (home != null) points.minOfOrNull { (_, x, y) -> hypot(x, y) } else null)
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(Corner.L))
            .background(CanvasBg)
            .semantics { contentDescription = described }
            .pointerInput(points, rangeKm) {
                detectTapGestures { pos ->
                    val r = min(size.width, size.height) / 2f
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val hit = points.minByOrNull { (_, x, y) ->
                        hypot(cx + (x / rangeKm * r).toFloat() - pos.x, cy - (y / rangeKm * r).toFloat() - pos.y)
                    }
                    if (hit != null) {
                        val dx = cx + (hit.second / rangeKm * r).toFloat() - pos.x
                        val dy = cy - (hit.third / rangeKm * r).toFloat() - pos.y
                        onSelect(if (hypot(dx, dy) < 60f) hit.first.hex else null)
                    }
                }
            },
    ) {
        val r = min(size.width, size.height) / 2f
        val c = Offset(size.width / 2f, size.height / 2f)
        val style = TextStyle(color = TextDim, fontSize = Type.Tiny)
        // range rings
        for (k in 1..4) {
            val rr = r * k / 4f
            drawCircle(GridLineDim, rr, c, style = Stroke(1.dp.toPx()))
            val t = measurer.measure(ringLabel(rangeKm, k), style)
            drawText(t, topLeft = Offset(c.x + 4f, c.y - rr + 2f))
        }
        drawLine(GridLineDim, Offset(c.x, c.y - r), Offset(c.x, c.y + r))
        drawLine(GridLineDim, Offset(c.x - r, c.y), Offset(c.x + r, c.y))
        drawText(measurer.measure(compass(0.0), TextStyle(color = Accent, fontSize = Type.Caption, fontWeight = FontWeight.Bold)), topLeft = Offset(c.x - 4f, 4f))
        if (home != null) drawCircle(Accent, 5.dp.toPx(), c)

        for ((a, x, y) in points) {
            val px = c.x + (x / rangeKm * r).toFloat()
            val py = c.y - (y / rangeKm * r).toFloat()
            if (px < 0 || py < 0 || px > size.width || py > size.height) continue
            val sel = a.hex == selected
            // not heard for over a minute: faded and without height, as in the list (an emergency
            // squawk too: it is no longer current)
            val old = a.stale && !sel
            val col = when {
                a.emergency != null && !a.stale -> Bad
                sel -> Warn
                else -> altitudeColor(a.altitudeFt, onLight = !IsDarkTheme)
            }.let { if (old) it.copy(alpha = 0.4f) else it }
            val s = (if (sel) 9 else 7).dp.toPx()
            rotate(a.trackDeg?.toFloat() ?: 0f, Offset(px, py)) {
                val path = Path().apply {
                    moveTo(px, py - s)
                    lineTo(px + s * 0.7f, py + s * 0.8f)
                    lineTo(px, py + s * 0.4f)
                    lineTo(px - s * 0.7f, py + s * 0.8f)
                    close()
                }
                drawPath(path, col)
            }
            val label = (a.callsign ?: a.hex) + (a.altitudeFt?.takeIf { !old }?.let { "\n${it / 100}" } ?: "")
            drawText(measurer.measure(label, TextStyle(color = col, fontSize = Type.Tiny, lineHeight = 11.sp)), topLeft = Offset(px + s, py - s))
        }
    }
}

/** "Zuletzt gehört vor 3 min" for an aircraft that has gone quiet. */
fun lastHeard(seenSec: Double): String = tr("Zuletzt gehört vor {0} min", maxOf(1, (seenSec / 60).toInt()))

/** One aircraft in the list: callsign, airline, type, altitude, speed, course, climb rate, squawk. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AircraftCard(a: Aircraft, type: String?, selected: Boolean, onClick: () -> Unit) {
    Surface(
        selected = selected,  // announced, not only drawn
        onClick = onClick,
        color = if (selected) Selected else Surface1, border = selectedBorder(selected),
        shape = RoundedCornerShape(Corner.M),
        // no message for over a minute: last known values, dimmed
        modifier = Modifier.fillMaxWidth().alpha(if (a.stale && !selected) 0.55f else 1f),
    ) {
        Column(Modifier.padding(14.dp)) {
            if (a.stale) Text(lastHeard(a.seenSec), color = TextDim, fontSize = Type.Hint)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(a.callsign ?: "–", fontWeight = FontWeight.Bold, fontSize = Type.Large, fontFamily = FontFamily.Monospace)
                Text("  ${listOfNotNull(app.pocketspectra.data.Airlines.name(a.callsign), type).joinToString(" · ").ifEmpty { a.hex }}", color = TextDim, fontSize = Type.Caption, fontFamily = if (type == null) FontFamily.Monospace else FontFamily.Default, modifier = Modifier.weight(1f), maxLines = 1)
                a.emergency?.let { Badge(it.uppercase(), Bad) }
                a.distanceKm?.let { Text(String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km", it), color = TextDim, fontSize = Type.Label) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 6.dp)) {
                Value(tr("Höhe"), when {
                    a.onGround -> tr("am Boden")
                    a.altitudeFt != null -> String.format(app.pocketspectra.i18n.I18n.locale, "%,d ft", a.altitudeFt) + String.format(app.pocketspectra.i18n.I18n.locale, " (%,d m)", (a.altitudeFt * 0.3048).toInt())
                    else -> "–"
                })
                Value(tr("Tempo"), a.speedKt?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km/h", it * 1.852) } ?: "–")
                Value(tr("Kurs"), a.trackDeg?.let { "${it.toInt()}° ${compass(it)}" } ?: "–")
                a.verticalRateFpm?.let { v ->
                    Value(tr("Steigen"), when { v > 200 -> "↑ $v ft/min"; v < -200 -> "↓ ${-v} ft/min"; else -> "–" })
                }
                a.squawk?.let { Value(tr("Squawk"), it) }
            }
            if (selected) {
                Text(
                    listOfNotNull(
                        a.lat?.let { String.format(app.pocketspectra.i18n.I18n.locale, tr("Position %.4f, %.4f"), a.lat, a.lon) },
                        a.rssi?.let { String.format(app.pocketspectra.i18n.I18n.locale, tr("Pegel %.1f dBFS"), it) },
                        a.rssi?.let { r -> Radio.adsb.noiseDbfs?.let { "SNR ${Math.round(r - it)} dB" } },
                        countMessages(a.messages),
                        String.format(app.pocketspectra.i18n.I18n.locale, tr("zuletzt vor %.0f s"), a.seenSec),
                    ).joinToString(" · "),
                    color = TextDim,
                    fontSize = Type.Caption,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun Value(label: String, value: String) {
    Column {
        Text(value, fontSize = Type.Body, fontWeight = FontWeight.SemiBold)
        Text(label, color = TextDim, fontSize = Type.Hint)
    }
}

/** Map with a pull-up list of aircraft; tapping in the list selects and centres the aircraft. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
/** One-line summary of the selected aircraft, so the map stays visible. */
@Composable
private fun AircraftSummary(a: Aircraft, route: app.pocketspectra.sdr.RouteInfo?) {
    Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(a.callsign ?: a.hex, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                if (route?.fromCode != null && route.toCode != null) Text("  ${route.fromCode} → ${route.toCode}", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                a.emergency?.let { Text(it.uppercase(), color = Bad, fontWeight = FontWeight.Bold, fontSize = Type.Caption) }
            }
            // the hint keeps its room (it says where the details are); the values give way with "…"
            Row {
                Text(
                    listOfNotNull(
                        when {
                            a.onGround -> tr("Boden")
                            a.altitudeFt != null -> String.format(app.pocketspectra.i18n.I18n.locale, "%,d m", (a.altitudeFt * 0.3048).toInt())
                            else -> null
                        },
                        a.speedKt?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km/h", it * 1.852) },
                        a.distanceKm?.let { String.format(app.pocketspectra.i18n.I18n.locale, tr("%.0f km entfernt"), it) },
                    ).joinToString(" · "),
                    color = TextDim, fontSize = Type.Caption, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(tr("  · Pfeil ▲ für Foto und Details"), color = TextDim, fontSize = Type.Caption, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

/** Shown until answered: the online lookup is off and nothing is sent unless the user turns it on here or in the radar view. */
@Composable
private fun OnlineLookupHint(onEnable: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier, inList: Boolean = false) {
    Surface(color = if (inList) Surface2 else Surface1, shape = RoundedCornerShape(Corner.M), modifier = modifier.fillMaxWidth().padding(start = if (inList) 0.dp else 16.dp, end = if (inList) 0.dp else 16.dp, bottom = 8.dp)) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
            Text(tr("Flugzeugdetails online nachschlagen?"), fontSize = Type.Body, fontWeight = FontWeight.SemiBold)
            // when the card is cut short (leaveRoomBelow) the text scrolls; the question and the answers stay
            Squeezable(Modifier.weight(1f, fill = false)) {
                Text(
                    tr("Aus: nur, was die Flugzeuge senden. An: ICAO-Adresse und Rufzeichen gehen an adsbdb.com für Typ, Kennzeichen, Route und Foto; hat adsbdb kein Foto, geht die ICAO-Adresse an planespotters.net. Später: Radar → „Fotos & Details online“."),
                    color = TextDim, fontSize = Type.Hint,
                    // in the list the list itself scrolls
                    modifier = if (inList) Modifier else Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                androidx.compose.material3.TextButton(onClick = onDismiss) { Text(tr("Nicht jetzt")) }
                androidx.compose.material3.TextButton(onClick = onEnable) { Text(tr("Einschalten")) }
            }
        }
    }
}

/** Closed height of the map's list sheet: the count line, with a chosen aircraft also its summary. */
private fun adsbSheetPeek(selected: Boolean) = if (selected) 150.dp else 76.dp

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
private fun androidx.compose.foundation.layout.ColumnScope.MapView(
    aircraft: List<Aircraft>,
    tracks: Map<String, List<Pair<Double, Double>>>,
    home: Pair<Double, Double>?,
    active: Boolean,
    selected: String?,
    infos: Map<String, app.pocketspectra.sdr.AircraftInfo?>,
    routes: Map<String, app.pocketspectra.sdr.RouteInfo?>,
    question: (@Composable () -> Unit)?,
    onSelect: (String?) -> Unit,
) {
    val offline by Radio.offlineMaps.installed.collectAsState()
    var mapsSheet by rememberSaveable { mutableStateOf(false) }
    var focusKey by remember { mutableIntStateOf(0) }
    var focus by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val sel = aircraft.firstOrNull { it.hex == selected }
    MapWithList(
        peek = adsbSheetPeek(sel != null),
        list = { panel, open, toggle ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (aircraft.isEmpty()) (if (active) tr("Warte auf Flugzeuge …") else tr("Empfang starten, um Flugzeuge zu sehen"))
                    else countAircraft(aircraft.count { !it.stale }),
                    fontSize = Type.Label,
                    color = TextDim,
                    modifier = Modifier.weight(1f),
                )
                if (sel != null) androidx.compose.material3.TextButton(onClick = { onSelect(null) }) { Text(tr("Schließen")) }
                if (!panel) androidx.compose.material3.IconButton(onClick = toggle) {
                    androidx.compose.material3.Icon(
                        if (open) androidx.compose.material.icons.Icons.Default.KeyboardArrowDown else androidx.compose.material.icons.Icons.Default.KeyboardArrowUp,
                        if (open) tr("Liste einklappen") else tr("Liste und Details aufklappen"),
                    )
                }
            }
            if (sel != null && !open) AircraftSummary(sel, routes[sel.callsign ?: ""])
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // list beside the map: the question scrolls with it instead of taking the map's height
                if (panel && question != null) item(key = "question") { question() }
                if (sel != null && open) item(key = "detail") {
                    AircraftDetail(sel, infos[sel.hex], sel.callsign?.let { routes[it] }, Modifier.padding(bottom = 8.dp))
                }
                items(aircraft, key = { it.hex }) { a ->
                    Surface(
                        selected = a.hex == selected,  // announced, not only drawn
                        onClick = {
                            onSelect(a.hex)
                            if (a.lat != null && a.lon != null) { focus = a.lat to a.lon; focusKey++ }
                        },
                        color = if (a.hex == selected) Selected else Surface2, border = selectedBorder(a.hex == selected),
                        shape = RoundedCornerShape(Corner.M),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(a.callsign ?: a.hex, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                Text(
                                    listOfNotNull(app.pocketspectra.data.Airlines.name(a.callsign), infos[a.hex]?.type).joinToString(" · ").ifEmpty { a.hex },
                                    color = TextDim, fontSize = Type.Hint, maxLines = 1,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    when {
                                        a.onGround -> tr("Boden")
                                        a.altitudeFt != null -> String.format(app.pocketspectra.i18n.I18n.locale, "%,d m", (a.altitudeFt * 0.3048).toInt())
                                        else -> "–"
                                    },
                                    fontSize = Type.Label,
                                )
                                Text(
                                    a.distanceKm?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km", it) } ?: if (a.lat == null) tr("ohne Position") else "",
                                    color = TextDim, fontSize = Type.Hint,
                                )
                            }
                        }
                    }
                }
            }
        },
    ) {
            AircraftMap(
                Modifier.matchParentSize(), aircraft, tracks, home, selected,
                onSelect = onSelect, offlineMaps = offline, focus = focus, focusKey = focusKey,
            )
            MapButtons(offline.size, onMaps = { mapsSheet = true }) { focus = it; focusKey++ }
    }
    if (mapsSheet) OfflineMapsSheet { mapsSheet = false }
}
