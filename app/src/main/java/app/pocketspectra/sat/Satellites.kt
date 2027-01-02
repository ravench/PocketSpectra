// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sat

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr

import app.pocketspectra.data.countOf

import android.content.Context
import app.pocketspectra.AppLog
import app.pocketspectra.data.isOnline
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The decoder a satellite downlink is read with. [label] is short (the badge of a pass), the
 * description says what comes out.
 */
enum class SatDecoder(val label: String, private val descriptionDe: String) {
    APT("APT", N("analoges Wetterbild (NOAA)")),
    LRPT("LRPT", N("digitales Wetterbild (Meteor)")),
    SSTV("SSTV", N("Bilder (SSTV)")),
    PACKET_1200("1200 Bd", N("Pakete und Telemetrie (AX.25, 1200 Bd AFSK)")),
    PACKET_9600("9600 Bd", N("Pakete und Telemetrie (AX.25, 9600 Bd G3RUH)")),
    FM("FM", N("Sprechfunk (FM)")),
    CW("CW", N("Telegrafie-Bake (Morsezeichen)")),
    BPSK_1200("BPSK", N("Telemetrie (BPSK, 1200 Bd: FUNcube und AX.25)")),
    BPSK_9600("BPSK 9k6", N("Telemetrie (BPSK, 9600 Bd: AX.25)")),
    ;

    val description: String get() = tr(descriptionDe)

    /** The frequency is followed during the pass (LRPT: its own receiver follows the carrier). */
    val followsDoppler: Boolean get() = this != LRPT

    companion object {
        /** The decoders a user can choose for any downlink (the weather picture ones only for their own satellites). */
        val CHOOSABLE = listOf(SSTV, PACKET_1200, PACKET_9600, FM, CW, BPSK_1200, BPSK_9600)
        fun byName(name: String?): SatDecoder? = entries.firstOrNull { it.name == name }
    }
}

/** One downlink of a satellite: its frequency, the decoder it is meant for and what it sends. */
data class SatLink(val freqHz: Long, val decoder: SatDecoder, val note: String = "")

/** A satellite the app knows how to receive, with its downlinks ([links], the main one first). */
data class SatInfo(
    val catalog: Int,
    val name: String,
    val links: List<SatLink>,
    val weather: Boolean = false,
    val noteDe: String = "",   // e.g. operational status
    val active: Boolean = true,
    /** from the SatNOGS catalogue (not one of the app's own) */
    val fromCatalog: Boolean = false,
) {
    val note: String get() = if (noteDe.isEmpty()) "" else tr(noteDe)
    val main: SatLink get() = links.first()
    val freqHz: Long get() = main.freqHz
    val mode: SatDecoder get() = main.decoder
}

/** The app's own satellites: the weather satellites and the ISS. */
val BUILT_IN_SATELLITES = listOf(
    SatInfo(57166, "Meteor-M2-3", listOf(SatLink(137_100_000, SatDecoder.LRPT)), weather = true),
    SatInfo(59051, "Meteor-M2-4", listOf(SatLink(137_900_000, SatDecoder.LRPT)), weather = true),
    SatInfo(33591, "NOAA 19", listOf(SatLink(137_100_000, SatDecoder.APT)), true, N("seit 13.08.2025 abgeschaltet"), active = false),
    SatInfo(25338, "NOAA 15", listOf(SatLink(137_620_000, SatDecoder.APT)), true, N("seit 19.08.2025 abgeschaltet"), active = false),
    SatInfo(28654, "NOAA 18", listOf(SatLink(137_912_500, SatDecoder.APT)), true, N("seit 06.06.2025 abgeschaltet"), active = false),
    SatInfo(
        25544, "ISS",
        listOf(
            SatLink(145_800_000, SatDecoder.SSTV, "SSTV"),
            SatLink(145_825_000, SatDecoder.PACKET_1200, "APRS-Digipeater"),
            SatLink(145_800_000, SatDecoder.FM, "Sprechfunk"),
        ),
        noteDe = N("SSTV-Aktionen, APRS und Sprechfunk"),
    ),
)

