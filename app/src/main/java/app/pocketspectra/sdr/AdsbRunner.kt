// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.i18n.tr

import android.content.Context
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One aircraft from dump1090's aircraft.json; fields are null until the aircraft sent them. */
data class Aircraft(
    val hex: String,
    val callsign: String?,
    val altitudeFt: Int?,       // barometric
    val onGround: Boolean,
    val speedKt: Double?,
    val trackDeg: Double?,
    val verticalRateFpm: Int?,
    val squawk: String?,
    val lat: Double?,
    val lon: Double?,
    val seenSec: Double,
    val seenPosSec: Double?,
    val rssi: Double?,
    val messages: Int,
    val category: String?,
    val distanceKm: Double? = null,
    val bearingDeg: Double? = null,
) {
    /** No message for over a minute: kept with its last known values (see AdsbRunner.KEEP_MS). */
    val stale: Boolean get() = seenSec > STALE_SEC

    companion object {
        const val STALE_SEC = 60.0
    }

    val emergency: String? get() = when (squawk) {
        "7500" -> tr("Entführung")
        "7600" -> tr("Funkausfall")
        "7700" -> tr("Notfall")
        else -> null
    }
}

/**
 * dump1090-fa as child process reading raw 2.4 MS/s samples from a FIFO.
 * It writes aircraft.json once per second, which we poll.
 */
class AdsbRunner(private val ctx: Context, private val scope: CoroutineScope) {
    private val tool = ToolProcess(ctx, "dump1090")
    private val _aircraft = MutableStateFlow<List<Aircraft>>(emptyList())
    val aircraft: StateFlow<List<Aircraft>> = _aircraft
    private val _messages = MutableStateFlow(0L)
    val messages: StateFlow<Long> = _messages
    private val _msgRate = MutableStateFlow(0.0)
    val messageRate: StateFlow<Double> = _msgRate
    private val _snr = MutableStateFlow<Double?>(null)
    /** Mean message level over the noise floor in dB (dump1090 stats.json), null until messages arrive */
    val snr: StateFlow<Double?> = _snr
    /** noise floor in dBFS, for each aircraft's SNR (rssi minus noise) */
    @Volatile var noiseDbfs: Double? = null
        private set
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private var poll: Job? = null

    /** Flown path per aircraft (lat, lon), newest last, for the map. */
    private val _tracks = MutableStateFlow<Map<String, List<Pair<Double, Double>>>>(emptyMap())
    val tracks: StateFlow<Map<String, List<Pair<Double, Double>>>> = _tracks

    /** Called with every aircraft list (online lookup of type/photo/route). */
    var onAircraft: ((List<Aircraft>) -> Unit)? = null

    /** receiver position, used for distances and passed to dump1090 for local CPR decoding */
    var home: Pair<Double, Double>? = null
        private set

    /** Starts dump1090 on a fresh FIFO; [home] (lat, lon) is the receiver position for the distance. */
    fun start(home: Pair<Double, Double>?) {
        stop()
        this.home = home
        _error.value = null
        // the aircraft heard before stay (a reconnected stick restarts dump1090): only what has
        // been quiet longer than KEEP_MS goes, at the next update
        _aircraft.value = memory.update(emptyList(), monoMs(), home)
        _tracks.value = _tracks.value.filterKeys { k -> _aircraft.value.any { it.hex == k } }
        // a folder of its own per start: the previous dump1090 is stopped in the background and
        // may still write its JSON for a moment, which must not land in the new reception
        val parent = File(ctx.cacheDir, "adsb").apply { mkdirs() }
        parent.listFiles()?.forEach { it.deleteRecursively() }
        val dir = File(parent, System.currentTimeMillis().toString()).apply { mkdirs() }
        val fifo = try {
            tool.makeFifo("adsb.fifo")
        } catch (e: Exception) {
            _error.value = tr("FIFO konnte nicht angelegt werden: {0}", e.message)
            return
        }
        val args = mutableListOf(
            "--ifile", fifo, "--iformat", "UC8",
            "--write-json", dir.absolutePath, "--write-json-every", "1", "--json-stats-every", "1", "--quiet",
        )
        home?.let { (lat, lon) -> args += listOf("--lat", "%.4f".format(java.util.Locale.US, lat), "--lon", "%.4f".format(java.util.Locale.US, lon)) }
        _error.value = tool.start(args, onExit = { msg -> if (msg != null) _error.value = msg })
        if (_error.value != null) return
        Engine.rawSetFifo(fifo)

        val file = File(dir, "aircraft.json")
        val stats = File(dir, "stats.json")
        poll = scope.launch(Dispatchers.IO) {
            var lastMsgs = -1L
            var lastT = 0L
            val t0 = System.currentTimeMillis()
            var logged = false
            while (isActive) {
                delay(1000)
                try {
                    readSnr(stats)
                    if (!logged && System.currentTimeMillis() - t0 > 10_000) {
                        logged = true
                        app.pocketspectra.AppLog.i("ADS-B: stats.json ${if (stats.exists()) "da" else "fehlt"}, SNR=${_snr.value}, Rauschen=$noiseDbfs dBFS")
                    }
                    if (!file.exists()) continue
                    val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: continue
                    val msgs = o.optLong("messages")
                    val now = System.currentTimeMillis()
                    if (lastMsgs >= 0 && now > lastT) _msgRate.value = (msgs - lastMsgs) * 1000.0 / (now - lastT)
                    lastMsgs = msgs
                    lastT = now
                    _messages.value = msgs
                    val list = parse(o)
                    _aircraft.value = list
                    updateTracks(list)
                    onAircraft?.invoke(list)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    app.pocketspectra.AppLog.w("ADS-B: Auswertung fehlgeschlagen: ${e.message}")  // next second again
                }
            }
        }
    }

