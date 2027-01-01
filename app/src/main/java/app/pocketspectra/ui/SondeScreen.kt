// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import app.pocketspectra.data.countOf
import app.pocketspectra.data.countCarriers
import app.pocketspectra.data.countSondes

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetScaffoldState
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatMhz
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.Sonde
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay


/**
 * Radiosondes (weather balloons: Vaisala RS41, Graw DFM, Meteomodem M10 and M20) on 400-406 MHz: position, height, climb rate on the
 * map with the flight path; while it falls, a rough landing point (straight on with the current
 * wind) to go and look for it. The frequency is typed in or found by the search, which stops on
 * the first channel with a sonde and lists carriers it could not decode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SondeScreen() {
    val ctx = LocalContext.current
    val fn by Radio.function.collectAsState()
    val sondes by Radio.sonde.sondes.collectAsState()
    val tracks by Radio.sonde.tracks.collectAsState()
    val freq by Radio.sondeFreq.collectAsState()
    val scan by Radio.sondeScanner.state.collectAsState()
    val sig by Radio.signal.collectAsState()
    val offline by Radio.offlineMaps.installed.collectAsState()
    val active = fn == Function.SONDE
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var mapsSheet by rememberSaveable { mutableStateOf(false) }
    var keypad by rememberSaveable { mutableStateOf(false) }
    var focusKey by remember { mutableIntStateOf(0) }
    var focus by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val layer = remember { SondeOverlay(ctx.resources.displayMetrics.density) }
    val sel = sondes.firstOrNull { it.serial == selected } ?: sondes.firstOrNull()
    layer.sondes = sondes
    layer.tracks = tracks
    layer.selected = sel?.serial
    layer.onSelect = { selected = it }

    // the map starts at the first station heard (instead of the home position)
    val firstPos = sondes.firstOrNull { it.lat != null && it.lon != null }
    androidx.compose.runtime.LaunchedEffect(firstPos != null) {
        if (firstPos != null && focus == null) { focus = firstPos.lat!! to firstPos.lon!!; focusKey++ }
    }
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Radio.startSonde() }
    val searchLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Radio.startSondeScan() }
    fun granted() = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun start() {
        if (granted()) Radio.startSonde() else locLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    // the search starts the reception itself; the location is asked for as with "Empfang starten"
    fun search() {
        if (active || granted()) Radio.startSondeScan() else searchLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    val found = scan.hits.count { !it.unverified }
    val undecoded = scan.hits.size - found

    val peek = mapSheetPeek(sel != null)
    // the 6 dp: the gap above the map
    MapBelowHeader(peek + MapMinHeight + 6.dp, header = {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BigActionButton(if (active) tr("Stopp") else tr("Empfang starten"), active, onClick = { if (active) Radio.stop() else start() })
                Text(
                    if (active && sondes.isNotEmpty()) countSondes(sondes.size) else tr("Radiosonden"),
                    fontWeight = FontWeight.SemiBold, fontSize = Type.Lead, maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
            }
            // own line: next to the two buttons the text was squeezed into a narrow column
            Text(
                tr("Wetterballons (RS41, DFM, M10, M20)"), color = TextDim, fontSize = Type.Caption,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
            )
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!LocalDigitalFrame.current) Surface(onClick = { keypad = true }, color = Surface2, shape = RoundedCornerShape(Corner.M)) {
                    Text(formatMhz(freq, 3), fontSize = Type.Lead, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                }
                if (scan.running) OutlinedButton(onClick = { Radio.stopSondeScan() }) { Text(tr("Abbrechen"), maxLines = 1, softWrap = false) }
                else OutlinedButton(onClick = { search() }) { Text(if (found > 0) tr("Weitersuchen") else tr("Suchen"), maxLines = 1, softWrap = false) }
                // how far beside the frequency the sonde really sits (the receiver follows it by itself)
                if (active && !scan.running && kotlin.math.abs(sig.afcHz) >= 500f) Badge(afcLabel(sig.afcHz), Accent)
            }
            if (scan.running) {
                // what the search does right now: the range of the window, or the channel it checks for a sonde
                Text(
                    (scan.current?.let { "${scan.status} · ${formatMhz(it.freq, 3)}" } ?: if (scan.window > 0) tr("{0} · Fenster {1} von {2}", scan.status, scan.window, scan.windows) else scan.status) +
                        if (undecoded > 0) " · " + trCount(undecoded, N("{0} nicht dekodiert||Einzahl"), N("{0} nicht dekodiert"), countCarriers(undecoded)) else "",
                    color = if (scan.current != null) Good else TextMain, fontSize = Type.Label,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
                )
            }
            SkippedChannels(scan, { Radio.sondeScanner.releaseSkipped() }, Modifier.padding(horizontal = 16.dp))
    }) {
            val scaffold = rememberBottomSheetScaffoldState()
            BottomSheetScaffold(
                scaffoldState = scaffold,
                modifier = Modifier.weight(1f).padding(top = 6.dp),
                sheetPeekHeight = peek,
                sheetContainerColor = Surface1,
                containerColor = Bg,
                sheetContent = {
                    Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 12.dp)) {
                        if (sel == null) {
                            Text(
                                if (scan.running) tr("Sucht 400–406 MHz und hält bei der ersten Sonde. Starts meist 30–45 min vor 0 und 12 Uhr UTC.")
                                else if (active) tr("Warte auf eine Sonde … Frequenz unbekannt? „Suchen“ geht 400–406 MHz durch. Starts meist 30–45 min vor 0 und 12 Uhr UTC.")
                                else tr("„Suchen“ findet die Sonde selbst, oder Frequenz oben eingeben. Antenne ca. 17 cm senkrecht."),
                                fontSize = Type.Label, color = TextDim,
                            )
                        } else {
                            SondeDetail(sel)
                        }
                        LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(sondes, key = { it.serial }) { s ->
                                Surface(
                                    selected = s.serial == sel?.serial,  // announced, not only drawn
                                    onClick = {
                                        selected = s.serial
                                        if (s.lat != null && s.lon != null) { focus = s.lat to s.lon; focusKey++ }
                                    },
                                    color = if (s.serial == sel?.serial) Selected else Surface2, border = selectedBorder(s.serial == sel?.serial),
                                    shape = RoundedCornerShape(Corner.M),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(s.serial.ifEmpty { tr("Seriennummer folgt") }, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 8.dp))
                                        Text(s.type, color = TextDim, fontSize = Type.Label, modifier = Modifier.weight(1f))
                                        Text(s.altM?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%,.0f m", it) } ?: tr("ohne Position"), fontSize = Type.Label)
                                    }
                                }
                            }
                            // what the search found: tap to tune. Carriers without frames are other sonde types or interference
                            if (scan.hits.isNotEmpty()) {
                                item(key = "hits") {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        SectionTitle(tr("Gefundene Frequenzen ({0})", scan.hits.size), Modifier.weight(1f))
                                        if (!scan.running) TextButton(onClick = { Radio.sondeScanner.clearHits() }) { Text(tr("Liste leeren")) }
                                    }
                                }
                                items(scan.hits, key = { "hit-${it.freq}" }) { h ->
                                    Surface(
                                        selected = h.freq == freq,  // announced, not only drawn
                                        onClick = { Radio.setSondeFreq(h.freq) },
                                        color = if (h.freq == freq) Selected else Surface2, border = selectedBorder(h.freq == freq),
                                        shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text(formatMhz(h.freq, 3), fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                            Text(
                                                tr(
                                                    "{0} · zuletzt {1}",
                                                    if (h.unverified) tr("Träger, nicht dekodiert")
                                                    // found beside the raster frequency: sonde or stick off frequency
                                                    else tr("Sonde") + if (kotlin.math.abs(h.offsetHz) >= 500) String.format(app.pocketspectra.i18n.I18n.locale, " %+.1f kHz", h.offsetHz / 1000f) else "",
                                                    SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale).format(Date(h.lastSeen)),
                                                ),
                                                color = if (h.unverified) TextDim else Good, fontSize = Type.Caption, maxLines = 1, softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
            ) { pad ->
                Box(Modifier.fillMaxSize().padding(bottom = pad.calculateBottomPadding())) {
                    AircraftMap(
                        Modifier.matchParentSize(), emptyList(), emptyMap(), Radio.sonde.home, null,
                        onSelect = { }, offlineMaps = offline, focus = focus, focusKey = focusKey,
                        extra = layer, rings = intArrayOf(50, 100, 200),
                    )
                    MapButtons(offline.size, onMaps = { mapsSheet = true }) { focus = it; focusKey++ }
                }
            }
    }
    if (mapsSheet) OfflineMapsSheet { mapsSheet = false }
    // radiosondes send between 400 and 406.1 MHz: the dialog says so instead of ignoring the input
    if (keypad) FrequencyKeypadDialog(freq, onDismiss = { keypad = false }, range = 400_000_000L..406_100_000L) {
        keypad = false
        Radio.setSondeFreq(it)
    }
}

/** Values of the selected sonde. */
@Composable
private fun SondeDetail(s: Sonde) {
    Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                listOfNotNull(
                    s.type,
                    s.serial.ifEmpty { null },
                    s.altM?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%,.0f m", it) },
                    s.climb?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%+.1f m/s", it) },
                ).joinToString(" · "),
                fontWeight = FontWeight.Bold, maxLines = 1,
            )
            Text(
                listOfNotNull(
                    if (s.descending) tr("fällt") else if ((s.climb ?: 0.0) > 1) tr("steigt") else null,
                    s.speed?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km/h", it * 3.6) },
                    s.course?.let { tr("nach {0}°", it) },
                    s.distanceKm?.let { String.format(app.pocketspectra.i18n.I18n.locale, tr("%.1f km entfernt"), it) },
                    s.sats?.let { countOf(it, tr("Satellit"), tr("Satelliten")) },  // M20 and DFM-06 do not send them
                    s.batteryV?.let { String.format(app.pocketspectra.i18n.I18n.locale, tr("Batterie %.1f V"), it) },
                    tr("zuletzt ") + SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale).format(Date(s.lastSeen)),
                ).joinToString(" · "),
                color = TextDim, fontSize = Type.Caption, maxLines = 2,
            )
            if (s.landing != null) {
                Text(
                    tr("Landung ca. in {0} min", s.landingMin ?: 0) + (Radio.sonde.home?.let { h ->
                        String.format(app.pocketspectra.i18n.I18n.locale, tr(", %.0f km von dir"), app.pocketspectra.sdr.AprsParser.distKm(h.first, h.second, s.landing.first, s.landing.second))
                    } ?: "") + tr(" (grob, ohne Gelände)"),
                    color = Warn, fontSize = Type.Caption,
                )
            }
        }
    }
}