/**
 * All satellites: the app's own, then the amateur satellites of assets/satellites.tsv (built by
 * scripts/make_satellites.py from the SatNOGS DB, only downlinks heard in the weeks before).
 */
object SatCatalog {
    @Volatile private var extra: List<SatInfo> = emptyList()

    val all: List<SatInfo> get() = BUILT_IN_SATELLITES + extra

    /** Takes the catalogue file's text (tab separated: number, name, frequency, decoder, description). */
    fun install(tsv: String) { extra = parse(tsv) }

    internal fun parse(tsv: String): List<SatInfo> {
        val own = BUILT_IN_SATELLITES.map { it.catalog }.toSet()
        val links = linkedMapOf<Int, Pair<String, MutableList<SatLink>>>()
        for (line in tsv.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val f = line.split('\t')
            if (f.size < 4) continue
            val cat = f[0].trim().toIntOrNull() ?: continue
            val hz = f[2].trim().toLongOrNull() ?: continue
            val d = SatDecoder.byName(f[3].trim()) ?: continue
            if (cat in own) continue
            links.getOrPut(cat) { f[1].trim() to mutableListOf() }.second += SatLink(hz, d, f.getOrNull(4)?.trim().orEmpty())
        }
        return links.map { (cat, v) -> SatInfo(cat, v.first, v.second, fromCatalog = true) }.sortedBy { it.name.lowercase() }
    }
}

/** CelesTrak groups the elements are downloaded in. */
internal val TLE_GROUPS = listOf("amateur", "weather", "stations", "cubesat")

/** Satellites shown in the pass list with their downlinks. */
val SATELLITES: List<SatInfo> get() = SatCatalog.all

/** The satellites shown at first: the active ones of the app's own. */
val DEFAULT_CHOSEN_SATELLITES: Set<Int> get() = BUILT_IN_SATELLITES.filter { it.active }.map { it.catalog }.toSet()

/**
 * Orbital elements: bundled in the app (assets/tle.txt), with the last download from CelesTrak
 * laid over them. Fresh ones are fetched when the satellite screen is opened and the stored ones
 * are older than 12 h, on its "Abgleichen" button, and by the auto recorder when a program with a
 * satellite is planned or starts; never at app start. Offline the stored ones
 * are used; predictions slowly get less accurate (roughly a few seconds per day of age).
 */
class SatelliteStore(private val ctx: Context, private val scope: CoroutineScope) {
    private val file = File(ctx.filesDir, "tle.txt")
    private val _tles = MutableStateFlow(load())
    val tles: StateFlow<Map<Int, Tle>> = _tles
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing
    private val _lastSync = MutableStateFlow(if (file.exists()) file.lastModified() else 0L)
    val lastSync: StateFlow<Long> = _lastSync

    /** Bundled elements with the stored ones (last download) laid over them. */
    private fun load(): Map<Int, Tle> = mergeTles(
        ctx.assets.open("tle.txt").bufferedReader().use { it.readText() },
        runCatching { if (file.exists()) file.readText() else null }.getOrNull(),
    )

    /** Age of the oldest element set in days (shown to the user). */
    fun ageDays(now: Long = System.currentTimeMillis()): Double =
        _tles.value.values.maxOfOrNull { it.ageDays(now) } ?: 999.0

    /** The satellite with the oldest element set (its name as the elements give it). */
    fun oldest(now: Long = System.currentTimeMillis()): Tle? = _tles.value.values.maxByOrNull { it.ageDays(now) }

    private var lastAttempt = 0L
    private val RETRY_MS = 2 * 3_600_000L
    /** Satellites asked for one by one at the same time. */
    private val CATNR_PARALLEL = 4

