// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.i18n.tr

import app.pocketspectra.data.countOf

import app.pocketspectra.AppLog
import app.pocketspectra.data.Demod
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext

/** One channel to scan. */
data class ScanChannel(val freq: Long, val demod: Demod, val bandwidth: Int, val name: String = "")

/** A channel the scanner found busy, with the time and strength of the last activity. */
data class ScanHit(
    val freq: Long,
    val name: String,
    val demod: Demod,
    val bandwidth: Int,
    val lastSeen: Long,
    val bestSnr: Float,
    val count: Int,
    /** recognised as an unmodulated carrier and locked out */
    val carrier: Boolean = false,
    /** above the threshold, but the activity check did not recognise the signal (see [Scanner.Activity.recordUnverified]) */
    val unverified: Boolean = false,
    /** how far beside [freq] the signal was found, in Hz (see [Scanner.Activity.hit]) */
    val offsetHz: Int = 0,
)

/**
 * [hits] with [ch] added or refreshed at the top (at most 100). A hit that was recognised once
 * stays recognised when the channel is later only seen as a carrier. A strong signal is above the
 * threshold on the channels beside its own too: an unrecognised carrier within one channel width
 * of another hit is the same signal, the recognised or stronger of the two stays.
 */
internal fun mergeHit(hits: List<ScanHit>, ch: ScanChannel, snr: Float, now: Long, unverified: Boolean = false, offsetHz: Int = 0): List<ScanHit> {
    val old = hits.firstOrNull { it.freq == ch.freq }
    fun near(h: ScanHit) = h.freq != ch.freq && abs(h.freq - ch.freq) <= ch.bandwidth
    val isCarrier = unverified && old?.unverified != false
    if (isCarrier && hits.any { near(it) && (!it.unverified || it.bestSnr >= snr) }) return hits
    val hit = ScanHit(
        ch.freq, ch.name, ch.demod, ch.bandwidth, now,
        max(old?.bestSnr ?: snr, snr), (old?.count ?: 0) + 1,
        unverified = isCarrier, offsetHz = if (isCarrier) 0 else if (unverified) old?.offsetHz ?: 0 else offsetHz,
    )
    return (listOf(hit) + hits.filter { it.freq != ch.freq && !(near(it) && it.unverified) }).take(100)
}

/**
 * What a search knows about a channel whose activity check failed: [fails] in consecutive sweeps
 * (the last in [lastSweep]), how often it has been skipped ([level]) and until when ([until], ms).
 */
internal data class SkipState(val fails: Int, val lastSweep: Long, val level: Int, val until: Long)

/**
 * One more failed check of a channel in [sweep]. Failures count only in consecutive sweeps (a gap
 * starts again at one). At [failsToSkip] the channel is skipped: [baseMs] the first time, doubled
 * for every further skip up to [maxMs]; the count starts again. fails = 0 means "skipped now".
 */
internal fun failedCheck(old: SkipState?, sweep: Long, failsToSkip: Int, now: Long, baseMs: Long, maxMs: Long): SkipState {
    val fails = if (old != null && old.fails > 0 && old.lastSweep >= sweep - 1) old.fails + 1 else 1
    if (fails < failsToSkip) return SkipState(fails, sweep, old?.level ?: 0, old?.until ?: 0)
    val level = (old?.level ?: 0) + 1
    return SkipState(0, sweep, level, now + minOf(baseMs shl minOf(level - 1, 20), maxMs))
}

/** Channels that can be measured with one stick centre frequency. */
internal class ScanWindow(val center: Long, val channels: List<ScanChannel>)

/**
 * The usable part of a stick window: from [SCAN_HOLE_HZ] to [scanEdgeHz] on both sides of the
 * centre (the same limits as Engine::analogTune: the DC spike in the middle, the band edges).
 */
internal const val SCAN_HOLE_HZ = 151_000L
internal fun scanEdgeHz(rate: Int): Long = (rate * 0.40).toLong() - 101_000

