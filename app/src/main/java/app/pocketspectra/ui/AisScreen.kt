// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import app.pocketspectra.data.countShips

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.AisParser
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.Ship
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlinx.coroutines.launch
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

/** AIS: ships on both maritime channels (161.975 / 162.025 MHz) on the map and in a list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AisScreen() {
    val ctx = LocalContext.current
    val fn by Radio.function.collectAsState()
    val ships by Radio.ais.ships.collectAsState()
    val tracks by Radio.ais.tracks.collectAsState()
    val rate by Radio.ais.rate.collectAsState()
    val offline by Radio.offlineMaps.installed.collectAsState()
    val active = fn == Function.AIS
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    var mapsSheet by rememberSaveable { mutableStateOf(false) }
    var focusKey by remember { mutableIntStateOf(0) }
    var focus by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val density = ctx.resources.displayMetrics.density
    val shipLayer = remember { ShipOverlay(density) }
    val sel = ships.firstOrNull { it.mmsi == selected }

    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Radio.startAis() }
    // the location is only used for the distance to the ships; without permission AIS still works
    fun start() {
        val granted = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (granted) Radio.startAis() else locLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    shipLayer.ships = ships
    shipLayer.tracks = tracks
    shipLayer.selected = selected
    shipLayer.onSelect = { selected = it }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BigActionButton(if (active) tr("Stopp") else tr("Empfang starten"), active, onClick = { if (active) Radio.stop() else start() })
            Text(
                if (active) countShips(ships.size) else tr("AIS · Schiffe"),
                fontWeight = FontWeight.SemiBold, fontSize = Type.Lead, maxLines = 1,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
        }
        Text(
            if (active) trCount(rate, N("{0} Meldung/min · 161,975 und 162,025 MHz"), N("{0} Meldungen/min · 161,975 und 162,025 MHz"), rate) else tr("161,975 / 162,025 MHz · Antenne ca. 46 cm senkrecht, möglichst hoch"),
            color = TextDim, fontSize = Type.Caption, maxLines = 1,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp),
        )
        val scaffold = rememberBottomSheetScaffoldState()
        val sheetScope = androidx.compose.runtime.rememberCoroutineScope()
        val expanded = scaffold.bottomSheetState.targetValue == androidx.compose.material3.SheetValue.Expanded
        BottomSheetScaffold(
            scaffoldState = scaffold,
            modifier = Modifier.weight(1f),
            sheetPeekHeight = mapSheetPeek(sel != null),
            sheetContainerColor = Surface1,
            containerColor = Bg,
            sheetContent = {
                Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (ships.isEmpty()) (if (active) tr("Warte auf Schiffe … (Reichweite meist 20–40 km)") else tr("Empfang starten, um Schiffe zu sehen"))
                            else countShips(ships.size),
                            fontSize = Type.Label, color = TextDim, modifier = Modifier.weight(1f),
                        )
                        if (sel != null) TextButton(onClick = { selected = null }) { Text(tr("Schließen")) }
                        androidx.compose.material3.IconButton(onClick = {
                            sheetScope.launch { if (expanded) scaffold.bottomSheetState.partialExpand() else scaffold.bottomSheetState.expand() }
                        }) {
                            androidx.compose.material3.Icon(
                                if (expanded) androidx.compose.material.icons.Icons.Default.KeyboardArrowDown else androidx.compose.material.icons.Icons.Default.KeyboardArrowUp,
                                if (expanded) tr("Liste einklappen") else tr("Liste und Details aufklappen"),
                            )
                        }
                    }
                    if (sel != null && !expanded) Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                            Text(sel.label, fontWeight = FontWeight.Bold, maxLines = 1)
                            // the hint keeps its room; the values give way with "…"
                            Row {
                                Text(
                                    listOfNotNull(
                                        kindName(sel),
                                        sel.sogKn?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.1f kn", it) },
                                        sel.destination?.let { "→ $it" },
                                        sel.distanceKm?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.1f km", it) },
                                    ).joinToString(" · "),
                                    color = TextDim, fontSize = Type.Caption, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Text(tr("  · Pfeil ▲ für Details"), color = TextDim, fontSize = Type.Caption, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (sel != null && expanded) item(key = "detail") { ShipDetail(sel, Modifier.padding(bottom = 8.dp)) }
                        items(ships, key = { it.mmsi }) { s ->
                            Surface(
                                selected = s.mmsi == selected,  // announced, not only drawn
                                onClick = {
                                    selected = s.mmsi
                                    if (s.lat != null && s.lon != null) { focus = s.lat to s.lon; focusKey++ }
                                },
                                color = if (s.mmsi == selected) Selected else Surface2, border = selectedBorder(s.mmsi == selected),
                                shape = RoundedCornerShape(Corner.M),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier.padding(end = 10.dp).size(10.dp)
                                            .background(androidx.compose.ui.graphics.Color(shipColor(s)), CircleShape),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(s.label, fontWeight = FontWeight.Bold, maxLines = 1)
                                        Text(
                                            listOfNotNull(kindName(s), AisParser.country(s.mmsi)).joinToString(" · "),
                                            color = TextDim, fontSize = Type.Hint, maxLines = 1,
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(s.sogKn?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.1f kn", it) } ?: "–", fontSize = Type.Label)
                                        Text(
                                            s.distanceKm?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.1f km", it) } ?: if (s.lat == null) tr("ohne Position") else "",
                                            color = TextDim, fontSize = Type.Hint,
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
                    Modifier.matchParentSize(), emptyList(), emptyMap(), Radio.ais.home, null,
                    onSelect = { if (it == null) selected = null }, offlineMaps = offline, focus = focus, focusKey = focusKey,
                    extra = shipLayer, rings = intArrayOf(10, 25, 50),
                )
                MapButtons(offline.size, onMaps = { mapsSheet = true }) { focus = it; focusKey++ }
            }
        }
    }
    if (mapsSheet) OfflineMapsSheet { mapsSheet = false }
}

/** German label for base stations, aids to navigation and SAR aircraft (null for ordinary ships). */
private fun kindName(s: Ship): String? = when (s.kind) {
    Ship.Kind.BASE -> tr("AIS-Landstation")
    Ship.Kind.AID -> tr("Seezeichen")
    Ship.Kind.SAR -> tr("SAR-Luftfahrzeug")
    Ship.Kind.SHIP -> AisParser.shipTypeName(s.shipType) ?: if (s.classB) tr("Klasse B (Sportboot u. a.)") else null
}