/** Sondes as balloons with label, flight path and the predicted landing point. */
private class SondeOverlay(private val density: Float) : Overlay() {
    var sondes: List<Sonde> = emptyList()
    var tracks: Map<String, List<Pair<Double, Double>>> = emptyMap()
    var selected: String? = null
    var onSelect: (String?) -> Unit = {}
    private val pt = Point()
    private val pt2 = Point()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF1B2330.toInt(); strokeWidth = 1.2f * density }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 2f * density }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = Warn.toArgb()
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8 * density, 6 * density), 0f)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * density; color = 0xFF1B2330.toInt(); isFakeBoldText = true }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11 * density; color = 0xE6FFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 3 * density; isFakeBoldText = true
    }

    @Deprecated("osmdroid API")
    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = mv.projection
        for ((serial, t) in tracks) {
            if (t.size < 2) continue
            trackPaint.color = if (serial == selected) 0xFFE8590C.toInt() else 0xAA4DABF7.toInt()
            val p = Path()
            t.forEachIndexed { i, (la, lo) ->
                proj.toPixels(GeoPoint(la, lo), pt)
                if (i == 0) p.moveTo(pt.x.toFloat(), pt.y.toFloat()) else p.lineTo(pt.x.toFloat(), pt.y.toFloat())
            }
            c.drawPath(p, trackPaint)
        }
        for (s in sondes) {
            val lat = s.lat ?: continue
            val lon = s.lon ?: continue
            proj.toPixels(GeoPoint(lat, lon), pt)
            s.landing?.let { (la, lo) ->
                proj.toPixels(GeoPoint(la, lo), pt2)
                c.drawLine(pt.x.toFloat(), pt.y.toFloat(), pt2.x.toFloat(), pt2.y.toFloat(), dash)
                fill.color = Warn.toArgb()
                val r = 6 * density
                c.drawLine(pt2.x - r, pt2.y - r, pt2.x + r, pt2.y + r, dash)
                c.drawLine(pt2.x - r, pt2.y + r, pt2.x + r, pt2.y - r, dash)
            }
            val isSel = s.serial == selected
            fill.color = if (isSel) Warn.toArgb() else 0xFF4DABF7.toInt()
            val r = (if (isSel) 8f else 6f) * density
            c.drawCircle(pt.x.toFloat(), pt.y - r, r, fill)
            c.drawCircle(pt.x.toFloat(), pt.y - r, r, outline)
            val label = listOf(s.type, s.serial).filter { it.isNotEmpty() }.joinToString(" ") + (s.altM?.let { String.format(app.pocketspectra.i18n.I18n.locale, " %,.0f m", it) } ?: "")
            c.drawText(label, pt.x + r + 3 * density, pt.y - r + 4 * density, halo)
            c.drawText(label, pt.x + r + 3 * density, pt.y - r + 4 * density, text)
        }
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mv: MapView): Boolean {
        val proj = mv.projection
        var best: Sonde? = null
        var bestD = 32 * density
        for (s in sondes) {
            val lat = s.lat ?: continue
            val lon = s.lon ?: continue  // a position is used only whole
            proj.toPixels(GeoPoint(lat, lon), pt)
            val d = hypot(pt.x - e.x, pt.y - e.y)
            if (d < bestD) { bestD = d; best = s }
        }
        if (best != null) onSelect(best.serial)
        return best != null
    }
}
