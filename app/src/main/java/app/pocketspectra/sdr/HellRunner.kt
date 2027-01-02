// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.graphics.Bitmap
import app.pocketspectra.rtty.HellDecoder
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the Hellschreiber listens for: [freq] is the middle of the signal. */
data class HellSettings(
    val freq: Long = 14_063_000,
    val mode: HellDecoder.Mode = HellDecoder.Mode.FELD,
    val inverted: Boolean = false,
    val squelch: Boolean = true,
)

/** A usual frequency (middle of the signal). */
data class HellBand(val band: String, val freq: Long)

object HellBands {
    /** Suggested frequencies of the Feld Hell Club (sites.google.com/site/feldhellclub), the lower end where it gives a range. */
    val HAM = listOf(
        HellBand("160 m", 1_843_000),
        HellBand("80 m", 3_578_000),
        HellBand("40 m", 7_080_000),
        HellBand("30 m", 10_137_000),
        HellBand("20 m", 14_063_000),
        HellBand("17 m", 18_098_000),
        HellBand("15 m", 21_063_000),
        HellBand("12 m", 24_924_000),
        HellBand("10 m", 28_063_000),
        HellBand("6 m", 50_286_000),
    )

    /** The usual frequency within 1 kHz of this one, or null. */
    fun bandAt(freq: Long): HellBand? = HAM.firstOrNull { kotlin.math.abs(freq - it.freq) <= 1_000 }

    fun label(m: HellDecoder.Mode): String = when (m) {
        HellDecoder.Mode.FELD -> "Feld-Hell"
        HellDecoder.Mode.SLOW -> "Slow-Hell"
        HellDecoder.Mode.X5 -> "Hell X5"
        HellDecoder.Mode.FSK105 -> "FSK-Hell 105"
        HellDecoder.Mode.FSK245 -> "FSK-Hell 245"
        HellDecoder.Mode.HELL80 -> "Hell 80"
    }
}

/** Tuning display: spectrum around the signal (dB over its median), offset found, whether there is a signal. */
class HellTuning(val spectrum: FloatArray = FloatArray(0), val offsetHz: Double = 0.0, val signal: Boolean = false)

/**
 * One line of the printed strip: [columns] columns of [HellDecoder.ROWS] bytes (0 white to 255 black),
 * at most [WIDTH]; [next] is the column after it, the upper copy of the last column goes on there.
 */
class HellLine(val id: Long, val columns: ByteArray, val next: ByteArray? = null) {
    val count: Int get() = columns.size / HellDecoder.ROWS

    /** Dark ink on paper, printed twice one above the other: HEIGHT rows of WIDTH pixels (ARGB). */
    fun pixels(ink: Int, paper: Int, into: IntArray = IntArray(WIDTH * HEIGHT), offset: Int = 0): IntArray {
        val rows = HellDecoder.ROWS
        for (x in 0 until WIDTH) for (y in 0 until HEIGHT) {
            // the lower copy is this column, the upper one goes on where it ends
            val at = x * rows + y
            val v = when {
                at < columns.size -> columns[at]
                next != null && at - columns.size < rows && columns.size == WIDTH * rows -> next[at - columns.size]
                else -> 0
            }.toInt() and 255
            into[offset + (HEIGHT - 1 - y) * WIDTH + x] = mix(paper, ink, v)
        }
        return into
    }

    private fun mix(a: Int, b: Int, v: Int): Int {
        fun part(shift: Int) = (((a ushr shift) and 255) * (255 - v) + ((b ushr shift) and 255) * v) / 255 shl shift
        return (0xFF shl 24) or part(16) or part(8) or part(0)
    }

    companion object {
        /** Columns in a line: 30 letters. */
        const val WIDTH = 210
        const val HEIGHT = 2 * HellDecoder.ROWS

        /** A dot is as wide as two half dots are high: how much a column is stretched when shown. */
        const val STRETCH = 4
    }
}

/** Hellschreiber reception with [HellDecoder]: the strip, cut into lines, is kept in memory only. */
class HellRunner(scope: CoroutineScope) : TextRunner<HellDecoder>(scope) {
    private val _tuning = MutableStateFlow(HellTuning())
    val tuning: StateFlow<HellTuning> = _tuning
    private val _lines = MutableStateFlow<List<HellLine>>(emptyList())

    /** The printed lines, oldest first; the last one is still being printed. */
    val lines: StateFlow<List<HellLine>> = _lines
    private val kept = ArrayDeque<HellLine>()   // everything printed, also while paused; worker thread only
    private var nextId = 1L

    fun start(s: HellSettings) = run { HellDecoder(RATE.toDouble()).also { it.set(s) } }

    /** New settings for the running decoder. */
    fun configure(s: HellSettings) = change { it.set(s) }

    private var set: HellSettings? = null

    private fun HellDecoder.set(s: HellSettings) {
        setSquelch(s.squelch)
        // the squelch alone changes without losing the signal
        if (set?.copy(freq = s.freq, squelch = s.squelch) != s || set?.freq != s.freq) configure(s.mode, s.inverted)
        set = s
    }

    override fun show(d: HellDecoder) {
        print(d.takeColumns())
        _tuning.value = HellTuning(spectrumOf(d), d.offsetHz(), d.signal())
    }

    override fun showIdle() {
        set = null
        _tuning.value = HellTuning()
    }

    /** Adds columns to the strip (worker thread). */
    internal fun print(columns: ByteArray) {
        if (columns.isEmpty()) return
        val rows = HellDecoder.ROWS
        val full = HellLine.WIDTH * rows
        var from = 0
        while (from < columns.size) {
            val last = kept.lastOrNull()
            if (last == null || last.columns.size == full) {
                if (last != null) kept[kept.size - 1] = HellLine(last.id, last.columns, columns.copyOfRange(from, from + rows))
                kept.addLast(HellLine(nextId++, ByteArray(0)))
                if (kept.size > MAX_LINES) kept.removeFirst()
                continue
            }
            val n = minOf(columns.size - from, full - last.columns.size)
            kept[kept.size - 1] = HellLine(last.id, last.columns + columns.copyOfRange(from, from + n))
            from += n
        }
        if (!paused.value) _lines.value = kept.toList()
    }

    override fun setPaused(on: Boolean) {
        super.setPaused(on)
        if (!on) onWorker { _lines.value = kept.toList() }
    }

    override fun clear() {
        super.clear()
        onWorker {
            kept.clear()
            _lines.value = emptyList()
        }
    }

    /** Writes the lines shown as one PNG, black on white. */
    fun savePicture(f: File) {
        val all = _lines.value
        if (all.isEmpty()) return
        val gap = 8
        val h = all.size * (HellLine.HEIGHT + gap)
        val px = IntArray(HellLine.WIDTH * h) { -1 }
        all.forEachIndexed { i, l -> l.pixels(0xFF000000.toInt(), -1, px, i * (HellLine.HEIGHT + gap) * HellLine.WIDTH) }
        // stretched by hand: the Linux edition's Bitmap does not scale
        val w = HellLine.WIDTH * HellLine.STRETCH
        val wide = Bitmap.createBitmap(IntArray(w * h) { px[it / w * HellLine.WIDTH + it % w / HellLine.STRETCH] }, w, h, Bitmap.Config.ARGB_8888)
        f.parentFile?.mkdirs()
        f.outputStream().use { wide.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    companion object {
        /** 40 minutes of Feld-Hell. */
        const val MAX_LINES = 200
    }
}