    /** Ends dump1090 and the JSON polling. */
    fun stop() {
        tool.stop()  // first: its end is then not taken for a crash
        Engine.rawSetFifo(null)
        poll?.cancel()
        poll = null
        _msgRate.value = 0.0
        _snr.value = null
        noiseDbfs = null
    }

    /**
     * SNR from stats.json: mean level of the decoded messages minus the noise floor between them.
     * "latest" starts anew every minute, until it has messages the last full minute is used.
     * Without any message there is only noise: 0 dB, like an empty channel in the other functions.
     */
    private fun readSnr(f: File) {
        if (!f.exists()) return
        val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return
        val (signal, noise) = signalNoise(o)
        noise?.let { noiseDbfs = it }
        _snr.value = snrOf(signal, noise)
    }

    /** Appends fresh positions to each aircraft's track (max 300 points) for the trail on the map. */
    private fun updateTracks(list: List<Aircraft>) {
        val old = _tracks.value
        val out = HashMap<String, List<Pair<Double, Double>>>()
        for (a in list) {
            val prev = old[a.hex] ?: emptyList()
            val lat = a.lat
            val lon = a.lon
            out[a.hex] = if (lat != null && lon != null && (a.seenPosSec ?: 0.0) < 10 && prev.lastOrNull() != (lat to lon)) {
                (prev + (lat to lon)).takeLast(300)
            } else {
                prev
            }
        }
        _tracks.value = out
    }

    private val memory = AircraftMemory()

    /** Converts aircraft.json into [Aircraft] objects, merged with the ones heard before. */
    private fun parse(o: JSONObject): List<Aircraft> = memory.update(parseJson(o), monoMs(), home)

    /** aircraft.json as [Aircraft] objects, as dump1090 has them now. */
    private fun parseJson(o: JSONObject): List<Aircraft> {
        val a = o.optJSONArray("aircraft") ?: return emptyList()
        val list = mutableListOf<Aircraft>()
        for (i in 0 until a.length()) {
            val x = a.getJSONObject(i)
            val seen = x.optDouble("seen", 999.0)
            if (seen > 300) continue
            val altRaw = x.opt("alt_baro")
            val lat = if (x.has("lat")) x.getDouble("lat") else null
            val lon = if (x.has("lon")) x.getDouble("lon") else null
            // seen_pos can be garbage (unsigned underflow) in file input mode
            val seenPos = if (x.has("seen_pos")) x.getDouble("seen_pos").takeIf { it in 0.0..3600.0 } else null
            var dist: Double? = null
            var brg: Double? = null
            val h = home
            if (h != null && lat != null && lon != null) {
                val (d, b) = distanceBearing(h.first, h.second, lat, lon)
                dist = d; brg = b
            }
            list += Aircraft(
                hex = x.optString("hex").uppercase(),
                callsign = x.optString("flight").trim().ifEmpty { null },
                altitudeFt = (altRaw as? Number)?.toInt(),
                onGround = altRaw == "ground",
                speedKt = if (x.has("gs")) x.getDouble("gs") else null,
                trackDeg = if (x.has("track")) x.getDouble("track") else null,
                verticalRateFpm = if (x.has("baro_rate")) x.getInt("baro_rate") else null,
                squawk = x.optString("squawk").ifEmpty { null },
                lat = lat, lon = lon,
                seenSec = seen,
                seenPosSec = seenPos,
                rssi = if (x.has("rssi")) x.getDouble("rssi") else null,
                messages = x.optInt("messages"),
                category = x.optString("category").ifEmpty { null },
                distanceKm = dist, bearingDeg = brg,
            )
        }
        return list
    }