/** Groups sorted channels so each window needs one retune, avoiding the DC spike and band edges. */
internal fun planScanWindows(channels: List<ScanChannel>, rate: Int): List<ScanWindow> {
    val edge = scanEdgeHz(rate)
    val hole = SCAN_HOLE_HZ
    // below about 630 kS/s no channel fits between hole and edge: the loop would never end
    require(edge > hole + 1_000) { "Abtastrate $rate zu klein für den Suchlauf" }
    val remaining = channels.toMutableList()
    val out = mutableListOf<ScanWindow>()
    while (remaining.isNotEmpty()) {
        val first = remaining.first().freq
        // the window sits above its first channel; near the top of the tuner it moves down so the
        // stick is never tuned past MAX_FREQ_HZ (below the first channel when that is in the top hole)
        var center = minOf(first + edge - 1_000, MAX_FREQ_HZ)
        if (first > center - hole) center = first - hole - 1_000
        val inWin = remaining.filter { abs(it.freq - center) in hole until edge }
        out += ScanWindow(center, inWin)
        remaining.removeAll(inWin.toSet())
    }
    return out
}

/** Noise floor of a spectrum: the lower quartile of all bins (busy channels do not raise it); [sorted] is scratch space. */
internal fun scanNoiseFloor(spec: FloatArray, sorted: FloatArray = FloatArray(spec.size)): Float {
    System.arraycopy(spec, 0, sorted, 0, spec.size)
    sorted.sort(0, spec.size)
    return sorted[spec.size / 4]
}

/**
 * Level and spread of empty channels: the spectrum is averaged over channel-wide groups of
 * bins (like a channel measurement), relative to [floor]; most groups are empty, so the median
 * is the typical empty channel and median minus 10 % quantile its fluctuation. [groups]: scratch.
 */
internal fun scanChannelNoise(spec: FloatArray, widthHz: Int, rate: Int, floor: Float, groups: FloatArray = FloatArray(spec.size)): Pair<Float, Float> {
    val m = max(1, (widthHz / (rate.toDouble() / spec.size)).toInt())
    var k = 0
    var i = 0
    while (i + m <= spec.size) {
        var sum = 0.0
        for (j in i until i + m) sum += 10.0.pow(spec[j] / 10.0)
        groups[k++] = (10 * log10(sum / m)).toFloat() - floor
        i += m
    }
    if (k < 5) return 0f to 0f
    val g = groups.copyOf(k).also { it.sort() }
    return g[k / 2] to (g[k / 2] - g[k / 10])
}

/** Power of [ch] (mean over its bandwidth) relative to the noise floor, in dB, in a spectrum taken at [center]. */
internal fun scanChannelSnr(spec: FloatArray, ch: ScanChannel, center: Long, rate: Int, floor: Float): Float {
    val n = spec.size
    val binHz = rate.toDouble() / n
    fun bin(hz: Long) = ((hz - center) / binHz + n / 2).toInt().coerceIn(0, n - 1)
    val half = max(app.pocketspectra.data.channelWidth(ch.bandwidth) / 2, (binHz / 2).toInt())
    val a = bin(ch.freq - half)
    val b = max(bin(ch.freq + half), a)
    var sum = 0.0
    for (i in a..b) sum += 10.0.pow(spec[i] / 10.0)
    return (10 * log10(sum / (b - a + 1))).toFloat() - floor
}

/** Scanner state for the UI: running, what it hears, hold, locked-out channels, hits. */
data class ScanState(
    val running: Boolean = false,
    val status: String = "",
    val current: ScanChannel? = null,  // channel being listened to
    val hold: Boolean = false,
    val snr: Float = 0f,
    val channels: Int = 0,
    val windows: Int = 0,
    val window: Int = 0,              // window being looked at, 1..windows
    val sweepMs: Long = 0,            // time for one pass over all channels
    val hits: List<ScanHit> = emptyList(),
    val locked: Set<Long> = emptySet(),
    /** searches with an activity check: channels skipped for now because their check kept failing */
    val skipped: Set<Long> = emptySet(),
    /** automatic squelch on, threshold in use, rejected false alarms, learnt carriers */
    val auto: Boolean = true,
    val threshold: Float = 0f,
    val falseAlarms: Int = 0,
    val carriers: Set<Long> = emptySet(),
)

