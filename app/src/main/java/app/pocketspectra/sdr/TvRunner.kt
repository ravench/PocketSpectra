// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.pocketspectra.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Colour system found in the signal. */
enum class TvColour { NONE, PAL, NTSC }

/**
 * State of the television receiver (jni.cpp tvStatus): [lines] 625 or 525 (0: no line sync),
 * [snrDb] of the picture, [pictures] since the start, [soundHz] the sound carrier (0: none),
 * [offsetHz] how far the vision carrier lies from the tuned frequency (AM only), [fm] what runs.
 */
data class TvStats(
    val lines: Int = 0,
    val picture: Boolean = false,
    val colour: TvColour = TvColour.NONE,
    val interlaced: Boolean = false,
    val inverted: Boolean = false,
    val snrDb: Float = 0f,
    val pictures: Int = 0,
    val soundHz: Int = 0,
    val offsetHz: Int = 0,
    val fm: Boolean = true,
)

/** The receiver's setting: FM (amateur television) or AM (terrestrial and cable), FM with de-emphasis. */
data class TvSettings(val freq: Long, val fm: Boolean = true, val deemphasis: Boolean = true)

/** A picture on the screen: [height] of the 720 x 576 pixels are used (480 with 525 lines), always shown 4:3. */
class TvPicture(val image: ImageBitmap, val height: Int)

/** Polls the television receiver of the engine (mode TV, atv_rx.h): its state, and the picture while a screen shows it. */
class TvRunner(private val dir: File, private val scope: CoroutineScope) {
    private val _stats = MutableStateFlow(TvStats())
    val stats: StateFlow<TvStats> = _stats
    private val _picture = MutableStateFlow<TvPicture?>(null)
    val picture: StateFlow<TvPicture?> = _picture
    private var job: Job? = null
    private val px = IntArray(WIDTH * HEIGHT)
    @Volatile private var height = 0

    fun start() {
        stop()
        _stats.value = TvStats()
        _picture.value = null
        height = 0
        job = scope.launch(Dispatchers.Default) {
            // two bitmaps in turn: the one on the screen is never written to
            val bmp = Array(2) { Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888) }
            val img = bmp.map { it.asImageBitmap() }
            var seq = 0L
            var k = 0
            var round = 0
            while (isActive) {
                pollRound("TV") {
                    if (round++ % 12 == 0) handle(Engine.tvStatus())
                    if (_picture.subscriptionCount.value > 0) {
                        val r = synchronized(px) { Engine.tvPicture(px, seq) }
                        if (r > 0) {
                            seq = r / 1000
                            height = (r % 1000).toInt().coerceIn(1, HEIGHT)
                            k = 1 - k
                            synchronized(px) { bmp[k].setPixels(px, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
                            _picture.value = TvPicture(img[k], height)
                        }
                    }
                }
                delay(POLL_MS)
            }
        }
    }

    /** Stops polling; the last picture and its state stay on the screen. */
    fun stop() {
        job?.cancel()
        job = null
    }

    internal fun handle(v: IntArray) {
        if (v.size < 10) return
        _stats.value = TvStats(
            lines = v[0],
            picture = v[1] != 0,
            colour = TvColour.entries.getOrElse(v[2]) { TvColour.NONE },
            interlaced = v[3] != 0,
            inverted = v[4] != 0,
            snrDb = v[5] / 10f,
            pictures = v[6],
            soundHz = v[7],
            offsetHz = v[8],
            fm = v[9] != 0,
        )
    }

    /** Keeps the picture on the screen as a PNG of 4:3; null when there is none or it cannot be written. */
    fun keep(freqHz: Long): SstvImage? {
        val h = height.takeIf { it > 0 } ?: return null
        val full = Bitmap.createBitmap(synchronized(px) { px.copyOf() }, 0, WIDTH, WIDTH, h, Bitmap.Config.ARGB_8888)
        val name = "TV " + (if (h > 500) "625" else "525")
        val now = System.currentTimeMillis()
        val f = File(dir.apply { mkdirs() }, pictureFileName(SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(now)), name, freqHz))
        return runCatching {
            f.outputStream().use { full.compress(Bitmap.CompressFormat.PNG, 100, it) }
            dir.listFiles()?.sortedByDescending { it.name }?.drop(MAX_IMAGES)?.forEach { it.delete() }
            SstvImage(f, name, now, freqHz)
        }.onFailure { AppLog.w("Fernsehbild nicht gespeichert: ${it.message}") }.getOrNull()
    }

    companion object {
        const val WIDTH = 720
        const val HEIGHT = 576
        private const val POLL_MS = 20L
        private const val MAX_IMAGES = 100

        /** Rate from which the whole channel fits (AtvRx::kWideRate): FM needs it. */
        const val RATE_WIDE = 16_000_000
        /** AM: the vision carrier lies this far below the stick's centre (AtvRx::amBelow). */
        fun amBelow(wide: Boolean): Long = if (wide) 2_250_000L else 700_000L

        /** The highest frequency of a HackRF (RTL sticks: MAX_FREQ_HZ). */
        const val HACKRF_MAX_HZ = 6_000_000_000L
    }
}
