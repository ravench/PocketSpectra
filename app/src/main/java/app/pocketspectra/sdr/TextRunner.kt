// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.rtty.AudioBaseband
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Reception of a text mode in SSB (RTTY, PSK31, Olivia, Hell, MFSK, DominoEX, MT63, NAVTEX): the USB audio of the analog receiver (48 kHz
 * audio tap, before squelch) goes to a decoder [D]. The text is kept in memory only (cleared with
 * [clear], gone when the app ends); [paused] freezes what is shown while decoding goes on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class TextRunner<D : AudioBaseband>(private val scope: CoroutineScope) {
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text
    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused

    private var job: Job? = null
    private var decoder: D? = null
    private val buffer = StringBuilder()  // everything received, also while paused

    /** A few times a second while running: what the tuning display shows (worker thread). */
    protected abstract fun show(d: D)

    /** Nothing runs any more. */
    protected abstract fun showIdle()

    /** Newly received text (worker thread). */
    protected open fun received(t: String, d: D) {}

    /** Reception with [d] is over (worker thread, nothing may suspend). */
    protected open fun ended(d: D) {}

    /** Starts reading the audio tap and decoding with what [make] gives (worker thread). */
    protected fun run(make: () -> D) {
        stop()
        Engine.setAudioTap(true)
        job = scope.launch(worker) {
            val d = make()
            decoder = d
            val buf = FloatArray(BLOCK)
            var lastShow = 0L
            try {
                while (isActive) {
                    val got = Engine.readAudioTap(buf)
                    if (got == 0) {
                        delay(15)
                        continue
                    }
                    d.process(buf, 0, got)
                    val t = d.takeText()
                    append(t)
                    received(t, d)
                    val now = System.currentTimeMillis()
                    if (now - lastShow > 200) {
                        lastShow = now
                        show(d)
                    }
                }
            } finally {
                ended(d)
                if (decoder === d) decoder = null
            }
        }
    }

    /** Stops decoding and the audio tap; the text stays. */
    open fun stop() {
        job?.cancel()
        job = null
        Engine.setAudioTap(false)
        showIdle()
    }

    /** Runs [change] on the running decoder, if there is one (worker thread). */
    protected fun change(change: (D) -> Unit) {
        scope.launch(worker) { decoder?.let(change) }
    }

    /** Runs [block] on the thread the decoder runs on. */
    protected fun onWorker(block: () -> Unit) {
        scope.launch(worker) { block() }
    }

    open fun clear() {
        onWorker {
            buffer.setLength(0)
            _text.value = ""
        }
    }

    open fun setPaused(on: Boolean) {
        _paused.value = on
        if (!on) onWorker { _text.value = buffer.toString() }
    }

    private fun append(t: String) {
        if (t.isEmpty()) return
        buffer.append(t)
        if (buffer.length > MAX_TEXT) {
            // cut at a line start so the first line shown is whole
            val cut = buffer.indexOf("\n", buffer.length - MAX_TEXT * 3 / 4).let { if (it < 0) buffer.length - MAX_TEXT * 3 / 4 else it + 1 }
            buffer.delete(0, cut)
        }
        if (!_paused.value) _text.value = buffer.toString()
    }

    protected fun spectrumOf(d: D): FloatArray = FloatArray(AudioBaseband.SPEC_BINS).also { d.spectrum(it) }

    companion object {
        const val RATE = 48000
        const val BLOCK = 4096
        const val MAX_TEXT = 20_000

        /** The receiver runs in USB this far below the middle of the signal: it comes out around 1000 Hz. */
        const val AUDIO_CENTER = 1_000L

        /** Filter of the receiver: 100-1900 Hz, any of these signals with room for the search. */
        const val BANDWIDTH = 1_800

        fun dialHz(center: Long): Long = center - AUDIO_CENTER
    }
}
