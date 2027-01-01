// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.pocketspectra.AppLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import xdsopl.robot36.SstvBridge

/** A received SSTV (or fax) picture with the detected mode and the frequency it came in on (0: not known, older pictures). */
data class SstvImage(val file: File, val mode: String, val time: Long, val freqHz: Long = 0)

/** File name of a picture: time, mode (or label) and, after "~", the frequency in Hz. */
internal fun pictureFileName(stamp: String, mode: String, freqHz: Long): String =
    "$stamp-${mode.replace(' ', '_').replace('~', '-')}" + (if (freqHz > 0) "~$freqHz" else "") + ".png"

/** A saved picture read back from its [pictureFileName]. */
internal fun pictureFromFile(f: File): SstvImage {
    val base = f.nameWithoutExtension
    val hz = base.substringAfterLast('~', "").toLongOrNull() ?: 0
    val mode = base.substringBeforeLast('~').substringAfter('-').substringAfter('-').replace('_', ' ')
    return SstvImage(f, mode, f.lastModified(), hz)
}

/**
 * SSTV reception: the native receiver hands its demodulated audio (48 kHz, before squelch) to the
 * Robot36 decoder, which detects the mode from the VIS header or, when that was missed or lost in
 * noise, from the distance of the sync pulses; such a picture begins where the reception does.
 * Finished pictures are saved as PNG, also those cut short.
 */
class SstvRunner(ctx: Context, private val scope: CoroutineScope, private val freqHz: () -> Long = { 0L }) {
    private val dir = File(ctx.filesDir, "sstv").apply { mkdirs() }
    private val _live = MutableStateFlow<ImageBitmap?>(null)
    val live: StateFlow<ImageBitmap?> = _live
    private val _mode = MutableStateFlow("")
    val mode: StateFlow<String> = _mode
    private val _progress = MutableStateFlow(-1f)    // 0..1 while a picture comes in, -1 idle
    val progress: StateFlow<Float> = _progress
    private val _partial = MutableStateFlow(false)
    /** The picture coming in began without its header: how much of it is still to come is not known. */
    val partial: StateFlow<Boolean> = _partial
    private val _level = MutableStateFlow(0f)        // audio level 0..1
    val level: StateFlow<Float> = _level
    private val _images = MutableStateFlow(loadImages())
    val images: StateFlow<List<SstvImage>> = _images
    private var job: Job? = null

    /** Starts reading the audio tap and decoding; a picture is saved when it is complete or the signal ends, and what was received of one when the decoder is stopped. */
    fun start() {
        stop()
        Engine.setAudioTap(true)
        _progress.value = -1f
        job = scope.launch(Dispatchers.Default) {
            val bridge = SstvBridge(RATE)
            try {
            val block = FloatArray(BLOCK)
            var fill = 0
            var lastLine = -1
            var lastPreview = 0L
            // the decoder wants fixed-size blocks; gather tap output until one is full
            val chunk = FloatArray(BLOCK)
            while (isActive) {
                try {
                    val got = Engine.readAudioTap(chunk)
                    if (got == 0) {
                        delay(15)
                        continue
                    }
                    var off = 0
                    while (off < got) {
                        val take = minOf(BLOCK - fill, got - off)
                        System.arraycopy(chunk, off, block, fill, take)
                        fill += take
                        off += take
                        if (fill == BLOCK) {
                            fill = 0
                            var e = 0f
                            for (v in block) e += v * v
                            _level.value = (sqrt(e / BLOCK) * 3f).coerceAtMost(1f)
                            val newLines = bridge.process(block)  // overwrites block
                            if (newLines) _mode.value = bridge.modeName()
                            bridge.ended()?.let {
                                save(it.pixels, it.width, it.height, it.mode)
                                lastLine = -1
                                _progress.value = -1f
                            }
                            val line = bridge.line()
                            if (line < 0 && _progress.value >= 0f) _progress.value = -1f  // it was no picture after all
                            val now = System.currentTimeMillis()
                            if (line > 0 && line != lastLine && (now - lastPreview > 250 || bridge.complete())) {
                                lastLine = line
                                lastPreview = now
                                _partial.value = bridge.partial()
                                _progress.value = line.toFloat() / bridge.height()
                                _live.value = snapshot(bridge, line)
                            }
                            if (bridge.complete()) {
                                save(bridge.pixels(), bridge.width(), bridge.height(), bridge.modeName())
                                bridge.reset()
                                lastLine = -1
                                _progress.value = -1f
                            }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Radio.loopError("SSTV", e)  // one bad round must not end the decoder
                    delay(100)
                }
            }
            } finally {
                // stopped in the middle of a picture: what was received of it is kept
                bridge.stop()
                bridge.ended()?.let { p -> runCatching { save(p.pixels, p.width, p.height, p.mode) } }
            }
        }
    }

    private var ending: Job? = null

    /** After [stop]: waits until what was received of the last picture is saved (a few seconds at most). */
    suspend fun awaitSaved() { withTimeoutOrNull(5_000) { ending?.join() } }

    /** Stops decoding and the audio tap. */
    fun stop() {
        job?.let { ending = it }
        job?.cancel()
        job = null
        Engine.setAudioTap(false)
        _level.value = 0f
        _progress.value = -1f
    }

    /** Deletes a picture from the gallery and the storage. */
    fun delete(img: SstvImage) {
        img.file.delete()
        _images.update { list -> list.filter { it.file != img.file } }
    }

    /** The first [lines] lines of the picture being received (live preview). */
    private fun snapshot(b: SstvBridge, lines: Int): ImageBitmap {
        val w = b.width()
        val h = b.height()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF0B0E12.toInt())
        bmp.setPixels(b.pixels(), 0, w, 0, 0, w, lines.coerceAtMost(h))
        return bmp.asImageBitmap()
    }

    /** Saves the first [height] lines of [pixels] as PNG. */
    private fun save(pixels: IntArray, width: Int, height: Int, mode: String) {
        val bmp = Bitmap.createBitmap(pixels, 0, width, width, height, Bitmap.Config.ARGB_8888)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val hz = freqHz()
        val f = File(dir, pictureFileName(stamp, mode, hz))
        runCatching { f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            .onFailure { AppLog.w("SSTV-Bild nicht gespeichert: ${it.message}") }
        AppLog.i("SSTV-Bild empfangen: $mode, $height Zeilen → ${f.name}")
        _images.update { (listOf(SstvImage(f, mode, System.currentTimeMillis(), hz)) + it).take(MAX_IMAGES) }
        dir.listFiles()?.sortedByDescending { it.name }?.drop(MAX_IMAGES)?.forEach { it.delete() }
    }

    /** Lists the saved pictures, newest first. */
    private fun loadImages(): List<SstvImage> = dir.listFiles { f -> f.name.endsWith(".png") }
        ?.sortedByDescending { it.name }
        ?.map(::pictureFromFile) ?: emptyList()

    private companion object {
        const val RATE = 48000
        const val BLOCK = 1024
        const val MAX_IMAGES = 300
    }
}
