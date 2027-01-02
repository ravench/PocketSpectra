// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

import app.pocketspectra.data.countPackets
import app.pocketspectra.data.countStations
import app.pocketspectra.data.localDecimal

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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.AprsStation
import app.pocketspectra.sdr.Ax25Frame
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

/**
 * APRS frequencies: Europe and North America on 2 m; 145.825 MHz is the packet digipeater of the
 * ISS and of other amateur satellites (AMSAT, "Live Digipeater Satellites",
 * amsat.org/live-digipeater-satellites: "ISS 145.825 MHz (1k2 AFSK/APRS)"); 432.500 MHz is the
 * APRS frequency on 70 cm in IARU Region 1 (IARU R1 UHF band plan 2020, read in the copy at
 * irts.ie/dnloads/IARU-R1-Bandplan-UHF-2020.pdf: "432.500 New APRS frequency"). CB channels 24 and
 * 25 (27.235/27.245 MHz) carry packet radio (1200 Bd AFSK) in Germany and Switzerland. Shortwave
 * (300 Bd, SSB; the middle between the tones): APRS on 30 m, "10.1476 MHz USB" with tones around
 * 1700 Hz, and Network 105 on 20 m, "14.105 MHz LSB" with 1600/1800 Hz (qsl.net/ww2bsa). Any other
 * frequency: the digital frame's frequency field.
 */
private val APRS_FREQS get() = listOf(
    144_800_000L to tr("144,800 (Europa)"), 144_390_000L to localDecimal("144,390 (USA)"),
    145_825_000L to tr("145,825 (ISS, Satelliten)"), 432_500_000L to tr("432,500 (70 cm)"),
    27_235_000L to localDecimal("27,235 (CB 24)"), 27_245_000L to localDecimal("27,245 (CB 25)"),
    10_149_300L to localDecimal("10,1493 (APRS 30 m)"), 14_103_300L to localDecimal("14,1033 (Network 105)"),
)

/** Speed for a usual frequency: 300 Bd below 24 MHz, elsewhere the one in use, 1200 Bd in place of 300. */
internal fun aprsBaudFor(hz: Long, baud: Int): Int = if (hz < app.pocketspectra.data.HF_BELOW_HZ) 300 else if (baud == 300) 1200 else baud

