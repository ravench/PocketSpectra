// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** A programme of the transport stream; codec names empty where there is no picture or sound. */
data class TsService(val id: Int, val name: String, val provider: String, val scrambled: Boolean, val video: String, val audio: String)

/**
 * State of the transport stream player (ts_player.h). It serves every receiver that feeds the engine's
 * player with packets, DVB-S/S2 first.
 */
data class TsInfo(
    val packets: Long = 0,
    /** breaks in the packets' counters, and packets of the chosen programme that are scrambled */
    val gaps: Long = 0,
    val scrambledPackets: Long = 0,
    val bitrate: Int = 0,
    val service: Int = 0,
    val network: String = "",
    val video: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val parW: Int = 1,
    val parH: Int = 1,
    val fps: Float = 0f,
    val audio: String = "",
    val audioRate: Int = 0,
    val channels: Int = 0,
    val audioErrors: Long = 0,
    val services: List<TsService> = emptyList(),
) {
    val current: TsService? get() = services.firstOrNull { it.id == service }
    /** width : height as shown; 16:9 until the picture says otherwise */
    val aspect: Float get() = if (width > 0 && height > 0) (width.toFloat() * parW / (height * parH)).coerceIn(0.5f, 4f) else 16f / 9f
    /** MPEG-1 and MPEG-2 are decoded by the engine, the others by the phone */
    val softVideo: Boolean get() = video == "MPEG-1" || video == "MPEG-2"
}

/** Polls the engine's transport stream player: its state, and MPEG-1/2 pictures while a screen shows them. */
class TsRunner(private val scope: CoroutineScope) {
    private val _info = MutableStateFlow(TsInfo())
    val info: StateFlow<TsInfo> = _info
    private val _picture = MutableStateFlow<ImageBitmap?>(null)
    /** the last MPEG-1/2 picture */
    val picture: StateFlow<ImageBitmap?> = _picture
    private var job: Job? = null

    fun start() {
        stop()
        _info.value = TsInfo()
        _picture.value = null
        job = scope.launch(Dispatchers.Default) {
            val size = IntArray(4)
            var bmp = arrayOfNulls<Bitmap>(2)
            var k = 0
            var round = 0
            while (isActive) {
                pollRound("TS") {
                    if (round++ % 25 == 0) handle(String(Engine.tsPoll(), Charsets.UTF_8))
                    if (_info.value.softVideo && _picture.subscriptionCount.value > 0) Engine.tsPicture(size)?.let { px ->
                        val (w, h) = size
                        if (w <= 0 || h <= 0 || px.size < w * h) return@let
                        // two bitmaps in turn: the one on the screen is never written to
                        k = 1 - k
                        val b = bmp[k]?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp[k] = it }
                        b.setPixels(px, 0, w, 0, 0, w, h)
                        _picture.value = b.asImageBitmap()
                    }
                }
                delay(POLL_MS)
            }
            bmp = arrayOfNulls(2)
        }
    }

    /** Stops polling; the last picture stays. */
    fun stop() {
        job?.cancel()
        job = null
    }

    /** Plays this programme; 0: the first one with a picture. */
    fun select(id: Int) = Engine.tsSelect(id)

    /** One state record of the engine: fields 0x1F, programmes 0x1E (TsPlayer::state). */
    internal fun handle(raw: String) {
        val parts = raw.split('\u001e')
        val f = parts[0].split('\u001f')
        if (f.size < 16) return
        fun i(k: Int) = f[k].toIntOrNull() ?: 0
        fun l(k: Int) = f[k].toLongOrNull() ?: 0L
        _info.value = TsInfo(
            packets = l(0), gaps = l(1), scrambledPackets = l(2), bitrate = i(3), service = i(4), network = f[5],
            video = f[6], width = i(7), height = i(8), parW = i(9).coerceAtLeast(1), parH = i(10).coerceAtLeast(1), fps = f[11].toFloatOrNull() ?: 0f,
            audio = f[12], audioRate = i(13), channels = i(14), audioErrors = l(15),
            services = parts.drop(1).mapNotNull { p ->
                val s = p.split('\u001f')
                if (s.size < 6) null else TsService(s[0].toIntOrNull() ?: 0, s[1], s[2], s[3] == "1", s[4], s[5])
            },
        )
    }

    private companion object {
        const val POLL_MS = 20L
    }
}