/**
 * Spectrum-based scanner. The stick sees ~1 MHz of usable bandwidth at once, so instead of
 * tuning channel by channel the channels are grouped into windows: one retune, one fresh FFT,
 * and every channel in the window is measured against the noise floor. When a channel is busy
 * the receiver demodulates it until it has been quiet for the hang time.
 */
class Scanner(private val scope: CoroutineScope) {
    /** Callbacks into [Radio]: the scanner only measures and decides, Radio tunes and updates the UI. */
    interface Host {
        /** The stick moved to a new window centred at [center]. */
        fun onWindow(center: Long)
        /** The scanner listens to [ch] (UI shows it). */
        fun onListen(ch: ScanChannel, center: Long)
        /** The scan ended; restore normal listening. */
        fun onScanStopped()
    }

    /**
     * Decides instead of the signal detector whether a busy channel is wanted and still active,
     * e.g. the DMR/dPMR channel scan: only channels with digital sync words count.
     */
    interface Activity {
        /** Called right after tuning to a busy channel: is it the wanted kind of signal? */
        suspend fun verify(): Boolean
        /** Called about every 50 ms while listening: is it still active? */
        fun active(): Boolean
        /** Channels that fail [verify] are still listed as hits, marked [ScanHit.unverified]. */
        val recordUnverified: Boolean get() = false
        /** The scan ends on the first verified channel and stays there (Host.onScanStopped follows). */
        val stopOnHit: Boolean get() = false
        /**
         * Failed checks on one channel in consecutive sweeps after which it is skipped for a while
         * (see [Scanner]: temporary, released by [Scanner.releaseSkipped] and every new search).
         */
        val failsToSkip: Int get() = 2
        /**
         * Called after a successful [verify]: the channel the hit is listed under (the scanned one,
         * or another when the signal sits beside it) and how far beside that the signal is, in Hz.
         */
        fun hit(ch: ScanChannel): Pair<ScanChannel, Int> = ch to 0
    }

    private var activity: Activity? = null

    private val _state = MutableStateFlow(ScanState())
    val state: StateFlow<ScanState> = _state
    private var job: Job? = null
    @Volatile private var skipReq = false

    val running: Boolean get() = job?.isActive == true

    private var squelch = AutoSquelch(true, 10f)
    /**
     * Searches with an activity check: a channel whose check fails in [Activity.failsToSkip]
     * consecutive sweeps is skipped for [SKIP_BASE_MS], then checked again; each further skip of
     * the same channel doubles the time up to [SKIP_MAX_MS]. So a line that is never the wanted
     * signal (the stick's own clock harmonic) costs one check every few minutes instead of one per
     * sweep, and a real station that was too weak at first (a sonde just after launch, a fringe
     * repeater) is always checked again. A passed check forgets the channel. Nothing of this
     * outlives the search: every start and [releaseSkipped] clears it.
     */
    private val skips = java.util.concurrent.ConcurrentHashMap<Long, SkipState>()
    @Volatile private var sweep = 0L
    /** first skip (tests shorten it) */
    internal var skipBaseMs = SKIP_BASE_MS