/**
 * APRS: amateur radio positions (cars, hikers, weather stations, digipeaters) on 144.800 MHz,
 * on the map with tracks and in a list with comment, path and distance.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AprsScreen() {
    val ctx = LocalContext.current
    val fn by Radio.function.collectAsState()
    val stations by Radio.aprs.stations.collectAsState()
    val tracks by Radio.aprs.tracks.collectAsState()
    val packets by Radio.aprs.packets.collectAsState()
    val freq by Radio.aprsFreq.collectAsState()
    val baud by Radio.aprsBaud.collectAsState()
    val frames by Radio.aprs.frames.collectAsState()
    val paused by Radio.aprs.paused.collectAsState()
    var monitor by rememberSaveable { mutableStateOf(false) }  // list below the map: stations or packets
    val offline by Radio.offlineMaps.installed.collectAsState()
    val active = fn == Function.APRS
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var mapsSheet by rememberSaveable { mutableStateOf(false) }
    var focusKey by remember { mutableIntStateOf(0) }
    var focus by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val layer = remember { AprsOverlay(ctx.resources.displayMetrics.density) }
    val sel = stations.firstOrNull { it.call == selected }
    layer.stations = stations
    layer.tracks = tracks
    layer.selected = selected
    layer.onSelect = { selected = it }

    // the location is only used for the distance; without permission APRS works too
    // the map starts at the first station heard (instead of the home position)
    val firstPos = stations.firstOrNull { it.lat != null && it.lon != null }
    androidx.compose.runtime.LaunchedEffect(firstPos != null) {
        if (firstPos != null && focus == null) { focus = firstPos.lat!! to firstPos.lon!!; focusKey++ }
    }
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Radio.startAprs() }
    fun start() {
        val granted = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (granted) Radio.startAprs() else locLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    val sheetUp by MapSheet.expanded
    val peek = if (sel != null) mapSheetPeek(true) + 28.dp else 104.dp
    MapBelowHeader(peek + MapMinHeight, header = {
            if (!sheetUp) Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BigActionButton(if (active) tr("Stopp") else tr("Empfang starten"), active, onClick = { if (active) Radio.stop() else start() })
                Text(
                    if (active) "${countStations(stations.size)} · ${countPackets(packets)}" else tr("APRS · Amateurfunk-Positionen"),
                    fontWeight = FontWeight.SemiBold, fontSize = Type.Lead, maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
            }
            // one row for frequency and speed: the map gets the height (1200 Bd AFSK on 2 m and the
            // ISS, 9600 Bd FSK G3RUH on 70 cm and satellites)
            if (!sheetUp) ScrollRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                APRS_FREQS.forEach { (hz, label) ->
                FilterChip(selected = freq == hz, modifier = Modifier.keepVisible(freq == hz), onClick = { Radio.setAprsChannel(hz, aprsBaudFor(hz, baud)) }, label = { Text(label, fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                }
                Text("·", color = TextDim)
            listOf(300, 1200, 9600).forEach { b ->
                    FilterChip(selected = baud == b, onClick = { Radio.setAprsBaud(b) }, label = { Text("$b Bd", fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                }
            }
    }) {
            // like the ADS-B map: closed only the count and the list switch, a chosen station its summary
            MapWithList(
                peek = peek,
                list = { panel, open, toggle ->
                    // what the list shows: the stations (APRS) or every packet heard
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !monitor, onClick = { monitor = false }, label = { Text(tr("Stationen"), fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                        FilterChip(selected = monitor, onClick = { monitor = true }, label = { Text(tr("Pakete"), fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                        Spacer(Modifier.weight(1f))
                        if (monitor) {
                            TextButton(onClick = { Radio.aprs.setPaused(!paused) }) { Text(if (paused) tr("Fortsetzen") else tr("Pause"), maxLines = 1, softWrap = false) }
                            if (frames.isNotEmpty()) IconButton(onClick = { Radio.aprs.clearFrames() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) }
                        } else if (sel != null) TextButton(onClick = { selected = null }) { Text(tr("Schließen")) }
                        if (!panel) IconButton(onClick = toggle) {
                            Icon(
                                if (open) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                                if (open) tr("Liste einklappen") else tr("Liste und Details aufklappen"),
                            )
                        }
                    }
                    if (monitor) {
                        PacketMonitor(frames, paused, active, baud)
                        return@MapWithList
                    }
                    if (sel != null) StationDetail(sel)
                    Text(
                        if (stations.isEmpty()) (if (active) tr("Warte auf Stationen … Antenne ca. 50 cm senkrecht") else tr("Empfang starten, um Stationen zu sehen"))
                        else tr("{0} · zuletzt gehört zuerst", countStations(stations.size)),
                        fontSize = Type.Label, color = TextDim,
                    )
                    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(stations, key = { it.call }) { s ->
                            Surface(
                                selected = s.call == selected,  // announced, not only drawn
                                onClick = {
                                    selected = s.call
                                    if (s.lat != null && s.lon != null) { focus = s.lat to s.lon; focusKey++ }
                                },
                                color = if (s.call == selected) Selected else Surface2, border = selectedBorder(s.call == selected),
                                shape = RoundedCornerShape(Corner.M),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(s.call, fontWeight = FontWeight.Bold, maxLines = 1)
                                        Text(
                                            listOfNotNull(s.kind, s.comment.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty { "–" },
                                            color = TextDim, fontSize = Type.Hint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(SimpleDateFormat("HH:mm", app.pocketspectra.i18n.I18n.locale).format(Date(s.lastSeen)), fontSize = Type.Label)
                                        Text(
                                            s.distanceKm?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km", it) } ?: if (s.lat == null) tr("ohne Position") else "",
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
                    Modifier.matchParentSize(), emptyList(), emptyMap(), Radio.aprs.home, null,
                    onSelect = { if (it == null) selected = null }, offlineMaps = offline, focus = focus, focusKey = focusKey,
                    extra = layer, rings = intArrayOf(25, 50, 100),
                )
                MapButtons(offline.size, onMaps = { mapsSheet = true }) { focus = it; focusKey++ }
            }
    }
    if (mapsSheet) OfflineMapsSheet { mapsSheet = false }
}

/**
 * Packet monitor: every AX.25 frame heard, newest first, with pause and clear. At 1200 Bd the
 * decoder reports APRS frames (UI) and frames with FX.25 or IL2P only; at 9600 Bd every frame type.
 */
