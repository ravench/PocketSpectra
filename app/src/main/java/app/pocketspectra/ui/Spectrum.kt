// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.bandsIn
import app.pocketspectra.data.layerMarksIn
import app.pocketspectra.data.layerSegmentsIn
import app.pocketspectra.data.formatFreq
import app.pocketspectra.sdr.Engine
import app.pocketspectra.sdr.NativeSdr
import app.pocketspectra.sdr.Radio
import java.util.Locale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// bins per spectrum line, rows kept in the waterfall, dB range from noise floor to top of the scale
// Spectrum and waterfall view: draws the engine's FFT frames at the frequency they were measured at,
// with band plan stripe, channel marker, tap-to-tune, drag (frozen while dragging) and pinch zoom.

/**
 * The noise floor after [age] spectra ([floor]) and one more with [f]. The first ones are averaged:
 * from a fixed value it took seconds to settle, and the waterfall began all red after every start
 * and every turn of the device. Later it follows slowly.
 */
internal fun nextFloor(floor: Float, f: Float, age: Int): Float = floor + maxOf(0.05f, 1f / (age + 1)) * (f - floor)

private const val N = NativeSdr.SPECTRUM_BINS
private const val WF_ROWS = 200
private const val DB_RANGE = 50f
/** Test tag of every spectrum (the tests tap and drag on it). */
const val SPECTRUM_TAG = "spectrum"
/** Largest zoom: 1.92 MHz / 16 = 120 kHz visible. */
const val MAX_ZOOM = 16f

/** "2×", "2,5×" for the zoom button. */
fun formatZoom(z: Float): String =
    if (kotlin.math.abs(z - z.roundToInt()) < 0.05f) "${z.roundToInt()}×" else String.format(app.pocketspectra.i18n.I18n.locale, "%.1f×", z)

