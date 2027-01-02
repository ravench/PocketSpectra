// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.pocketspectra.AppLog
import app.pocketspectra.rtty.MfskDecoder
import app.pocketspectra.rtty.MfskReceiver
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What the MFSK decoder listens for: [freq] is the middle of the signal, [kind] 8, 16, 32, 64 or [MfskBands.AUTO]. */
data class MfskSettings(val freq: Long = 14_081_000, val kind: Int = MfskBands.AUTO)

/** A usual frequency (middle of the signal). */
data class MfskBand(val band: String, val freq: Long)

object MfskBands {
    /** MFSK16, 32 and 64 at once. */
    const val AUTO = 0
    val KINDS = listOf(AUTO, 8, 16, 32, 64)

    /**
     * Amateur radio: dial frequencies (USB) in use for MFSK16 and similar modes, from the table at
     * hflink.com/mfsk and the article by ZL1BPU in QST January 2001; the signal lies about 1 kHz above.
     */
    val HAM = listOf(
        MfskBand("80 m", 3_583_500),
        MfskBand("40 m", 7_038_500),
        MfskBand("30 m", 10_148_000),
        MfskBand("20 m", 14_081_000),
        MfskBand("17 m", 18_106_000),
        MfskBand("15 m", 21_081_000),
    )

    /** "Shortwave Radiogram" over WINB and WRMI: carrier frequencies in the schedule of December 2026. */
    val RADIOGRAM = listOf(5_050_000L, 5_850_000L, 7_780_000L, 9_265_000L, 9_455_000L, 9_955_000L, 15_770_000L)

    /** The programme sends its tones around this audio frequency of the AM station. */
    const val AM_AUDIO = 1_500L

    /** The usual frequency within 1 kHz of this one, or null. */
    fun bandAt(freq: Long): MfskBand? = HAM.firstOrNull { kotlin.math.abs(freq - it.freq) <= 1_000 }

    fun kindOf(kind: Int): Int = if (kind in KINDS) kind else AUTO
}

/** Tuning display: spectrum around the signal (dB over its median), offset found, kind and width, decoder state. */
class MfskTuning(
    val spectrum: FloatArray = FloatArray(0),
    val offsetHz: Double = 0.0,
    val quality: Float = 0f,
    val open: Boolean = false,
    val kind: Int = 0,
    val bandwidth: Double = 0.0,
)

/** The picture coming in: [lines] of [height] are there. */
class MfskPicture(val image: ImageBitmap, val lines: Int, val height: Int)

/**
 * MFSK reception with [MfskReceiver]: text as in the other text modes, and pictures, which are saved
 * as PNG; what was received of one is kept when reception ends in its middle.
 */
class MfskRunner(ctx: Context, scope: CoroutineScope, private val freqHz: () -> Long = { 0L }) : TextRunner<MfskReceiver>(scope) {
    private val dir = File(ctx.filesDir, "mfsk").apply { mkdirs() }
    private val _tuning = MutableStateFlow(MfskTuning())
    val tuning: StateFlow<MfskTuning> = _tuning
    private val _live = MutableStateFlow<MfskPicture?>(null)
    val live: StateFlow<MfskPicture?> = _live
    private val _images = MutableStateFlow(loadImages())
    val images: StateFlow<List<SstvImage>> = _images
    private var drawn = 0L

    fun start(s: MfskSettings) = run { MfskReceiver(RATE.toDouble()).also { it.set(s) } }

    /** New settings for the running decoder: it searches the signal afresh. */
    fun configure(s: MfskSettings) = change {
        it.set(s)
        pictures(it)
    }

    /** Ends the picture coming in and saves it. */
    fun endPicture() = change {
        it.endPicture()
        pictures(it)
    }

    private fun MfskReceiver.set(s: MfskSettings) = if (s.kind == MfskBands.AUTO) configure(16, 32, 64) else configure(s.kind)

    override fun show(d: MfskReceiver) {
        _tuning.value = MfskTuning(spectrumOf(d), d.signalHz(), d.quality(), d.open(), d.kind(), d.bandwidth())
        pictures(d)
    }

    override fun ended(d: MfskReceiver) {
        d.endPicture()
        pictures(d)
    }

    override fun showIdle() {
        _tuning.value = MfskTuning()
    }

    private fun pictures(d: MfskReceiver) {
        d.takePicture()?.let { save(it, d.kind()) }
        val p = d.livePicture()
        val now = System.currentTimeMillis()
        if (p == null) {
            _live.value = null
        } else if (_live.value == null || now - drawn > 1000) {
            drawn = now
            _live.value = MfskPicture(Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888).asImageBitmap(), p.lines(), p.height)
        }
    }

    private fun save(p: MfskDecoder.Picture, kind: Int) {
        val lines = p.lines()
        if (lines < minOf(MIN_LINES, p.height)) return
        val hz = freqHz()
        val mode = "MFSK$kind"
        val f = File(dir, pictureFileName(SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()), mode, hz))
        val bmp = Bitmap.createBitmap(p.argb, 0, p.width, p.width, lines, Bitmap.Config.ARGB_8888)
        runCatching { f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            .onFailure { AppLog.w("MFSK-Bild nicht gespeichert: ${it.message}") }
        AppLog.i("MFSK-Bild empfangen: ${p.width}x${p.height}, $lines Zeilen → ${f.name}")
        _images.update { (listOf(SstvImage(f, mode, System.currentTimeMillis(), hz)) + it).take(MAX_IMAGES) }
        dir.listFiles()?.sortedByDescending { it.name }?.drop(MAX_IMAGES)?.forEach { it.delete() }
    }

    /** Deletes a picture from the gallery and the storage. */
    fun delete(img: SstvImage) {
        img.file.delete()
        _images.update { list -> list.filter { it.file != img.file } }
    }

    /** The saved pictures, newest first. */
    private fun loadImages(): List<SstvImage> = dir.listFiles { f -> f.name.endsWith(".png") }
        ?.sortedByDescending { it.name }
        ?.map(::pictureFromFile) ?: emptyList()

    private companion object {
        const val MAX_IMAGES = 300
        /** A picture cut short is kept from this many lines on. */
        const val MIN_LINES = 16
    }
}