/** Symbol colour by ship type (cargo, tanker, passenger, fishing, ...). */
private fun shipColor(s: Ship): Int = when {
    s.status == 14 -> Bad.toArgb()
    s.kind == Ship.Kind.BASE -> 0xFF5D6D7E.toInt()
    s.kind == Ship.Kind.AID -> 0xFFD4AC0D.toInt()
    s.kind == Ship.Kind.SAR -> 0xFFE74C3C.toInt()
    else -> when (s.shipType) {
        in 70..79 -> 0xFF2E8B57.toInt()      // cargo
        in 80..89 -> 0xFFC0392B.toInt()      // tanker
        in 60..69 -> 0xFF2471A3.toInt()      // passenger
        30 -> 0xFFE67E22.toInt()             // fishing
        36, 37 -> 0xFF8E44AD.toInt()         // sailing / pleasure
        in 31..35, in 50..59 -> 0xFF16A085.toInt()  // tugs, pilots, authorities
        in 40..49 -> 0xFFF1C40F.toInt()      // high speed
        else -> 0xFF7F8C8D.toInt()
    }
}

/** Detail card of the selected ship: MMSI, call sign, IMO, speed, course, destination, draught, distance. */
@Composable
private fun ShipDetail(s: Ship, modifier: Modifier = Modifier) {
    Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(s.label, fontSize = Type.Heading, fontWeight = FontWeight.Bold)
            Text(
                listOfNotNull(kindName(s), AisParser.country(s.mmsi), AisParser.statusName(s.status)).joinToString(" · "),
                color = if (s.status == 14) Bad else TextDim, fontSize = Type.Caption,
            )
            val rows = listOfNotNull(
                "MMSI" to s.mmsi.toString(),
                s.callsign?.let { tr("Rufzeichen") to it },
                s.imo?.let { "IMO" to it.toString() },
                s.sogKn?.let { tr("Fahrt") to String.format(app.pocketspectra.i18n.I18n.locale, "%.1f kn (%.0f km/h)", it, it * 1.852) },
                s.cogDeg?.let { tr("Kurs") to String.format(app.pocketspectra.i18n.I18n.locale, "%.0f°", it) },
                s.headingDeg?.let { tr("Steuerkurs") to "$it°" },
                s.destination?.let { tr("Ziel") to it },
                s.eta?.let { tr("Ankunft (UTC)") to it },
                s.lengthM?.let { tr("Größe") to (if (s.widthM != null) "$it × ${s.widthM} m" else "$it m") },
                s.draughtM?.let { tr("Tiefgang") to String.format(app.pocketspectra.i18n.I18n.locale, "%.1f m", it) },
                s.distanceKm?.let { tr("Entfernung") to String.format(app.pocketspectra.i18n.I18n.locale, "%.1f km", it) },
                tr("Zuletzt") to SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale).format(Date(s.lastSeen)) + trCount(s.messages, N(" · {0} Meldung"), N(" · {0} Meldungen"), s.messages),
            )
            rows.forEach { (k, v) ->
                Row(Modifier.padding(top = 2.dp)) {
                    Text(k, color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(0.4f))
                    Text(v, fontSize = Type.Caption, modifier = Modifier.weight(0.6f))
                }
            }
        }
    }
}