/** Waterfall colour palette: black -> blue -> cyan -> yellow -> red -> white */
private val PALETTE: IntArray = IntArray(256) { i ->
    val stops = floatArrayOf(0f, 0.25f, 0.5f, 0.7f, 0.88f, 1f)
    val cols = arrayOf(
        intArrayOf(8, 10, 18), intArrayOf(20, 40, 140), intArrayOf(30, 170, 200),
        intArrayOf(240, 220, 60), intArrayOf(230, 70, 40), intArrayOf(255, 255, 255),
    )
    val t = i / 255f
    var k = 0
    while (k < stops.size - 2 && t > stops[k + 1]) k++
    val f = ((t - stops[k]) / (stops[k + 1] - stops[k])).coerceIn(0f, 1f)
    val r = (cols[k][0] + (cols[k + 1][0] - cols[k][0]) * f).toInt()
    val g = (cols[k][1] + (cols[k + 1][1] - cols[k][1]) * f).toInt()
    val b = (cols[k][2] + (cols[k + 1][2] - cols[k][2]) * f).toInt()
    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

/**
 * Live spectrum + waterfall. Tap to tune, drag horizontally to fine-tune.
 * @param zoom visible span = sample rate / zoom, centred on the marker if possible
 * @param onZoom called with the new zoom while two fingers pinch (1 ... [MAX_ZOOM]); null = no pinch
 * @param snapToSignal a tap next to a signal tunes to the signal's channel (strongest peak
 *   within one channel width around the tap, at least 8 dB above the noise)
 * @param snapFromHz a tap lands on the [snapHz] raster through this frequency (0: multiples of
 *   [snapHz]), for carriers whose raster is offset, e.g. TETRA on 25 kHz steps at 12.5 kHz
 *
 * Every spectrum is drawn at the frequency it was really taken at (tag from the engine), not at
 * [centerHz]: after a retune the old picture would otherwise jump to the new centre for a moment.
 * The waterfall is shifted along on a retune. While the finger drags, the visible window stays
 * where it was (the marker follows the finger, even when the stick retunes underneath) and
 * slides back to the normal position when the finger lifts.
 */
@Composable
fun SpectrumWaterfall(
    modifier: Modifier,
    active: Boolean,
    centerHz: Long,
    spanHz: Int,
    markerHz: Long? = null,
    markerWidthHz: Int = 0,
    zoom: Float = 1f,
    snapHz: Int = 1,
    showBands: Boolean = false,
    onTap: ((Long) -> Unit)? = null,
    onDrag: ((Long) -> Unit)? = null,
    onZoom: ((Float) -> Unit)? = null,
    snapToSignal: Boolean = false,
    snapFromHz: Long = 0,
    dialHz: Long? = null,  // where the tuning line is drawn if not in the middle of the marked band (SSB)
    chipsTop: androidx.compose.ui.unit.Dp? = null,  // top padding of the buttons drawn over the right side: the level scale leaves them free
) {
    val bins = remember { FloatArray(N) }
    val smooth = remember { FloatArray(N) { -120f } }
    val pixels = remember { IntArray(N * WF_ROWS) { PALETTE[0] } }
    val bitmap = remember { Bitmap.createBitmap(N, WF_ROWS, Bitmap.Config.ARGB_8888) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val sorted = remember { FloatArray(N) }
    var floor by remember { mutableFloatHolder(-100f) }
    val floorAge = remember { IntArray(1) }  // spectra the floor has been estimated from
    var frame by remember { mutableIntStateOf(0) }
    // the tuner filter (Radio.tunerFilter): half its width when narrowed, else 0 (as wide as the band)
    val tunerFilter by app.pocketspectra.sdr.Radio.tunerFilter.collectAsState()
    val passHalf = tunerFilter?.takeIf { it.state == 1 }?.widthHz?.div(2) ?: 0
    val curPassHalf by rememberUpdatedState(passHalf)
    val measurer = rememberTextMeasurer()
    // centre frequency and span of what bins/smooth/pixels currently show (0 = nothing yet)
    var dataCenter by remember { mutableLongStateOf(0L) }
    var dataSpan by remember { mutableIntStateOf(0) }
    val curCenter by rememberUpdatedState(centerHz)
    val curSpan by rememberUpdatedState(spanHz)

    LaunchedEffect(active) {
        if (!active || !Engine.loaded) return@LaunchedEffect
        while (true) {
            withFrameMillis { }
            if (!Engine.getSpectrum(bins)) continue
            val tag = Engine.spectrumCenter().takeIf { it > 0 } ?: curCenter
            if (curSpan != dataSpan) {
                // other mode/sample rate: old rows do not fit any more
                java.util.Arrays.fill(pixels, PALETTE[0])
                System.arraycopy(bins, 0, smooth, 0, N)
                dataSpan = curSpan
                dataCenter = tag
                floorAge[0] = 0
            } else if (tag != dataCenter) {
                // retuned: move the waterfall with the frequency, start the line fresh
                if (dataCenter != 0L) shiftRows(pixels, ((tag - dataCenter).toDouble() / curSpan * N).roundToInt())
                System.arraycopy(bins, 0, smooth, 0, N)
                dataCenter = tag
            }
            // noise floor estimate (20th percentile), smoothed; with a narrowed tuner filter only
            // from the bins inside it (outside, the filter has lowered the noise)
            val (b0, b1) = passbandBins(curPassHalf, curSpan)
            System.arraycopy(bins, b0, sorted, 0, b1 - b0)
            java.util.Arrays.sort(sorted, 0, b1 - b0)
            val f = sorted[(b1 - b0) / 5]
            floor = nextFloor(floor, f, floorAge[0]++)
            for (i in 0 until N) smooth[i] = 0.5f * smooth[i] + 0.5f * bins[i]
            // scroll waterfall down by one row and draw the newest line on top
            System.arraycopy(pixels, 0, pixels, N, N * (WF_ROWS - 1))
            val lo = floor - 5f
            for (i in 0 until N) {
                val v = ((bins[i] - lo) / DB_RANGE * 255f).toInt().coerceIn(0, 255)
                pixels[i] = PALETTE[v]
            }
            bitmap.setPixels(pixels, 0, N, 0, 0, N, WF_ROWS)
            frame++
        }
    }

    // interference lines the engine lists (found automatically or marked by hand), for the marks
    var spurs by remember { mutableStateOf(emptyList<Radio.SpurLine>()) }
    // band plan layers (sub-bands, calling frequencies, channels) below the band strip
    val layers by BandLayerState.on.collectAsState()
    val layersOn = showBands && layers.isNotEmpty()
    // the DX spots layer fetches the spots while it is shown (when the fetch is switched on)
    val dxShown = showBands && app.pocketspectra.data.BandLayer.DX_SPOTS in layers
    LaunchedEffect(dxShown) {
        while (dxShown) {
            if (Radio.prefs.dxOnline) app.pocketspectra.data.DxSpots.refreshIfDue()
            delay(10_000)
        }
    }
    LaunchedEffect(active) {
        if (!active) { spurs = emptyList(); return@LaunchedEffect }
        while (true) { spurs = Radio.spurLines(); delay(1000) }
    }

    val curOnTap by rememberUpdatedState(onTap)
    val curOnDrag by rememberUpdatedState(onDrag)
    val curOnZoom by rememberUpdatedState(onZoom)
    val curZoom by rememberUpdatedState(zoom)
    val curSnap by rememberUpdatedState(snapHz)
    val curSnapSignal by rememberUpdatedState(snapToSignal)
    val curSnapFrom by rememberUpdatedState(snapFromHz)
    val curSnapRange by rememberUpdatedState(max(markerWidthHz, snapHz).toLong())
    // where a tap puts what it hits: on the dial where one is drawn (radio), else on the marker
    val curTuned by rememberUpdatedState(dialHz ?: markerHz ?: centerHz)

    // visible window: normally inside the tuned band, centred on the marker if zoomed in
    val viewSpan = (spanHz / zoom.coerceIn(1f, MAX_ZOOM)).toInt().coerceAtLeast(1000)
    val bandStart = centerHz - spanHz / 2
    // a band narrower than the smallest view (spanHz < 1000) would give coerceIn an empty range
    val vLo = bandStart + viewSpan / 2
    val vHi = bandStart + spanHz - viewSpan / 2
    val viewCenter = if (vLo <= vHi) (markerHz ?: centerHz).coerceIn(vLo, vHi) else centerHz
    val normalStart = viewCenter - viewSpan / 2
    // frozen while dragging, then animated back (settle = offset to the normal position in Hz)
    var dragging by remember { mutableStateOf(false) }
    var frozenStart by remember { mutableLongStateOf(0L) }
    val settle = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val viewStart = if (dragging) frozenStart else normalStart + settle.value.toLong()
    val curView by rememberUpdatedState(Pair(viewStart, viewSpan))
    val curNormalStart by rememberUpdatedState(normalStart)

    // the spectrum data in view coordinates
    val dCenter = if (dataCenter != 0L && dataSpan == spanHz) dataCenter else centerHz
    val dataStart = dCenter - spanHz / 2
    val binHz = spanHz.toDouble() / N
    val curDataStart by rememberUpdatedState(dataStart)
    val visLo = max(viewStart, dataStart)
    val visHi = minOf(viewStart + viewSpan, dataStart + spanHz)

    Box(
        // a height chosen with the handle below (SpectrumSizer) wins over the caller's
        (LocalSpectrumHeight.current?.let { Modifier.height(it) } ?: Modifier).then(modifier)
            .testTag(SPECTRUM_TAG)
            .semantics {
                contentDescription = tr("Spektrum und Wasserfall, {0} bis {1}", formatFreq(visLo), formatFreq(visHi))
                // what a tap on a signal does, for a screen reader: only where a tap tunes
                if (onTap != null) customActions = listOf(true, false).map { up ->
                    CustomAccessibilityAction(if (up) tr("Nächstes Signal höher") else tr("Nächstes Signal tiefer")) {
                        val from = curTuned
                        var at = from
                        // a signal so close that the raster puts it back on the tuned frequency is passed over
                        repeat(8) {
                            val hz = nextSignal(at, up, curDataStart, curSpan, smooth, floor) ?: return@CustomAccessibilityAction false
                            val to = snap(hz - curSnapFrom, curSnap) + curSnapFrom
                            if (if (up) to > from else to < from) {
                                curOnTap?.invoke(to)
                                return@CustomAccessibilityAction true
                            }
                            at = hz
                        }
                        false
                    }
                }
            }
            .clip(RoundedCornerShape(Corner.M))
            .background(CanvasBg)
            .pointerInput(Unit) {
                detectTapGestures { pos ->
                    val (vs, span) = curView
                    var hz = vs + (pos.x / size.width * span).toLong()
                    if (curSnapSignal) peakNear(hz, curSnapRange, curDataStart, curSpan, smooth, floor)?.let { hz = it }
                    curOnTap?.invoke(snap(hz - curSnapFrom, curSnap) + curSnapFrom)
                }
            }
            .pointerInput(Unit) {
                var acc = 0f
                val release = {
                    scope.launch {
                        settle.snapTo((frozenStart - curNormalStart).toFloat())
                        dragging = false
                        settle.animateTo(0f, tween(300))
                    }
                    Unit
                }
                detectHorizontalDragGestures(
                    onDragStart = {
                        acc = 0f
                        frozenStart = curView.first
                        dragging = true
                    },
                    onDragEnd = release,
                    onDragCancel = release,
                ) { change, dx ->
                    if (change.isConsumed) return@detectHorizontalDragGestures  // pinch has it
                    change.consume()
                    acc += dx
                    val (_, span) = curView
                    val hz = (acc / size.width * span).toLong()
                    val step = max(curSnap.toLong(), 1L)
                    if (abs(hz) >= step) {
                        val steps = hz / step
                        curOnDrag?.invoke(steps * step)
                        acc -= (steps * step).toFloat() / span * size.width
                    }
                }
            }
            // two fingers: pinch to zoom. Comes after the drag detector, so it sees the events
            // first and consumes them; the one-finger drag then stops.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers >= 2 && curOnZoom != null) {
                            val z = event.calculateZoom()
                            if (z != 1f) curOnZoom?.invoke((curZoom * z).coerceIn(1f, MAX_ZOOM))
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        Canvas(Modifier.matchParentSize()) {
            if (frame < 0) return@Canvas  // reading `frame` makes this redraw on every new spectrum
            val w = size.width
            val specH = size.height * 2f / 3f  // spectrum 2 : waterfall 1
            val wfTop = specH
            val wfH = size.height - specH

            // waterfall image: the part of the data band that lies in the view
            if (visHi > visLo) {
                val src0 = ((visLo - dataStart) / binHz).roundToInt().coerceIn(0, N - 1)
                val srcW = ((visHi - visLo) / binHz).roundToInt().coerceIn(1, N - src0)
                val dst0 = ((visLo - viewStart).toFloat() / viewSpan * w).roundToInt()
                val dstW = ((visHi - visLo).toFloat() / viewSpan * w).roundToInt().coerceAtLeast(1)
                drawImage(
                    image,
                    srcOffset = IntOffset(src0, 0),
                    srcSize = IntSize(srcW, WF_ROWS),
                    dstOffset = IntOffset(dst0, wfTop.toInt()),
                    dstSize = IntSize(dstW, wfH.toInt()),
                    filterQuality = FilterQuality.Low,
                )
            }

            // frequency grid
            val tick = niceTick(viewSpan)
            var t = ((viewStart / tick) + 1) * tick
            val labelStyle = TextStyle(color = ScaleText, fontSize = Type.Tiny)
            val scaleW = if (active) measurer.measure("-100 dB", labelStyle).size.width + 6f else 0f
            while (t < viewStart + viewSpan) {
                val x = ((t - viewStart).toFloat() / viewSpan) * w
                drawLine(GridLine, Offset(x, 0f), Offset(x, specH), 1f)
                val label = formatTick(t, tick)
                val layout = measurer.measure(label, labelStyle)
                // centred on the grid line, but kept inside the view at both edges
                val lx = (x - layout.size.width / 2f).coerceIn(0f, max(0f, w - layout.size.width))
                // the level scale stands at the right edge
                if (lx + layout.size.width <= w - scaleW) drawText(layout, topLeft = Offset(lx, specH - layout.size.height - 2f))
                t += tick
            }

            // level scale (dB of the FFT, relative to full scale): it follows the noise floor, so
            // the numbers move with it; a line every 10 dB (20 dB in a low view), labels on the right
            if (active) {
                val lo = floor - 5f
                val top = (if (layersOn) 42.dp else if (showBands) 17.dp else 2.dp).toPx()
                val stepDb = if (specH < 90.dp.toPx()) 20 else 10
                var db = (kotlin.math.ceil(lo / stepDb) * stepDb).toInt()
                while (db <= lo + DB_RANGE + 10f) {
                    val y = specH - 14f - (db - lo) / (DB_RANGE + 10f) * (specH - 18f)
                    if (y > top + 4f && y < specH - 16f) {
                        val layout = measurer.measure("$db dB", labelStyle)
                        // no label half hidden behind the buttons (28 dp high in a touch area of 48 dp)
                        val hidden = chipsTop != null && y > (chipsTop + 8.dp).toPx() && y - layout.size.height < (chipsTop + 40.dp).toPx()
                        drawLine(GridLine, Offset(0f, y), Offset(w, y), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx())))
                        if (!hidden) drawText(layout, topLeft = Offset(w - layout.size.width - 2f, y - layout.size.height))
                    }
                    db += stepDb
                }
            }

            // spectrum line
            if (active && visHi > visLo) {
                val lo = floor - 5f
                val path = Path()
                val fill = Path()
                val b0 = ((visLo - dataStart) / binHz).toInt().coerceIn(0, N - 2)  // room for b1 = b0 + 1
                val b1 = ((visHi - dataStart) / binHz).toInt().coerceIn(b0 + 1, N - 1)
                var lastX = 0f
                for (b in b0..b1) {
                    val x = ((dataStart + b * binHz - viewStart) / viewSpan * w).toFloat()
                    val norm = ((smooth[b] - lo) / (DB_RANGE + 10f)).coerceIn(0f, 1f)
                    val y = specH - 14f - norm * (specH - 18f)
                    if (b == b0) {
                        path.moveTo(x, y); fill.moveTo(x, specH)
                        fill.lineTo(x, y)
                    } else {
                        path.lineTo(x, y); fill.lineTo(x, y)
                    }
                    lastX = x
                }
                fill.lineTo(lastX, specH); fill.close()
                drawPath(fill, Brush.verticalGradient(listOf(Accent.copy(alpha = 0.35f), Color.Transparent), 0f, specH))
                drawPath(path, Accent, style = Stroke(width = 1.5.dp.toPx()))
            }

            // edges of a narrowed tuner filter: outside them the band lies lower (the filter's
            // roll-off is shown as it is, nothing corrects it); long grey dashes, so they read as a
            // mark of the receiver and not as a signal
            if (active && passHalf > 0) {
                val edgeDash = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))
                for (edge in longArrayOf(dCenter - passHalf, dCenter + passHalf)) {
                    if (edge <= viewStart || edge >= viewStart + viewSpan) continue
                    val x = ((edge - viewStart).toFloat() / viewSpan) * w
                    drawLine(ScaleText.copy(alpha = 0.6f), Offset(x, 0f), Offset(x, specH), 1.dp.toPx(), pathEffect = edgeDash)
                }
            }

            // interference lines at the top of the spectrum (spurShape): a filled triangle while the
            // line is removed (hidden in the waterfall); an outlined diamond for a line marked by hand
            // that is not removed now; an outlined triangle with a dashed line down to the scale for
            // one found automatically (only reported). Lines that stay are visible and audible.
            if (spurs.isNotEmpty()) {
                val top = (if (layersOn) 42.dp else if (showBands) 17.dp else 2.dp).toPx()
                val half = 5.dp.toPx()
                val tip = top + 8.dp.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
                for (l in spurs) {
                    val x = ((l.hz - viewStart) / viewSpan * w).toFloat()
                    if (x < 0f || x > w) continue
                    val tri = Path().apply { moveTo(x - half, top); lineTo(x + half, top); lineTo(x, tip); close() }
                    when (spurShape(l)) {
                        SpurShape.REMOVED -> drawPath(tri, Warn)
                        SpurShape.MARKED_KEPT -> {
                            val mid = (top + tip) / 2
                            val diamond = Path().apply { moveTo(x, top); lineTo(x + half, mid); lineTo(x, tip); lineTo(x - half, mid); close() }
                            drawPath(diamond, Warn, style = Stroke(width = 1.5.dp.toPx()))
                        }
                        SpurShape.FOUND -> {
                            drawLine(Warn.copy(alpha = 0.7f), Offset(x, tip), Offset(x, specH), 1.dp.toPx(), pathEffect = dash)
                            drawPath(tri, Warn, style = Stroke(width = 1.5.dp.toPx()))
                        }
                    }
                }
            }

            // band plan strip along the top edge
            if (showBands) {
                val stripH = 15.dp.toPx()
                val bandStyle = TextStyle(color = BandText, fontSize = Type.Tiny)
                bandsIn(viewStart, viewStart + viewSpan).forEach { b ->
                    val x0 = ((b.start - viewStart).toFloat() / viewSpan * w).coerceIn(0f, w)
                    val x1 = ((b.end - viewStart).toFloat() / viewSpan * w).coerceIn(0f, w)
                    if (x1 - x0 < 1f) return@forEach
                    drawRect(b.category.color.copy(alpha = 0.45f), Offset(x0, 0f), Size(x1 - x0, stripH))
                    drawLine(b.category.color, Offset(x0, stripH), Offset(x1, stripH), 2f)
                    val layout = measurer.measure(b.name, bandStyle, maxLines = 1)
                    if (layout.size.width + 6 < x1 - x0) {
                        drawText(layout, topLeft = Offset(x0 + (x1 - x0 - layout.size.width) / 2f, (stripH - layout.size.height) / 2f))
                    }
                }
            }

            // band plan layers: the sub-bands as a second strip, the marked frequencies (calling,
            // FT8, channels) as faint lines with their name where there is room, else the short
            // name (channel number), else only the line
            if (layersOn) {
                val stripH = 15.dp.toPx()
                val segTop = stripH + 1.dp.toPx()
                val segH = 11.dp.toPx()
                val labelY = segTop + segH + 1.dp.toPx()
                val segStyle = TextStyle(color = BandText, fontSize = Type.Tiny)
                val end = viewStart + viewSpan
                for (sg in layerSegmentsIn(layers, viewStart, end)) {
                    val x0 = ((sg.start - viewStart).toFloat() / viewSpan * w).coerceIn(0f, w)
                    val x1 = ((sg.end - viewStart).toFloat() / viewSpan * w).coerceIn(0f, w)
                    if (x1 - x0 < 1f) continue
                    drawRect(sg.kind.color.copy(alpha = 0.5f), Offset(x0, segTop), Size(x1 - x0, segH))
                    drawLine(Bg, Offset(x0, segTop), Offset(x0, segTop + segH), 1f)
                    val layout = measurer.measure(sg.label, segStyle, maxLines = 1)
                    if (layout.size.width + 6 < x1 - x0) {
                        drawText(layout, topLeft = Offset(x0 + (x1 - x0 - layout.size.width) / 2f, segTop + (segH - layout.size.height) / 2f))
                    }
                }
                val marks = layerMarksIn(layers, viewStart, end)
                val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))
                var lastX = -10f
                var labelEnd = -1f
                for (m in marks) {
                    val x = ((m.hz - viewStart).toFloat() / viewSpan) * w
                    if (x - lastX < 2f) continue  // same frequency or too close: one line
                    lastX = x
                    drawLine(m.kind.color.copy(alpha = 0.45f), Offset(x, labelY), Offset(x, specH), 1f, pathEffect = dash)
                    val style = TextStyle(color = m.kind.color, fontSize = Type.Tiny)
                    val layout = listOf(m.label, m.shortLabel).distinct().map { measurer.measure(it, style, maxLines = 1) }
                        .firstOrNull { x - it.size.width / 2f > labelEnd + 3f }
                    if (layout != null) {
                        val lx = (x - layout.size.width / 2f).coerceIn(0f, max(0f, w - layout.size.width))
                        if (lx > labelEnd + 3f) {
                            drawText(layout, topLeft = Offset(lx, labelY))
                            labelEnd = lx + layout.size.width
                        }
                    }
                }
            }

            // tuning marker
            if (markerHz != null) {
                val x = ((markerHz - viewStart).toFloat() / viewSpan) * w
                val bwPx = max(markerWidthHz.toFloat() / viewSpan * w, 2f)
                drawRect(ChannelMarker, Offset(x - bwPx / 2, 0f), Size(bwPx, size.height))
                val lineX = if (dialHz != null) ((dialHz - viewStart).toFloat() / viewSpan) * w else x
                drawLine(TuneLine, Offset(lineX, 0f), Offset(lineX, size.height), 1.5.dp.toPx())
            }
            drawLine(ChannelMarker, Offset(0f, specH), Offset(w, specH), 1f)
        }
        if (!active) {
            Text(
                tr("Spektrum erscheint, sobald der Empfang läuft"),
                color = TextDim,
                fontSize = Type.Label,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                // in the waterfall half, clear of the frequency scale in the middle; on its own
                // background so the tuning marker does not run through the text
                modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 20.dp)
                    .background(CanvasBg.copy(alpha = 0.9f), RoundedCornerShape(Corner.S))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * Spectrum and waterfall of a network display on the analog receiver (TETRA, Tetrapol, P25): 240 kHz
 * around the carrier, as in the pager. With [focusable] the "Fokus" button is shown, and in Fokus
 * only the carrier (the stick then takes 240 kS/s while the function sits on one carrier,
 * Radio.narrowInput). While the function runs, a tap tunes to the channel there (a
 * tap within one channel width of a carrier takes the carrier's strongest bin first) and
 * a drag moves the carrier along, both in steps of [rasterHz] from the tuned carrier (as the step
 * buttons and the search do) and through the function's own [tune], which
 * also ends a running search (as a tap in the radio's spectrum ends its scanner). [current] is read
 * at each drag step, so quick steps add up before the screen recomposes.
 */
@Composable
fun NetworkSpectrum(active: Boolean, freq: Long, channelHz: Int, rasterHz: Int, current: () -> Long, focusable: Boolean = false, tune: (Long) -> Unit) {
    val a by Radio.analog.collectAsState()
    val span = a.sampleRate.takeIf { it > 0 } ?: NativeSdr.RATE_ANALOG
    // the stick's centre as the function's start stored it; a centre whose band does not hold the
    // carrier (not started yet) is not used, the carrier stands in
    val center = a.center.takeIf { active && it > 0 && abs(freq - it) < span / 2 } ?: freq
    val (zoom, onZoom) = rememberPinchZoom(networkZoom(span, channelHz, false))
    val focus = focusable && Radio.focus.collectAsState().value
    Box {
        SpectrumWaterfall(
            modifier = Modifier.fillMaxWidth().height(130.dp),
            active = active,
            centerHz = center,
            spanHz = span,
            markerHz = freq,
            markerWidthHz = channelHz,
            zoom = if (focus) networkZoom(span, channelHz, true) else zoom,
            onZoom = if (focus) null else onZoom,  // Fokus sets its own view
            chipsTop = if (focusable) 6.dp else null,
            snapToSignal = true,
            snapHz = rasterHz,
            snapFromHz = freq,
            onTap = if (active) tune else null,
            onDrag = if (active) ({ d -> tune(current() + d) }) else null,
        )
        if (focusable) FocusChip(Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
}

/**
 * Zoom of a network display's spectrum: in Fokus the carrier ([focusZoom]), otherwise 240 kHz of
 * the stick's [spanHz] (1.92 MHz: 8; the narrow input of a recording: all of it).
 */
internal fun networkZoom(spanHz: Int, channelHz: Int, focus: Boolean): Float =
    if (focus) focusZoom(spanHz, channelHz) else (spanHz / 240_000f).coerceIn(1f, MAX_ZOOM)

/**
 * Frequency of the strongest spectrum bin within +-[range] Hz of [hz], if it stands at least
 * 8 dB above the noise floor; null = no signal there (the tap is used as it is).
 */
internal fun peakNear(hz: Long, range: Long, dataStart: Long, span: Int, bins: FloatArray, floor: Float): Long? {
    val binHz = span.toDouble() / N
    val lo = ((hz - range - dataStart) / binHz).toInt().coerceIn(0, N - 1)
    val hi = ((hz + range - dataStart) / binHz).toInt().coerceIn(0, N - 1)
    if (hi <= lo) return null
    // the stick's own DC spike in the centre bins is no signal to snap to
    var best = -1
    for (b in lo..hi) if (!isDcBin(b) && (best < 0 || bins[b] > bins[best])) best = b
    if (best < 0 || bins[best] < floor + 8f) return null
    return dataStart + (best * binHz).toLong()
}

/**
 * Frequency of the strongest bin of the next signal above ([up]) or below [fromHz]: the signal
 * [fromHz] lies on is passed over, the next stretch of bins at least 8 dB above the noise floor
 * (as [peakNear]) is the next signal. null = none in the band. The bins of the stick's DC spike
 * neither start nor end a signal.
 */
internal fun nextSignal(fromHz: Long, up: Boolean, dataStart: Long, span: Int, bins: FloatArray, floor: Float): Long? {
    val binHz = span.toDouble() / N
    val dir = if (up) 1 else -1
    fun loud(b: Int) = !isDcBin(b) && bins[b] >= floor + 8f
    fun inBand(b: Int) = b in 0 until N
    var b = kotlin.math.floor((fromHz - dataStart) / binHz).toInt()
    when {
        b < 0 -> if (up) b = 0 else return null
        b >= N -> if (up) return null else b = N - 1
        else -> while (inBand(b) && (loud(b) || isDcBin(b))) b += dir  // the signal it is on
    }
    while (inBand(b) && !loud(b)) b += dir
    if (!inBand(b)) return null
    var best = b
    while (inBand(b) && (loud(b) || isDcBin(b))) {
        if (loud(b) && bins[b] > bins[best]) best = b
        b += dir
    }
    return dataStart + (best * binHz).toLong()
}

/** The bins at the stick's centre, where its DC spike lies (shown as it is, left out of measurements). */
internal fun isDcBin(b: Int) = kotlin.math.abs(b - N / 2) <= DC_BINS

private const val DC_BINS = 2

/**
 * Bins [from, to) inside a narrowed tuner filter of half width [passHalf] Hz (0: all bins), for
 * the noise floor: 90 % of the half width, at least a tenth of the band.
 */
internal fun passbandBins(passHalf: Int, spanHz: Int): Pair<Int, Int> {
    if (passHalf <= 0 || spanHz <= 0) return 0 to N
    val half = (0.9 * passHalf / spanHz * N).toInt().coerceIn(N / 20, N / 2)
    return (N / 2 - half) to (N / 2 + half)
}

/** Moves every waterfall row by [d] bins (positive: content to the left), empty space stays dark. */
private fun shiftRows(px: IntArray, d: Int) {
    if (d == 0) return
    for (r in 0 until WF_ROWS) {
        val o = r * N
        when {
            abs(d) >= N -> java.util.Arrays.fill(px, o, o + N, PALETTE[0])
            d > 0 -> {
                System.arraycopy(px, o + d, px, o, N - d)
                java.util.Arrays.fill(px, o + N - d, o + N, PALETTE[0])
            }
            else -> {
                System.arraycopy(px, o, px, o - d, N + d)
                java.util.Arrays.fill(px, o, o - d, PALETTE[0])
            }
        }
    }
}

/** Rounds a frequency to the tuning step. */
private fun snap(hz: Long, step: Int): Long = if (step <= 1) hz else Math.round(hz.toDouble() / step) * step

/** Tick distance for the frequency scale (1-2-5 steps) for the visible span. */
private fun niceTick(span: Int): Long {
    val target = span / 5.0
    val steps = longArrayOf(1_000, 2_000, 5_000, 10_000, 20_000, 25_000, 50_000, 100_000, 200_000, 250_000, 500_000, 1_000_000)
    return steps.firstOrNull { it >= target } ?: 1_000_000
}

/** Tick label with only as many decimals as the tick distance needs. */
private fun formatTick(hz: Long, tick: Long): String {
    val decimals = when {
        tick >= 1_000_000 -> 0
        tick >= 100_000 -> 1
        tick >= 10_000 -> 2
        else -> 3
    }
    return String.format(app.pocketspectra.i18n.I18n.locale, "%.${decimals}f", hz / 1e6)
}

/** tiny helper so we can keep a float in remember without boxing churn */
private class FloatHolder(var value: Float)

private fun mutableFloatHolder(v: Float) = FloatHolder(v)

private operator fun FloatHolder.getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): Float = value
private operator fun FloatHolder.setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, v: Float) {
    value = v
}