    /**
     * Starts scanning [channels]. A channel is looked at when it is above the noise floor by the
     * threshold ([auto]: follows the noise, else [thresholdDb]); with [auto] the signal detector
     * then checks that it is a real transmission (NFM noise quieting, AM carrier) and learns
     * unmodulated carriers. The scanner stays on a channel until it has been quiet for [hangMs].
     */
    fun start(channels: List<ScanChannel>, auto: Boolean, thresholdDb: Float, hangMs: Int, host: Host, activity: Activity? = null) {
        stop()
        this.activity = activity
        skips.clear()
        sweep = 0
        _state.update { it.copy(skipped = emptySet()) }
        if (channels.isEmpty()) return
        val sorted = channels.distinctBy { it.freq }.sortedBy { it.freq }
        // what was learnt (carriers, false alarm level) stays while the settings stay the same
        if (squelch.auto != auto || (!auto)) squelch = AutoSquelch(auto, thresholdDb)
        _state.update { it.copy(running = true, status = tr("Starte …"), current = null, hold = false, channels = sorted.size, auto = auto) }
        AppLog.i("Scanner: ${countOf(sorted.size, "Kanal", "Kanäle")}, Schwelle ${if (auto) "automatisch" else "$thresholdDb dB"}, Nachlauf $hangMs ms")
        val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
        stopFlag = stopped
        this.host = host
        job = scope.launch(RunFlag(stopped)) {
            try {
                run(sorted, thresholdDb, hangMs, host)
            } finally {
                // nothing is skipped once the search has ended (the next start begins afresh anyway)
                skips.clear()
                _state.update { it.copy(running = false, current = null, hold = false, status = tr("Gestoppt"), skipped = emptySet()) }
                // ended by itself: restore here. Ended by stop(): stop() already did it, and by now
                // another function may run that must not be unmuted or retuned
                if (!stopped.get()) {
                    Engine.setAudioMuted(false)
                    host.onScanStopped()
                }
            }
        }
    }

    private var stopFlag: java.util.concurrent.atomic.AtomicBoolean? = null
    private var host: Host? = null

    /**
     * Stops the scan at once: unmutes and calls Host.onScanStopped() (normal listening) on the
     * caller's thread, so the next function starts from a clean state; the scan coroutine ends
     * without touching the receiver again.
     */
    fun stop() {
        val j = job ?: return
        job = null
        skips.clear()
        _state.update { it.copy(skipped = emptySet()) }
        // under the lock of [mute]: a mute the scan is just making lands before this unmute
        val restore = synchronized(muteLock) {
            (stopFlag?.getAndSet(true) == false && j.isActive).also { r ->
                j.cancel()
                if (r) Engine.setAudioMuted(false)
            }
        }
        if (restore) host?.onScanStopped()
    }

