// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.view.MotionEvent
import androidx.compose.ui.graphics.toArgb
import app.pocketspectra.data.OfflineBaseMap
import app.pocketspectra.sdr.Aircraft
import kotlin.math.hypot
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

/** Built-in vector base map (coasts, borders, regions, cities, airports) for use without internet. */
internal class BaseMapOverlay(private val density: Float) : Overlay() {
    var data: OfflineBaseMap? = null
    var show = false
    private val gp = GeoPoint(0.0, 0.0)
    private val pt = Point()
    private val path = Path()
    private fun line(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; this.color = color; strokeWidth = w * density; strokeJoin = Paint.Join.ROUND
    }
    private val states = line(0xFFC9C2B8.toInt(), 0.8f)
    private val lakes = line(0xFF8DB3D6.toInt(), 1f)
    private val coast = line(0xFF5D93C2.toInt(), 1.4f)
    private val border = line(0xFF9A8FA6.toInt(), 1.4f)
    private val city = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * density; color = 0xFF3D4550.toInt() }
    private val airport = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10 * density; color = 0xFFB0620F.toInt(); isFakeBoldText = true }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Draws the base map as lines and labels; cities and airports appear by rank depending on the zoom level. */
    @Deprecated("osmdroid API")
    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow || !show) return
        val d = data ?: return
        val proj = mv.projection
        val bb = mv.boundingBox
        val zoom = mv.zoomLevelDouble
        fun layer(id: Int, paint: Paint) {
            path.reset()
            for (l in d.layers[id] ?: return) {
                if (l.maxLat < bb.latSouth || l.minLat > bb.latNorth || l.maxLon < bb.lonWest || l.minLon > bb.lonEast) continue
                val co = l.coords
                for (i in 0 until co.size / 2) {
                    gp.setCoords(co[2 * i].toDouble(), co[2 * i + 1].toDouble())
                    proj.toPixels(gp, pt)
                    if (i == 0) path.moveTo(pt.x.toFloat(), pt.y.toFloat()) else path.lineTo(pt.x.toFloat(), pt.y.toFloat())
                }
            }
            c.drawPath(path, paint)
        }
        if (zoom >= 5.5) layer(OfflineBaseMap.STATES_EU, states)
        layer(OfflineBaseMap.LAKES, lakes)
        layer(OfflineBaseMap.COAST_WORLD, coast)
        layer(OfflineBaseMap.COAST_EU, coast)
        layer(OfflineBaseMap.BORDER_WORLD, border)
        layer(OfflineBaseMap.BORDER_EU, border)
        val maxCityRank = when { zoom < 5.5 -> 0; zoom < 7.5 -> 1; else -> 2 }
        for (p in d.places) {
            if (p.lat < bb.latSouth || p.lat > bb.latNorth || p.lon < bb.lonWest || p.lon > bb.lonEast) continue
            if (p.airport) {
                if (zoom < 6 && p.rank > 0 || zoom < 5) continue
            } else if (p.rank > maxCityRank) continue
            gp.setCoords(p.lat, p.lon)
            proj.toPixels(gp, pt)
            dot.color = if (p.airport) airport.color else city.color
            c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 2 * density, dot)
            c.drawText(p.name, pt.x + 4 * density, pt.y - 3 * density, if (p.airport) airport else city)
        }
    }
}

/** Draws range rings, tracks and aircraft symbols; handles taps. */
internal class AircraftOverlay(private val density: Float) : Overlay() {
    var aircraft: List<Aircraft> = emptyList()
    var tracks: Map<String, List<Pair<Double, Double>>> = emptyMap()
    var home: Pair<Double, Double>? = null
    var me: app.pocketspectra.data.OwnFix? = null   // own position after a tap on the button (OwnPosition)
    var rings = intArrayOf(50, 100, 200)
    var selected: String? = null
    var onSelect: (String?) -> Unit = {}

