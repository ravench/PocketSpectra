// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.OfflineBaseMap
import app.pocketspectra.data.isOnline
import app.pocketspectra.data.offlineMapLabel
import app.pocketspectra.data.osmCredit
import app.pocketspectra.data.tileUrl
import app.pocketspectra.data.validTileServer
import app.pocketspectra.sdr.Aircraft
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import org.jetbrains.skia.Image as SkImage

/**
 * Linux: OpenStreetMap tiles (cached in ~/.cache/pocketspectra/tiles, at most 2 requests at a
 * time as the tile policy asks) with the same layers as on Android; drag to move, mouse wheel to
 * zoom, click to select. Without internet the built-in base map is drawn.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AircraftMap(
    modifier: Modifier,
    aircraft: List<Aircraft>,
    tracks: Map<String, List<Pair<Double, Double>>>,
    home: Pair<Double, Double>?,
    selected: String?,
    onSelect: (String?) -> Unit,
    offlineMaps: List<java.io.File> = emptyList(),
    focus: Pair<Double, Double>? = null,
    focusKey: Int = 0,
    extra: Overlay? = null,
    rings: IntArray = intArrayOf(50, 100, 200),
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val overlay = remember { AircraftOverlay(density) }
    val base = remember { BaseMapOverlay(density) }
    val tiles = remember { TileCache(app.pocketspectra.sdr.Radio.prefs.tileServer) }
    var zoom by remember { mutableStateOf(8.0) }
    var center by remember { mutableStateOf(MapView.worldPx(51.0, 10.0, 8.0)) }   // world pixels at [zoom]
    var size by remember { mutableStateOf(IntSize.Zero) }
    val me by OwnPosition.fix.collectAsState()
    var online by remember { mutableStateOf(true) }
    var redraw by remember { mutableIntStateOf(0) }
    val state = remember { object { var centered = false; var focusKey = 0 } }
    tiles.onLoaded = { redraw++ }

    overlay.aircraft = aircraft; overlay.tracks = tracks; overlay.home = home; overlay.me = me
    overlay.rings = rings; overlay.selected = selected; overlay.onSelect = onSelect

    LaunchedEffect(Unit) {
        base.data = withContext(Dispatchers.IO) { OfflineBaseMap.get(ctx) }
        while (true) {
            online = isOnline(ctx) && tiles.reachable
            base.show = !online
            redraw++
            delay(10_000)
        }
    }
    fun centerOn(lat: Double, lon: Double) { center = MapView.worldPx(lat, lon, zoom) }
    if (focus != null && focusKey != state.focusKey) { state.focusKey = focusKey; centerOn(focus.first, focus.second) }
    if (!state.centered) {
        val c = home ?: aircraft.firstOrNull { it.lat != null && it.lon != null }?.let { it.lat!! to it.lon!! }
        if (c != null) { centerOn(c.first, c.second); state.centered = true }
    }

    fun mapView(): MapView {
        val ox = center.first - size.width / 2.0
        val oy = center.second - size.height / 2.0
        val nw = MapView.geo(ox, oy, zoom)
        val se = MapView.geo(ox + size.width, oy + size.height, zoom)
        return MapView(zoom, Projection(zoom, ox, oy), BoundingBox(nw.latitude, se.longitude, se.latitude, nw.longitude))
    }

    Box(modifier.background(Color(0xFFF2EFE9))) {
        Canvas(
            Modifier.matchParentSize()
                .pointerInput(Unit) { detectDragGestures(onDragStart = { OwnPosition.userMoved() }) { ch, d -> ch.consume(); center = (center.first - d.x) to (center.second - d.y) } }
                .pointerInput(Unit) {
                    detectTapGestures { p ->
                        val mv = mapView()
                        val e = MotionEvent(p.x, p.y)
                        val handled = (extra?.onSingleTapConfirmed(e, mv) ?: false) || overlay.onSingleTapConfirmed(e, mv)
                        if (!handled) onSelect(null)
                    }
                }
                .onPointerEvent(PointerEventType.Scroll) { ev ->
                    val ch = ev.changes.first()
                    val dz = if (ch.scrollDelta.y < 0) 0.5 else -0.5
                    val nz = (zoom + dz).coerceIn(3.0, 18.0)
                    if (nz != zoom) {
                        OwnPosition.userMoved()
                        // keep the point under the mouse in place
                        val px = ch.position
                        val wx = center.first - size.width / 2.0 + px.x
                        val wy = center.second - size.height / 2.0 + px.y
                        val f = 2.0.pow(nz - zoom)
                        center = (wx * f - px.x + size.width / 2.0) to (wy * f - px.y + size.height / 2.0)
                        zoom = nz
                    }
                },
        ) {
            redraw
            size = IntSize(this.size.width.roundToInt(), this.size.height.roundToInt())
            val z = floor(zoom).toInt().coerceIn(0, 19)
            val scale = 2.0.pow(zoom - z)   // tiles of level z drawn at fractional zoom
            val tilePx = 256.0 * scale
            val ox = center.first - this.size.width / 2.0
            val oy = center.second - this.size.height / 2.0
            if (online) {
                val n = 1 shl z
                val x0 = floor(ox / tilePx).toInt(); val x1 = floor((ox + this.size.width) / tilePx).toInt()
                val y0 = floor(oy / tilePx).toInt().coerceAtLeast(0); val y1 = floor((oy + this.size.height) / tilePx).toInt().coerceAtMost(n - 1)
                for (ty in y0..y1) for (tx in x0..x1) {
                    val img = tiles.get(z, ((tx % n) + n) % n, ty) ?: continue
                    drawImage(
                        img, dstOffset = IntOffset((tx * tilePx - ox).roundToInt(), (ty * tilePx - oy).roundToInt()),
                        dstSize = IntSize(tilePx.roundToInt() + 1, tilePx.roundToInt() + 1),
                    )
                }
            }
            val mv = mapView()
            drawIntoCanvas { c ->
                val ac = android.graphics.Canvas(c.nativeCanvas)
                @Suppress("DEPRECATION") base.draw(ac, mv, false)
                @Suppress("DEPRECATION") overlay.draw(ac, mv, false)
                @Suppress("DEPRECATION") extra?.draw(ac, mv, false)
            }
        }
        Text(
            if (online) osmCredit() else offlineMapLabel(),
            fontSize = Type.Hint, color = TextDim,
            modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).background(Bg.copy(alpha = 0.75f), RoundedCornerShape(Corner.S)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** Map tiles from the server in the settings (else tile.openstreetmap.org), on disk and in memory. */