    /** Downloads fresh elements if online and the stored ones are older than [maxAgeHours] (one request per satellite). */
    fun syncIfNeeded(force: Boolean = false, maxAgeHours: Int = 12) {
        if (_syncing.value) return
        val now = System.currentTimeMillis()
        val stale = now - _lastSync.value > maxAgeHours * 3_600_000L
        if (!force && !stale) return
        // a download that brought nothing (rate limit, error page) is not repeated at every
        // opening of the screen: at most every 2 hours unless the user asks
        if (!force && now - lastAttempt < RETRY_MS) return
        if (!isOnline(ctx)) return
        lastAttempt = now
        _syncing.value = true
        scope.launch(Dispatchers.IO) {
            try {
                val sb = StringBuilder()
                // the CelesTrak groups hold nearly all the satellites (4 requests); one that is
                // in none of them is asked for by its number
                val known = SATELLITES.map { it.catalog }.toSet()
                for (group in TLE_GROUPS) {
                    get("https://celestrak.org/NORAD/elements/gp.php?GROUP=$group&FORMAT=TLE")?.let { sb.append(it.trim()).append('\n') }
                }
                val got = Tle.parseAll(sb.toString()).map { it.catalog }.toSet()
                // the rest one by one, four at a time (about 20 of them: one after the other took
                // half a minute on a phone)
                val single = (known - got).toList()
                val answers = kotlinx.coroutines.coroutineScope {
                    single.chunked(CATNR_PARALLEL).flatMap { part ->
                        part.map { c -> async { get("https://celestrak.org/NORAD/elements/gp.php?CATNR=$c&FORMAT=TLE") } }.awaitAll()
                    }
                }
                answers.filterNotNull().forEach { if (Tle.parseAll(it).isNotEmpty()) sb.append(it.trim()).append('\n') }
                val fresh = Tle.parseAll(sb.toString()).filter { it.catalog in known }
                if (fresh.isNotEmpty()) {
                    // keep old elements for satellites the download did not return
                    val merged = _tles.value + fresh.associateBy { it.catalog }
                    _tles.value = merged
                    // not stored (disk full): the elements are used from memory, the sync time stays
                    // old, so the first opening of the screen after the 2-hour gate downloads again
                    runCatching { writeAtomic(file, merged.values.joinToString("\n") { "${it.name}\n${it.line1}\n${it.line2}" } + "\n") }
                        .onSuccess { _lastSync.value = System.currentTimeMillis() }
                        .onFailure { AppLog.w("Bahndaten nicht gespeichert: ${it.message}") }
                    AppLog.i("Bahndaten aktualisiert: ${countOf(fresh.size, "Satellit", "Satelliten")}")
                }
            } finally {
                _syncing.value = false
            }
        }
    }

    /** Plain HTTP GET with short timeouts; null when offline or on error. */
    private fun get(url: String): String? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "PocketSpectra-Android")
        try {
            if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else null
        } finally {
            c.disconnect()
        }
    }.onFailure { AppLog.w("Bahndaten nicht abrufbar: ${it.message}") }.getOrNull()
}

/**
 * The [bundled] elements with the [stored] ones laid over them; per satellite the newer epoch wins.
 * A satellite added in an app update has elements before the first download, a damaged or empty
 * stored file leaves the bundled set, and an update with newer bundled elements is not held back.
 */
internal fun mergeTles(bundled: String, stored: String?): Map<Int, Tle> {
    val out = Tle.parseAll(bundled).associateBy { it.catalog }.toMutableMap()
    for (t in Tle.parseAll(stored ?: "")) {
        if (t.epochJd >= (out[t.catalog]?.epochJd ?: 0.0)) out[t.catalog] = t
    }
    return out
}

/** Writes [text] to a file next to [file] and renames it: a kill during the write leaves the old file. */
internal fun writeAtomic(file: File, text: String) {
    val tmp = File(file.parentFile, file.name + ".tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(file)) {
        tmp.delete()
        throw java.io.IOException("rename to ${file.name} failed")
    }
}