    private val pt = Point()
    private val plane = Path().apply {
        // nose up, unit size ~1
        moveTo(0f, -1f); lineTo(0.12f, -0.55f); lineTo(0.12f, -0.2f); lineTo(0.95f, 0.25f); lineTo(0.95f, 0.4f)
        lineTo(0.12f, 0.15f); lineTo(0.1f, 0.65f); lineTo(0.38f, 0.85f); lineTo(0.38f, 0.98f); lineTo(0f, 0.88f)
        lineTo(-0.38f, 0.98f); lineTo(-0.38f, 0.85f); lineTo(-0.1f, 0.65f); lineTo(-0.12f, 0.15f); lineTo(-0.95f, 0.4f)
        lineTo(-0.95f, 0.25f); lineTo(-0.12f, -0.2f); lineTo(-0.12f, -0.55f); close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val meFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val meRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF1B2330.toInt() }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x99207068.toInt(); strokeWidth = 1.2f * density
        pathEffect = DashPathEffect(floatArrayOf(6 * density, 6 * density), 0f)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * density; color = 0xFF1B2330.toInt(); isFakeBoldText = true }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11 * density; color = 0xE6FFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 3 * density; isFakeBoldText = true
    }

    @Deprecated("osmdroid API")
    override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = mv.projection
        // receiver + range rings
        home?.let { (lat, lon) ->
            proj.toPixels(GeoPoint(lat, lon), pt)
            for (km in rings) {
                val r = proj.metersToPixels(km * 1000f, lat, mv.zoomLevelDouble)
                c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), r, ringPaint)
                c.drawText("$km km", pt.x + 4 * density, pt.y - r - 3 * density, halo)
                c.drawText("$km km", pt.x + 4 * density, pt.y - r - 3 * density, text)
            }
            fill.color = Accent.toArgb()
            c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 5 * density, fill)
        }
        // own position: blue dot with a white edge, the accuracy as a light circle around it
        // (only for a recent fix: an old one would claim a position that may be gone)
        me?.takeIf { ownFixFresh(it, System.currentTimeMillis()) }?.let { f ->
            proj.toPixels(GeoPoint(f.lat, f.lon), pt)
            val x = pt.x.toFloat(); val y = pt.y.toFloat()
            f.accuracyM?.let { acc ->
                val r = proj.metersToPixels(acc, f.lat, mv.zoomLevelDouble)
                if (r > 8 * density) {
                    meFill.color = 0x261A73E8; c.drawCircle(x, y, r, meFill)
                    meRing.color = 0x661A73E8; meRing.strokeWidth = 1f * density; c.drawCircle(x, y, r, meRing)
                }
            }
            meFill.color = 0xFFFFFFFF.toInt(); c.drawCircle(x, y, 7.5f * density, meFill)
            meFill.color = 0xFF1A73E8.toInt(); c.drawCircle(x, y, 5.5f * density, meFill)
        }
        // tracks: all faint, the selected one bright
        for ((hex, t) in tracks) {
            if (t.size < 2) continue
            val sel = hex == selected
            trackPaint.color = if (sel) 0xFFE8590C.toInt() else 0x66304050
            trackPaint.strokeWidth = (if (sel) 2.5f else 1.2f) * density
            val p = Path()
            t.forEachIndexed { i, (la, lo) ->
                proj.toPixels(GeoPoint(la, lo), pt)
                if (i == 0) p.moveTo(pt.x.toFloat(), pt.y.toFloat()) else p.lineTo(pt.x.toFloat(), pt.y.toFloat())
            }
            c.drawPath(p, trackPaint)
        }
        // aircraft, selected last (on top)
        for (a in aircraft.sortedBy { it.hex == selected }) {
            val lat = a.lat ?: continue
            val lon = a.lon ?: continue
            proj.toPixels(GeoPoint(lat, lon), pt)
            val sel = a.hex == selected
            val size = (if (sel) 15f else 11f) * density
            fill.color = when {
                a.emergency != null -> Bad.toArgb()
                sel -> Warn.toArgb()
                else -> altitudeColor(a.altitudeFt, onLight = true).toArgb()
            }
            // gone quiet: last known position, faded
            if (a.stale && !sel) fill.alpha = 110
            c.save()
            c.translate(pt.x.toFloat(), pt.y.toFloat())
            c.rotate(a.trackDeg?.toFloat() ?: 0f)
            c.scale(size, size)
            outline.strokeWidth = 1.5f / size * density
            c.drawPath(plane, fill)
            c.drawPath(plane, outline)
            c.restore()
            val label = a.callsign ?: a.hex
            val alt = a.altitudeFt?.let { if (a.onGround) tr("Boden") else "FL${it / 100}" } ?: ""
            val x = pt.x + size + 2 * density
            c.drawText(label, x, pt.y.toFloat(), halo)
            c.drawText(label, x, pt.y.toFloat(), text)
            if (alt.isNotEmpty()) {
                c.drawText(alt, x, pt.y + 12 * density, halo)
                c.drawText(alt, x, pt.y + 12 * density, text)
            }
        }
    }

    /** Selects the aircraft nearest to the tap (within a finger's width). */
    override fun onSingleTapConfirmed(e: MotionEvent, mv: MapView): Boolean {
        val proj = mv.projection
        var best: Aircraft? = null
        var bestD = 36 * density
        for (a in aircraft) {
            val lat = a.lat ?: continue
            val lon = a.lon ?: continue  // a position is used only whole
            proj.toPixels(GeoPoint(lat, lon), pt)
            val d = hypot(pt.x - e.x, pt.y - e.y)
            if (d < bestD) { bestD = d; best = a }
        }
        onSelect(best?.hex)
        return best != null
    }
}