@Composable
internal fun PacketMonitor(frames: List<Ax25Frame>, paused: Boolean, active: Boolean, baud: Int) {
    Text(
        when {
            paused -> tr("{0} · angehalten", countPackets(frames.size))
            frames.isNotEmpty() -> tr("{0} · neueste zuerst", countPackets(frames.size))
            active -> tr("Warte auf Pakete …")
            else -> tr("Empfang starten, um Pakete zu sehen")
        },
        fontSize = Type.Label, color = TextDim,
    )
    if (baud == 1200) Text(tr("1200 Bd zeigt nur APRS-Pakete (UI) und alles mit FX.25 oder IL2P; 9600 Bd alle Rahmenarten."), fontSize = Type.Hint, color = TextDim)
    val clock = remember { SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale) }
    LazyColumn(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(frames, key = { it.id }) { f ->
            Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${f.source} > ${f.dest}", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(f.summary, fontSize = Type.Label, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                    }
                    Text(
                        listOfNotNull(
                            clock.format(Date(f.time)),
                            f.path.takeIf { it.isNotEmpty() }?.let { tr("über {0}", it) },
                            "${f.baud} Bd",
                            f.fec,
                            if (f.fixed > 0) trCount(f.fixed, N("{0} Byte korrigiert"), N("{0} Bytes korrigiert"), f.fixed) else null,
                            f.pidText,
                            trCount(f.info.size, N("{0} Byte"), N("{0} Bytes"), f.info.size),
                        ).joinToString(" · "),
                        color = TextDim, fontSize = Type.Hint, maxLines = 2,
                    )
                    if (f.info.isNotEmpty()) Text(f.text, fontSize = Type.Label, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Details of the selected station. */
@Composable
private fun StationDetail(s: AprsStation) {
    Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(listOfNotNull(s.call, s.kind).joinToString(" · "), fontWeight = FontWeight.Bold, maxLines = 1)
            if (s.comment.isNotBlank()) Text(s.comment, fontSize = Type.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    s.speedKmh?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km/h", it) },
                    s.course?.let { "$it°" },
                    s.altitudeM?.let { tr("{0} m Höhe", it) },
                    s.distanceKm?.let { String.format(app.pocketspectra.i18n.I18n.locale, tr("%.1f km entfernt"), it) },
                    countPackets(s.packets),
                    s.path.takeIf { it.isNotBlank() }?.let { tr("über {0}", it) },
                ).joinToString(" · "),
                color = TextDim, fontSize = Type.Caption, maxLines = 2,
            )
        }
    }
}

/** Colour by kind: moving (vehicles) orange, weather blue, digipeaters/gateways green, others teal. */
internal fun stationColor(s: AprsStation): Int = when (s.symbol) {
    '>', '<', 'k', 'u', 'v', 'j', 'R', 'U', 'b', '[', '^', '\'', 'X', 's', 'Y', 'O', 'a', 'f', '!' -> 0xFFF08C00.toInt()
    '_' -> 0xFF4DABF7.toInt()
    '#', '&', 'r', '`' -> 0xFF51CF66.toInt()
    else -> Accent.toArgb()
}

/** Stations as dots with call sign, tracks of moving stations. */
internal class AprsOverlay(private val density: Float) : Overlay() {
    var stations: List<AprsStation> = emptyList()
    var tracks: Map<String, List<Pair<Double, Double>>> = emptyMap()
    var selected: String? = null
    var onSelect: (String?) -> Unit = {}
    private val pt = Point()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF1B2330.toInt(); strokeWidth = 1.2f * density }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * density; color = 0xFF1B2330.toInt(); isFakeBoldText = true }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11 * density; color = 0xE6FFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 3 * density; isFakeBoldText = true
    }

    @Deprecated("osmdroid API")
    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = mv.projection
        for ((call, t) in tracks) {
            if (t.size < 2) continue
            val isSel = call == selected
            trackPaint.color = if (isSel) 0xFFE8590C.toInt() else 0x88F08C00.toInt()
            trackPaint.strokeWidth = (if (isSel) 2.5f else 1.5f) * density
            val p = Path()
            t.forEachIndexed { i, (la, lo) ->
                proj.toPixels(GeoPoint(la, lo), pt)
                if (i == 0) p.moveTo(pt.x.toFloat(), pt.y.toFloat()) else p.lineTo(pt.x.toFloat(), pt.y.toFloat())
            }
            c.drawPath(p, trackPaint)
        }
        val zoom = mv.zoomLevelDouble
        for (s in stations.sortedBy { it.call == selected }) {
            val lat = s.lat ?: continue
            val lon = s.lon ?: continue
            proj.toPixels(GeoPoint(lat, lon), pt)
            val isSel = s.call == selected
            fill.color = if (isSel) Warn.toArgb() else stationColor(s)
            val r = (if (isSel) 7f else 5f) * density
            if (s.isObject) {
                c.drawRect(pt.x - r, pt.y - r, pt.x + r, pt.y + r, fill)
                c.drawRect(pt.x - r, pt.y - r, pt.x + r, pt.y + r, outline)
            } else {
                c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), r, fill)
                c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), r, outline)
            }
            if (zoom >= 9 || isSel) {
                val x = pt.x + r + 3 * density
                c.drawText(s.call, x, pt.y + 4 * density, halo)
                c.drawText(s.call, x, pt.y + 4 * density, text)
            }
        }
    }

    /** Selects the station nearest to the tap. */
    override fun onSingleTapConfirmed(e: MotionEvent, mv: MapView): Boolean {
        val proj = mv.projection
        var best: AprsStation? = null
        var bestD = 32 * density
        for (s in stations) {
            val lat = s.lat ?: continue
            val lon = s.lon ?: continue  // a position is used only whole
            proj.toPixels(GeoPoint(lat, lon), pt)
            val d = hypot(pt.x - e.x, pt.y - e.y)
            if (d < bestD) { bestD = d; best = s }
        }
        if (best != null) onSelect(best.call)
        return best != null
    }
}
