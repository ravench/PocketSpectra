// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import app.pocketspectra.AppLog
import app.pocketspectra.sdr.Engine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * The picture of a transport stream that the phone's own decoder makes (H.264, H.265): a view, and
 * behind it one decoder for all of them, which moves to the newest view (full screen) without a
 * break. The Linux edition has a file of the same name without a decoder.
 */
@Composable
fun TsVideoSurface(modifier: Modifier) {
    AndroidView(
        factory = { c ->
            TextureView(c).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var s: TsVideoDecoder.Target? = null
                    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { s = TsVideoDecoder.attach(t) }
                    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
                    override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
                    // released by the decoder once it draws elsewhere
                    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { s?.let(TsVideoDecoder::detach); s = null; return false }
                }
            }
        },
        modifier = modifier,
    )
}

/** Why there is no picture from the phone's decoder, for the screen; null: nothing wrong. */
object TsVideo {
    /** A decoder for H.264 and H.265 can be there at all (not in the Linux edition). */
    const val PLATFORM = true
    val error: StateFlow<String?> get() = TsVideoDecoder.error
}

internal object TsVideoDecoder {
    class Target(val texture: SurfaceTexture) { val surface = Surface(texture) }

    val error = MutableStateFlow<String?>(null)
    private val lock = Object()
    private var target: Target? = null
    private val gone = mutableListOf<Target>()
    private var worker: Thread? = null

    fun attach(t: SurfaceTexture): Target = synchronized(lock) {
        val n = Target(t)
        target = n
        if (worker == null) worker = thread(name = "ts-video") { run() }
        n
    }

    fun detach(t: Target) = synchronized(lock) {
        if (target === t) target = null
        gone += t
        if (worker == null) releaseGone(null)
    }

    /** Surfaces of closed views, except the one still drawn on. */
    private fun releaseGone(used: Target?) = synchronized(lock) {
        gone.removeAll { t -> (t !== used).also { if (it) { t.surface.release(); t.texture.release() } } }
    }

    private fun mime(type: Int) = if (type == 36) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC

    private fun run() {
        var codec: MediaCodec? = null
        var shown: Target? = null
        var buf = ByteBuffer.allocateDirect(1 shl 20)
        val unit = LongArray(5)
        val out = MediaCodec.BufferInfo()
        var pending = 0      // size of the unit in buf that waits for an input buffer
        var ready = -1       // output buffer that waits for its time
        var type = 0; var w = 0; var h = 0
        var alone = 0L       // since when no view is there
        var failures = 0
        fun close() {
            codec?.let { runCatching { it.stop() }; it.release() }
            codec = null
            ready = -1
            shown = null
        }
        while (true) {
            val want = synchronized(lock) { target }
            val now = System.nanoTime()
            if (want == null) {
                // a moment's grace: full screen opens a new view when the old one is gone
                if (alone == 0L) alone = now
                if (now - alone > 1_000_000_000L) synchronized(lock) {
                    if (target == null) {
                        close()
                        releaseGone(null)
                        error.value = null
                        worker = null
                        return
                    }
                }
            } else alone = 0
            try {
                if (want != null && codec != null && want !== shown) { codec!!.setOutputSurface(want.surface); shown = want }
                releaseGone(shown)
                if (pending == 0) {
                    val n = Engine.tsVideoUnit(buf, unit)
                    if (n < 0) { buf = ByteBuffer.allocateDirect(-n * 2); continue }
                    pending = n
                    if (n > 0) {
                        val key = unit[2] != 0L
                        val same = unit[0].toInt() == type && unit[3].toInt() == w && unit[4].toInt() == h
                        if (key && (codec == null || !same)) {
                            close()
                            type = unit[0].toInt(); w = unit[3].toInt(); h = unit[4].toInt()
                            codec = want?.let { open(type, w, h, it) }
                            shown = want.takeIf { codec != null }
                        } else if (unit[2] == 2L) { ready = -1; codec?.flush() }
                    }
                }
                val c = codec
                if (c == null) {  // nothing to decode with before the next key picture
                    if (pending == 0) Thread.sleep(20)
                    pending = 0
                    continue
                }
                if (pending > 0) {
                    val i = c.dequeueInputBuffer(0)
                    if (i >= 0) {
                        val b = c.getInputBuffer(i)!!
                        val n = pending.takeIf { it <= b.capacity() } ?: 0
                        b.clear(); buf.position(0); buf.limit(n); b.put(buf); buf.clear()
                        c.queueInputBuffer(i, 0, n, unit[1] * 100 / 9, 0)
                        pending = 0
                    }
                }
                if (ready < 0) ready = c.dequeueOutputBuffer(out, 5_000).coerceAtLeast(-1) else Thread.sleep(3)
                if (ready >= 0) {
                    val due = Engine.tsClock() + out.presentationTimeUs * 1000
                    val wait = due - System.nanoTime()
                    if (wait < 50_000_000L) {
                        if (wait > -150_000_000L) c.releaseOutputBuffer(ready, due) else c.releaseOutputBuffer(ready, false)
                        ready = -1
                        failures = 0
                        if (error.value != null) error.value = null
                    }
                }
            } catch (e: IllegalStateException) {  // MediaCodec.CodecException too: start again at the next key picture
                AppLog.w("Videodecoder: ${e.message}")
                close()
                pending = 0
                if (++failures == 5) error.value = "MediaCodec: ${e.message}"
                Thread.sleep(200)
            }
        }
    }

    private fun open(type: Int, w: Int, h: Int, t: Target): MediaCodec? {
        val f = MediaFormat.createVideoFormat(mime(type), w.coerceAtLeast(16), h.coerceAtLeast(16))
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(1 shl 20, w * h))
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f)
        return try {
            (if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(mime(type))).also { c ->
                try { c.configure(f, t.surface, null, 0); c.start() } catch (e: Exception) { c.release(); throw e }
                AppLog.i("Videodecoder ${c.name}, $w x $h")
            }
        } catch (e: Exception) {
            if (error.value == null) AppLog.w("Kein Videodecoder für ${mime(type)} $w x $h: ${e.message}")
            error.value = "${if (type == 36) "H.265" else "H.264"} $w × $h"
            null
        }
    }
}
