// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.pocketspectra.data.OfflineBaseMap
import app.pocketspectra.data.isOnline
import app.pocketspectra.data.tileUrl
import app.pocketspectra.data.validTileServer
import app.pocketspectra.sdr.Aircraft
import app.pocketspectra.sdr.AircraftInfo
import app.pocketspectra.sdr.RouteInfo
import coil.compose.AsyncImage
import java.io.File
import java.util.Locale
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Overlay

/** OpenStreetMap with all aircraft; tap one to select it. */
@android.annotation.SuppressLint("ClickableViewAccessibility")  // the touch listener only watches, the map handles the touch
@Composable
fun AircraftMap(
    modifier: Modifier,
    aircraft: List<Aircraft>,
    tracks: Map<String, List<Pair<Double, Double>>>,
    home: Pair<Double, Double>?,
    selected: String?,
    onSelect: (String?) -> Unit,
    offlineMaps: List<java.io.File> = emptyList(),
    focus: Pair<Double, Double>? = null,      // centre the map here when [focusKey] changes
    focusKey: Int = 0,
    extra: Overlay? = null,                   // further layer above the aircraft (ships)
    rings: IntArray = intArrayOf(50, 100, 200),
) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val overlay = remember { AircraftOverlay(ctx.resources.displayMetrics.density) }
    val base = remember { BaseMapOverlay(ctx.resources.displayMetrics.density) }
    val state = remember { object { var centered = false; var focusKey = 0 } }
    val me by OwnPosition.fix.collectAsState()
    var online by remember { mutableStateOf(isOnline(ctx)) }
    var mode by remember { mutableStateOf("") }
    val tiles = remember { onlineTiles(app.pocketspectra.sdr.Radio.prefs.tileServer) }
    val map = remember {
        configureOsmdroid(ctx)
        MapView(ctx).apply {
            setTileSource(tiles)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            minZoomLevel = 3.0
            maxZoomLevel = 16.0
            isTilesScaledToDpi = true
            controller.setZoom(8.0)
            controller.setCenter(GeoPoint(51.0, 10.0))
            // normal light street map; missing tiles stay transparent so the built-in base map shows
            overlayManager.tilesOverlay.loadingBackgroundColor = android.graphics.Color.TRANSPARENT
            overlayManager.tilesOverlay.loadingLineColor = android.graphics.Color.TRANSPARENT
            setBackgroundColor(0xFFF2EFE9.toInt())
            overlays.add(base)
            overlays.add(overlay)
            extra?.let { overlays.add(it) }
            overlays.add(CopyrightOverlay(ctx).apply { setTextColor(0xFFB0B8C0.toInt()) })
            // the user's own pans and pinches (not the app's animateTo/setCenter): a late fix of
            // the own-position button then only moves the dot
            val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
            var downX = 0f; var downY = 0f; var moved = false
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; moved = false }
                    MotionEvent.ACTION_POINTER_DOWN -> if (!moved) { moved = true; OwnPosition.userMoved() }
                    MotionEvent.ACTION_MOVE -> if (!moved && hypot(e.x - downX, e.y - downY) > slop) { moved = true; OwnPosition.userMoved() }
                }
                false
            }
        }
    }
    // built-in base map (loaded once in the background) and online/offline switching
    LaunchedEffect(Unit) {
        base.data = withContext(Dispatchers.IO) { OfflineBaseMap.get(ctx) }
        map.invalidate()
        while (true) {
            online = isOnline(ctx)
            delay(10_000)
        }
    }
    // tile source: offline street map (Mapsforge) when there is no internet, else OSM tiles
    LaunchedEffect(online, offlineMaps) {
        val useOffline = offlineMaps.isNotEmpty() && !online
        if (useOffline) {
            runCatching {
                val src = org.osmdroid.mapsforge.MapsForgeTileSource.createFromFiles(offlineMaps.toTypedArray())
                map.setTileProvider(
                    org.osmdroid.mapsforge.MapsForgeTileProvider(org.osmdroid.tileprovider.util.SimpleRegisterReceiver(ctx), src, null),
                )
            }.onFailure { app.pocketspectra.AppLog.w("Offline-Karte nicht lesbar: ${it.message}") }
        } else {
            map.setTileProvider(org.osmdroid.tileprovider.MapTileProviderBasic(ctx, tiles))
            map.setUseDataConnection(online)
        }
        base.show = !online && offlineMaps.isEmpty()
        mode = when {
            online -> ""
            useOffline -> tr("Offline-Straßenkarte")
            else -> tr("Offline-Grundkarte (Straßenkarten unter „Karten“ laden)")
        }
        map.invalidate()
    }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        map.onResume()
        onDispose {
            lifecycle.removeObserver(obs)
            map.onPause()
        }
    }
    Box(modifier) {
    AndroidView(
        factory = { map },
        modifier = Modifier.matchParentSize(),
        update = { mv ->
            overlay.aircraft = aircraft
            overlay.tracks = tracks
            overlay.home = home
            overlay.me = me
            overlay.rings = rings
            overlay.selected = selected
            overlay.onSelect = onSelect
            if (focus != null && focusKey != state.focusKey) {
                state.focusKey = focusKey
                mv.controller.animateTo(GeoPoint(focus.first, focus.second))
            }
            if (!state.centered) {
                val c = home ?: aircraft.firstOrNull { it.lat != null && it.lon != null }?.let { it.lat!! to it.lon!! }
                if (c != null) {
                    mv.controller.setCenter(GeoPoint(c.first, c.second))
                    state.centered = true
                }
            }
            mv.invalidate()
        },
    )
        if (mode.isNotEmpty()) {
            Text(
                mode,
                fontSize = Type.Hint,
                color = TextDim,
                // end padding keeps the note clear of the "Karten" button in the top-right corner
                modifier = Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 8.dp, end = 104.dp).background(Bg.copy(alpha = 0.75f), RoundedCornerShape(Corner.S))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/** Online tiles: tile.openstreetmap.org, or the server from the settings (own cache folder per server). */
private fun onlineTiles(server: String): org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase {
    if (!validTileServer(server)) return TileSourceFactory.MAPNIK
    return object : org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase("tiles-" + Integer.toHexString(server.hashCode()), 0, 19, 256, ".png", arrayOf(server)) {
        override fun getTileURLString(i: Long) = tileUrl(server, MapTileIndex.getZoom(i), MapTileIndex.getX(i), MapTileIndex.getY(i))
    }
}

/** osmdroid setup: app user agent (OSM tile policy), tile cache in the app's cache folder (max 150 MB). */
private fun configureOsmdroid(ctx: Context) {
    val c = Configuration.getInstance()
    c.userAgentValue = "PocketSpectra-Android"   // OSM tile policy: identify the app
    val base = File(ctx.cacheDir, "osmdroid")
    c.osmdroidBasePath = base
    c.osmdroidTileCache = File(base, "tiles")
    c.tileFileSystemCacheMaxBytes = 150L * 1024 * 1024
    c.tileFileSystemCacheTrimBytes = 120L * 1024 * 1024
}