    /** The stop flag of the scan a coroutine belongs to. */
    private class RunFlag(val stopped: java.util.concurrent.atomic.AtomicBoolean) :
        kotlin.coroutines.AbstractCoroutineContextElement(RunFlag) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<RunFlag>
    }

    private val muteLock = Any()

    /** Mute or unmute from the scan, never after [stop] has unmuted: a cancelled scan may still be mid-step. */
    private suspend fun mute(on: Boolean) {
        val flag = kotlinx.coroutines.currentCoroutineContext()[RunFlag]?.stopped
        synchronized(muteLock) { if (flag?.get() != true) Engine.setAudioMuted(on) }
    }

    /** "Weiter": leaves the current channel and continues scanning. */
    fun skip() { skipReq = true }

    /** "Halten": stays on the current channel until released. */
    fun toggleHold() = _state.update { it.copy(hold = !it.hold) }

    /** Excludes the channel currently heard for the rest of the session. */
    fun lockCurrent() {
        val c = _state.value.current ?: return
        _state.update { it.copy(locked = it.locked + c.freq) }
        skipReq = true
    }

    /** Releases all locked-out channels (also learnt carriers). */
    fun unlockAll() {
        _state.value.carriers.forEach { squelch.forget(it) }
        releaseSkipped()
        _state.update { s -> s.copy(locked = emptySet(), carriers = emptySet(), hits = s.hits.map { it.copy(carrier = false) }) }
    }

    /** Releases one learnt carrier (the user says it is a real channel). */
    fun release(freq: Long) {
        squelch.forget(freq)
        skips.remove(freq)
        _state.update { it.copy(skipped = it.skipped - freq) }
        _state.update { s ->
            s.copy(
                locked = s.locked - freq, carriers = s.carriers - freq,
                hits = s.hits.map { if (it.freq == freq) it.copy(carrier = false) else it },
            )
        }
    }

    /** Checks every skipped channel again from the next sweep on (the user says they may be real). */
    fun releaseSkipped() {
        skips.clear()
        _state.update { it.copy(skipped = emptySet()) }
    }

    /** Clears the list of found channels. */
    fun clearHits() = _state.update { it.copy(hits = emptyList()) }

    // ------------------------------------------------------------------

    private val spec = FloatArray(NativeSdr.SPECTRUM_BINS)
    private val sorted = FloatArray(NativeSdr.SPECTRUM_BINS)

    /** Waits for a spectrum computed entirely after the last retune. */
    private suspend fun freshSpectrum(after: Int, frames: Int = 2): Int? {
        var waited = 0
        // over rtl_tcp the old samples in the network buffers are skipped first: allow longer
        val limit = if (Radio.source.value.network) 2500 else 600
        while (waited < limit) {
            val id = Engine.peekSpectrum(spec)
            if (id - after >= frames) return id
            delay(10)
            waited += 10
        }
        return null
    }

    private fun noiseFloor(): Float = scanNoiseFloor(spec, sorted)

    private val groups = FloatArray(NativeSdr.SPECTRUM_BINS)

    private fun channelNoise(widthHz: Int, rate: Int, floor: Float): Pair<Float, Float> = scanChannelNoise(spec, widthHz, rate, floor, groups)

    private fun snr(ch: ScanChannel, center: Long, rate: Int, floor: Float): Float = scanChannelSnr(spec, ch, center, rate, floor)

    /**
     * Scan loop: for each window retune, wait for a fresh spectrum, measure every channel; listen
     * to the strongest busy one until it is quiet for the hang time (or skipped), then go on.
     */
    private suspend fun kotlinx.coroutines.CoroutineScope.run(
        channels: List<ScanChannel>,
        threshold: Float,
        hangMs: Int,
        host: Host,
    ) {
        mute(true)
        Engine.setSquelch(-200f)  // the scanner mutes by itself
        val rate = Engine.sampleRate()
        val windows = planScanWindows(channels, rate)
        _state.update { it.copy(windows = windows.size) }
        var sweepStart = System.currentTimeMillis()
        var idx = 0
        // channels already heard during the current visit of a window: each is heard at most once,
        // then the scanner moves on, so busy windows cannot keep it from the rest of the band
        val heardInVisit = HashSet<Long>()
        var revisit = false
        while (isActive) {
            if (idx == 0 && windows.size > 1) {
                val now = System.currentTimeMillis()
                _state.update { it.copy(sweepMs = now - sweepStart) }
                sweepStart = now
            }
            if (idx == 0 && !revisit) sweep++
            val w = windows[idx]
            val number = idx + 1
            idx = (idx + 1) % windows.size
            if (!revisit) heardInVisit.clear()
            revisit = false
            val locked = _state.value.locked
            val nowMs = System.currentTimeMillis()
            val skippedNow = skips.filterValues { it.until > nowMs }.keys.toSet()
            if (skippedNow != _state.value.skipped) _state.update { it.copy(skipped = skippedNow) }
            val candidates = w.channels.filter { it.freq !in locked && it.freq !in heardInVisit && it.freq !in skippedNow }
            if (candidates.isEmpty()) {
                if (windows.size == 1) delay(200)
                continue
            }

            val before = Engine.peekSpectrum(spec)
            currentCoroutineContext().ensureActive()  // stopped meanwhile: do not retune
            Engine.setHwFrequency(w.center)
            host.onWindow(w.center)
            _state.update {
                it.copy(
                    current = null, snr = 0f, window = number,
                    status = tr("Suche {0} – ", app.pocketspectra.data.formatFreq(w.channels.first().freq)) +
                        app.pocketspectra.data.formatFreq(w.channels.last().freq),
                )
            }
            freshSpectrum(before) ?: continue
            val floor = noiseFloor()
            val (level, spread) = channelNoise(app.pocketspectra.data.channelWidth(candidates.first().bandwidth), rate, floor)
            val thr = squelch.threshold(level, spread, System.currentTimeMillis())
            if (thr != _state.value.threshold) _state.update { it.copy(threshold = thr) }
            val best = candidates.map { it to snr(it, w.center, rate, floor) }.maxByOrNull { it.second } ?: continue
            if (best.second < thr) continue

            val ch = best.first
            val r = listen(ch, w.center, rate, thr, hangMs, host)
            when (r.outcome) {
                Outcome.FOUND -> return  // the caller's finally block hands over to the host
                Outcome.FALSE_ALARM -> if (activity == null) {
                    squelch.onFalseAlarm(System.currentTimeMillis())
                    _state.update { it.copy(falseAlarms = squelch.falseAlarms) }
                }  // with an activity check: just another kind of signal, the threshold stays
                Outcome.ENDLESS -> {
                    AppLog.i("Scanner: Dauersignal auf ${ch.freq} Hz gesperrt")
                    _state.update { it.copy(locked = it.locked + ch.freq) }
                }
                Outcome.SKIPPED -> {
                    val until = skips[ch.freq]?.until ?: 0
                    AppLog.i("Scanner: ${ch.freq} Hz übersprungen bis in ${(until - System.currentTimeMillis()) / 1000} s (Prüfung gescheitert)")
                    _state.update { it.copy(skipped = it.skipped + ch.freq) }
                }
                else -> if (r.detector) when (squelch.onListenEnd(ch.freq, r.unmodulatedMs, r.modulated)) {
                    AutoSquelch.Verdict.LOCK_CARRIER -> lockCarrier(ch.freq, "unmoduliert")
                    else -> {}
                }
            }
            // the window is examined again right away for other active channels (not this one)
            heardInVisit += best.first.freq
            if (heardInVisit.size < MAX_PER_VISIT) {
                revisit = true
                idx = (idx - 1 + windows.size) % windows.size
            }
        }
    }

    private enum class Outcome { NORMAL, ENDLESS, FALSE_ALARM, FOUND, SKIPPED }

    /** How a listen ended; [detector] = the signal detector judged it (NFM/AM with automatic squelch). */
    private class ListenResult(val outcome: Outcome, val detector: Boolean = false, val unmodulatedMs: Long = 0, val modulated: Boolean = false)

    /**
     * Demodulates [ch] until it is quiet for the hang time. With the automatic squelch the signal
     * detector first checks for up to ~0.6 s that it is a real transmission (else: false alarm,
     * nothing recorded) and then decides "active" instead of the power; a channel that stays strong
     * and unmodulated for [AutoSquelch.CARRIER_MS] is left early (carrier learning).
     */
    private suspend fun listen(ch: ScanChannel, center: Long, rate: Int, threshold: Float, hangMs: Int, host: Host): ListenResult {
        skipReq = false
        val start = System.currentTimeMillis()
        var quietSeen = false
        currentCoroutineContext().ensureActive()
        Engine.setDemod(ch.demod.id, ch.bandwidth)
        Engine.analogTune(ch.freq)
        host.onListen(ch, center)
        val ext = activity
        // the signal detector exists for NFM and AM: with the automatic squelch it decides; with a
        // manual threshold the power decides, and the detector still tells an unmodulated carrier
        val hasDet = ext == null && Engine.scanDetect()[0] >= 0f
        val useDet = hasDet && squelch.auto
        if (ext != null) {
            _state.update { it.copy(current = ch, status = tr("Prüfe …")) }
            if (!ext.verify()) {
                if (ext.recordUnverified) recordHit(ch, threshold, unverified = true)
                // a line that is always there and never the wanted signal (the stick's own clock
                // harmonics, a charger) would stop the search in every sweep: after failed checks
                // in consecutive sweeps it is skipped for a while (see [skips])
                val next = failedCheck(skips[ch.freq], sweep, ext.failsToSkip, System.currentTimeMillis(), skipBaseMs, SKIP_MAX_MS)
                skips[ch.freq] = next
                return ListenResult(if (next.fails == 0) Outcome.SKIPPED else Outcome.FALSE_ALARM)
            }
            skips.remove(ch.freq)
        }
        if (useDet) {
            _state.update { it.copy(current = ch, status = tr("Prüfe …")) }
            if (!verify()) return ListenResult(Outcome.FALSE_ALARM, true)
        }
        val (listed, beside) = ext?.hit(ch) ?: (ch to 0)
        recordHit(listed, threshold, offsetHz = beside)
        if (ext?.stopOnHit == true) return ListenResult(Outcome.FOUND)
        var lastActive = System.currentTimeMillis()
        var unmodSince = 0L
        var unmodMs = 0L
        var modulated = false
        var id = Engine.peekSpectrum(spec)
        while (scope.isActive && job?.isActive == true) {
            if (skipReq) { skipReq = false; break }
            val next = freshSpectrum(id, 1) ?: break
            id = next
            val floor = noiseFloor()
            val s = snr(ch, center, rate, floor)
            val now = System.currentTimeMillis()
            var present = false
            if (hasDet) {
                val d = Engine.scanDetect()
                present = d[1] > 0.5f
                if (d[2] > 0.5f) modulated = true
                // strong and unmodulated: count how long in a row
                if (present && d[2] < 0.5f && d[0] >= 0.9f) {
                    if (unmodSince == 0L) unmodSince = now
                    unmodMs = maxOf(unmodMs, now - unmodSince)
                } else unmodSince = 0L
            }
            val active = if (ext != null) ext.active() else if (useDet) present else s >= threshold - 3f  // hysteresis
            mute(!active)
            if (active) lastActive = now else quietSeen = true
            val st = _state.value
            _state.update {
                it.copy(
                    current = ch, snr = s,
                    status = if (st.hold) tr("Gehalten") else if (active) tr("Empfang") else tr("Nachlauf …"),
                )
            }
            if (active) updateHitSnr(ch.freq, s)
            if (st.hold) continue
            if (now - lastActive > hangMs) break
            if (hasDet && !modulated && unmodMs >= AutoSquelch.CARRIER_MS) break  // looks like a carrier
            // a long QSO on a digital repeater is no stuck carrier: only without the activity check
            if (ext == null && !quietSeen && now - start > MAX_CONTINUOUS_MS) {
                mute(true)
                return ListenResult(Outcome.ENDLESS)
            }
        }
        mute(true)
        return ListenResult(Outcome.NORMAL, hasDet, unmodMs, modulated)
    }

    /**
     * Waits for the detector's 50 ms decisions after the retune: the first 4 are skipped (filters
     * settle), then 2 "present" out of up to 8 make it real; none at all is a false alarm.
     */
    private suspend fun verify(): Boolean {
        var seq = Engine.scanDetect()[3].toInt()
        var decisions = 0
        var present = 0
        var waited = 0
        while (waited < 1500) {
            delay(20)
            waited += 20
            val d = Engine.scanDetect()
            val q = d[3].toInt()
            if (q == seq) continue
            seq = q
            decisions++
            if (decisions <= 4) continue
            if (d[1] > 0.5f) present++
            if (present >= 2) return true
            if (decisions >= 12) return false
        }
        return present > 0
    }

    private companion object {
        const val MAX_CONTINUOUS_MS = 60_000L
        /** first skip after failed checks; each further skip of the same channel doubles it, up to the cap */
        const val SKIP_BASE_MS = 60_000L
        const val SKIP_MAX_MS = 480_000L
        const val MAX_PER_VISIT = 4   // channels heard per window visit before moving on
    }

    /**
     * Locks [freq] out as a «Störträger» for the rest of the session (shown and released like the
     * carriers the automatic squelch learns). Nothing is removed from any signal: the scanner just
     * does not stop there again.
     */
    private fun lockCarrier(freq: Long, why: String) {
        AppLog.i("Scanner: Störträger auf $freq Hz gesperrt ($why)")
        _state.update { s ->
            s.copy(
                locked = s.locked + freq, carriers = s.carriers + freq,
                hits = s.hits.map { if (it.freq == freq) it.copy(carrier = true) else it },
            )
        }
    }

    /** Adds or refreshes a channel in the hit list. */
    private fun recordHit(ch: ScanChannel, snr: Float, unverified: Boolean = false, offsetHz: Int = 0) =
        _state.update { s -> s.copy(hits = mergeHit(s.hits, ch, snr, System.currentTimeMillis(), unverified, offsetHz)) }

    /** Keeps the strongest level seen for a hit. */
    private fun updateHitSnr(freq: Long, snr: Float) = _state.update { s ->
        s.copy(hits = s.hits.map { if (it.freq == freq && snr > it.bestSnr) it.copy(bestSnr = snr) else it })
    }
}