    companion object {
        /** How long an aircraft stays in the list and on the map after its last message. */
        const val KEEP_MS = 10 * 60_000L

        /** SNR in dB: signal over noise; only noise (no message decoded) = 0 dB; nothing known = null */
        fun snrOf(signal: Double?, noise: Double?): Double? = when {
            noise == null -> null
            signal == null -> 0.0
            else -> (signal - noise).coerceAtLeast(0.0)
        }

        /** (signal, noise) in dBFS from stats.json; each from "latest", else from the last full minute */
        fun signalNoise(o: JSONObject): Pair<Double?, Double?> {
            val l = listOf("latest", "last1min").mapNotNull { o.optJSONObject(it)?.optJSONObject("local") }
            fun v(k: String) = l.firstOrNull { it.has(k) }?.getDouble(k)
            return v("signal") to v("noise")
        }

        /** great-circle distance (km) and initial bearing (deg) */
        fun distanceBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Pair<Double, Double> {
            val r = 6371.0
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dp = p2 - p1
            val dl = Math.toRadians(lon2 - lon1)
            val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
            val d = 2 * r * atan2(sqrt(a), sqrt(1 - a))
            val y = sin(dl) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
            val b = (Math.toDegrees(atan2(y, x)) + 360) % 360
            return d to b
        }
    }
}

/**
 * Every aircraft heard since the start, by hex: the newest values, the wall-clock time of its
 * last message and of its last position. dump1090 forgets an aircraft (and its call sign and
 * position) soon after it fades; here it stays [AdsbRunner.KEEP_MS] with what was last known.
 */
class AircraftMemory {
    private class Seen(val a: Aircraft, val lastMs: Long, val posMs: Long?)
    private val seen = HashMap<String, Seen>()

    // used from two threads: AdsbRunner.start() on the caller's, the JSON polling on an IO thread,
    // which stop() cancels without waiting for a round that is already in update()
    @Synchronized fun clear() = seen.clear()

    /** Merges dump1090's current list ([fresh], seen times relative to [now]) and returns all kept aircraft. */
    @Synchronized fun update(fresh: List<Aircraft>, now: Long, home: Pair<Double, Double>?): List<Aircraft> {
        for (f in fresh) {
            val old = seen[f.hex]
            val pos = f.lat != null && f.lon != null
            val merged = if (old == null) f else f.copy(
                callsign = f.callsign ?: old.a.callsign,
                altitudeFt = f.altitudeFt ?: old.a.altitudeFt,
                speedKt = f.speedKt ?: old.a.speedKt,
                trackDeg = f.trackDeg ?: old.a.trackDeg,
                verticalRateFpm = f.verticalRateFpm ?: old.a.verticalRateFpm,
                squawk = f.squawk ?: old.a.squawk,
                lat = if (pos) f.lat else old.a.lat,
                lon = if (pos) f.lon else old.a.lon,
                rssi = f.rssi ?: old.a.rssi,
                category = f.category ?: old.a.category,
                messages = maxOf(f.messages, old.a.messages),
            )
            val lastMs = now - (f.seenSec * 1000).toLong()
            val posMs = (if (pos) f.seenPosSec?.let { now - (it * 1000).toLong() } else null) ?: old?.posMs
            // an older file (or a repeat) must not move the time back
            if (old == null || lastMs >= old.lastMs) seen[f.hex] = Seen(merged, lastMs, posMs)
        }
        seen.values.removeAll { now - it.lastMs > AdsbRunner.KEEP_MS }
        return seen.values.map { m ->
            val lat = m.a.lat
            val lon = m.a.lon
            val db = if (home != null && lat != null && lon != null) AdsbRunner.distanceBearing(home.first, home.second, lat, lon) else null
            m.a.copy(
                seenSec = (now - m.lastMs) / 1000.0,
                seenPosSec = m.posMs?.let { (now - it) / 1000.0 },
                distanceKm = db?.first, bearingDeg = db?.second,
            )
        }.sortedWith(compareBy<Aircraft> { it.stale }.thenBy { it.distanceKm ?: Double.MAX_VALUE }.thenBy { it.seenSec })
    }
}

/** Ages of the aircraft on a clock the user or the network time cannot set back or forward. */
private fun monoMs(): Long = System.nanoTime() / 1_000_000