/** Ships as hull symbols pointing along their course; stationary ones as dots. */
private class ShipOverlay(private val density: Float) : Overlay() {
    var ships: List<Ship> = emptyList()
    var tracks: Map<String, List<Pair<Double, Double>>> = emptyMap()
    var selected: Int? = null
    var onSelect: (Int?) -> Unit = {}
    private val pt = Point()
    private val hull = Path().apply {
        moveTo(0f, -1f); lineTo(0.45f, -0.2f); lineTo(0.45f, 0.9f); lineTo(-0.45f, 0.9f); lineTo(-0.45f, -0.2f); close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF1B2330.toInt() }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * density; color = 0xFF1B2330.toInt(); isFakeBoldText = true }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11 * density; color = 0xE6FFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 3 * density; isFakeBoldText = true
    }

    @Deprecated("osmdroid API")
    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = mv.projection
        val sel = selected?.toString()
        for ((id, t) in tracks) {
            if (t.size < 2) continue
            val isSel = id == sel
            trackPaint.color = if (isSel) 0xFFE8590C.toInt() else 0x55304050
            trackPaint.strokeWidth = (if (isSel) 2.5f else 1.2f) * density
            val p = Path()
            t.forEachIndexed { i, (la, lo) ->
                proj.toPixels(GeoPoint(la, lo), pt)
                if (i == 0) p.moveTo(pt.x.toFloat(), pt.y.toFloat()) else p.lineTo(pt.x.toFloat(), pt.y.toFloat())
            }
            c.drawPath(p, trackPaint)
        }
        val zoom = mv.zoomLevelDouble
        for (s in ships.sortedBy { it.mmsi == selected }) {
            val lat = s.lat ?: continue
            val lon = s.lon ?: continue
            proj.toPixels(GeoPoint(lat, lon), pt)
            val isSel = s.mmsi == selected
            fill.color = if (isSel) Warn.toArgb() else shipColor(s)
            val size = (if (isSel) 14f else 10f) * density
            val moving = (s.sogKn ?: 0.0) > 0.5 && (s.cogDeg != null || s.headingDeg != null)
            outline.strokeWidth = 1.2f * density
            when {
                s.kind == Ship.Kind.BASE -> {
                    c.drawRect(pt.x - size / 2, pt.y - size / 2, pt.x + size / 2, pt.y + size / 2, fill)
                    c.drawRect(pt.x - size / 2, pt.y - size / 2, pt.x + size / 2, pt.y + size / 2, outline)
                }
                moving -> {
                    c.save()
                    c.translate(pt.x.toFloat(), pt.y.toFloat())
                    c.rotate((s.headingDeg?.toDouble() ?: s.cogDeg ?: 0.0).toFloat())
                    c.scale(size, size)
                    outline.strokeWidth = 1.2f / size * density
                    c.drawPath(hull, fill)
                    c.drawPath(hull, outline)
                    c.restore()
                }
                else -> {
                    c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), size * 0.45f, fill)
                    c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), size * 0.45f, outline)
                }
            }
            if (zoom >= 11 || isSel) {
                val x = pt.x + size + 2 * density
                c.drawText(s.label, x, pt.y.toFloat(), halo)
                c.drawText(s.label, x, pt.y.toFloat(), text)
            }
        }
    }

    /** Selects the ship nearest to the tap. */
    override fun onSingleTapConfirmed(e: MotionEvent, mv: MapView): Boolean {
        val proj = mv.projection
        var best: Ship? = null
        var bestD = 32 * density
        for (s in ships) {
            val lat = s.lat ?: continue
            val lon = s.lon ?: continue  // a position is used only whole
            proj.toPixels(GeoPoint(lat, lon), pt)
            val d = hypot(pt.x - e.x, pt.y - e.y)
            if (d < bestD) { bestD = d; best = s }
        }
        if (best != null) onSelect(best.mmsi)
        return best != null
    }
}