private class TileCache(server: String) {
    private val template = if (validTileServer(server)) server else "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    private val dir = File(android.content.Context.cache, "tiles/" + Integer.toHexString(template.hashCode())).apply { mkdirs() }
    private val mem = object : LinkedHashMap<String, ImageBitmap>(256, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 300
    }
    private val loading = ConcurrentHashMap.newKeySet<String>()
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "tiles").apply { isDaemon = true } }
    @Volatile var onLoaded: () -> Unit = {}
    @Volatile var reachable = true

    fun get(z: Int, x: Int, y: Int): ImageBitmap? {
        val key = "$z/$x/$y"
        synchronized(mem) { mem[key]?.let { return it } }
        if (loading.add(key)) pool.execute {
            val f = File(dir, "$key.png")
            val bytes = runCatching {
                if (f.exists() && System.currentTimeMillis() - f.lastModified() < 30L * 86_400_000) f.readBytes()
                else {
                    val c = java.net.URI(tileUrl(template, z, x, y)).toURL().openConnection()
                    c.setRequestProperty("User-Agent", "PocketSpectra-Linux")
                    c.connectTimeout = 8000; c.readTimeout = 12000
                    c.getInputStream().use { it.readBytes() }.also { f.parentFile.mkdirs(); f.writeBytes(it); reachable = true }
                }
            }.onFailure { if (!f.exists()) reachable = false }.getOrNull() ?: f.takeIf { it.exists() }?.readBytes()
            val img = bytes?.let { runCatching { SkImage.makeFromEncoded(it).toComposeImageBitmap() }.getOrNull() }
            if (img != null) synchronized(mem) { mem[key] = img }
            loading.remove(key)
            if (img != null) onLoaded()
        }
        return null
    }
}
