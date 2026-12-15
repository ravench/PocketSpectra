// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.content.Context
import app.pocketspectra.AppLog
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Registration, type and photo of an airframe (from adsbdb.com; the photo URLs are the ones its
 * answer names, or, where it has none, planespotters.net's with photographer and photo page).
 */
data class AircraftInfo(
    val registration: String?,
    val type: String?,          // "Airbus A319 112"
    val icaoType: String?,
    val owner: String?,
    val country: String?,
    val photoUrl: String?,
    val thumbUrl: String?,
    val photoBy: String? = null,    // photographer (planespotters.net)
    val photoLink: String? = null,  // the photo's page, which must be linked (planespotters.net)
)

/** What the screen shows: with the lookup off, details stored earlier stay but no photo is loaded. */
fun shownInfos(infos: Map<String, AircraftInfo?>, online: Boolean): Map<String, AircraftInfo?> =
    if (online) infos else infos.mapValues { it.value?.copy(photoUrl = null, thumbUrl = null, photoBy = null, photoLink = null) }

/** Planned route for a callsign (scheduled flights only). */
data class RouteInfo(
    val airline: String?,
    val fromCode: String?, val fromCity: String?,
    val toCode: String?, val toCity: String?,
)

/**
 * Looks aircraft up online, one request at a time, and caches the answers:
 * airframes on disk (they practically never change), routes for the session.
 * Only when the user has turned the lookup on; the ICAO address and callsign of every received
 * aircraft are sent.
 */
class AircraftDb(private val ctx: Context, private val scope: CoroutineScope) {
    private val dir = File(ctx.filesDir, "aircraft_db").apply { mkdirs() }
    private val _infos = MutableStateFlow<Map<String, AircraftInfo?>>(emptyMap())
    val infos: StateFlow<Map<String, AircraftInfo?>> = _infos
    private val _routes = MutableStateFlow<Map<String, RouteInfo?>>(emptyMap())
    val routes: StateFlow<Map<String, RouteInfo?>> = _routes
    private val queue = Channel<Pair<String, String?>>(Channel.UNLIMITED)
    private val requested = HashSet<String>()
    /** Airframes whose photo was asked at planespotters.net (found or not). */
    private val photoAsked = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var pauseUntil = 0L
    @Volatile var enabled = false   // set from the stored choice (Radio.init, Radio.setAdsbOnline)

    init {
        scope.launch(Dispatchers.IO) { pruneCache(dir) }
        scope.launch(Dispatchers.IO) {
            for ((hex, callsign) in queue) {
                if (!enabled) continue
                if (!app.pocketspectra.data.isOnline(ctx)) {
                    // no internet: forget the request so it is asked again once online
                    synchronized(this@AircraftDb) { requested.remove("$hex|${callsign ?: ""}") }
                    continue
                }
                val wait = pauseUntil - System.currentTimeMillis()
                if (wait > 0) delay(wait)  // the service asked for a break (429) or had trouble (5xx)
                val ok = (_infos.value.containsKey(hex) || loadInfo(hex)) &&
                    (hasPhoto(hex) || hex in photoAsked || loadPhoto(hex)) &&
                    (callsign == null || _routes.value.containsKey(callsign) || loadRoute(callsign))
                // not answered (network, 429, 5xx): may be asked again the next time it is seen
                if (!ok) synchronized(this@AircraftDb) { requested.remove("$hex|${callsign ?: ""}") }
                delay(250)  // be gentle with a free service
            }
        }
    }

    /** Asks for details of an aircraft (no-op if already known or queued). */
    @Synchronized
    fun request(hex: String, callsign: String?) {
        if (!enabled) return
        val key = "$hex|${callsign ?: ""}"
        if (!requested.add(key)) return
        // disk cache first, without network
        if (!_infos.value.containsKey(hex)) {
            val f = File(dir, "$hex.json")
            if (f.exists()) runCatching { _infos.update { it + (hex to parseInfo(JSONObject(f.readText()))) } }
        }
        if (!hasPhoto(hex) && hex !in photoAsked) {
            val f = File(dir, "$hex.photo.json")
            if (f.exists() && _infos.value.containsKey(hex)) runCatching { mergePhoto(hex, JSONObject(f.readText())); photoAsked += hex }
        }
        val cs = callsign?.trim()?.takeIf { it.length >= 3 }
        if (_infos.value.containsKey(hex) && (hasPhoto(hex) || hex in photoAsked) && (cs == null || _routes.value.containsKey(cs))) return
        queue.trySend(hex to cs)
    }

    /** Fetches airframe data by ICAO address (adsbdb.com) and stores it in the disk cache. */
    private fun loadInfo(hex: String): Boolean {
        val (code, body) = get("https://api.adsbdb.com/v0/aircraft/${enc(hex)}") ?: return false
        val info = when (code) {
            200 -> runCatching { JSONObject(body).getJSONObject("response").getJSONObject("aircraft") }.getOrNull()
                ?.let { o -> runCatching { File(dir, "$hex.json").writeText(o.toString()) }; parseInfo(o) }
            404 -> null  // unknown airframe (military, new, ...): remember that, do not ask again
            else -> { backOff(code); return false }
        }
        _infos.update { capped(it + (hex to info)) }
        return true
    }

    private fun hasPhoto(hex: String) = _infos.value[hex]?.photoUrl != null

    /**
     * No photo from adsbdb: asks planespotters.net by ICAO address (only the address is sent).
     * The answer, also "no photo", is kept on disk like the airframe details.
     */
    private fun loadPhoto(hex: String): Boolean {
        val cached = File(dir, "$hex.photo.json")
        if (cached.exists()) runCatching { mergePhoto(hex, JSONObject(cached.readText())); photoAsked += hex; return true }
        val (code, body) = get("https://api.planespotters.net/pub/photos/hex/${enc(hex)}") ?: return false
        if (code != 200 && code != 404) { backOff(code); return false }
        val p = if (code == 200) runCatching { JSONObject(body).getJSONArray("photos").optJSONObject(0) }.getOrNull() else null
        val o = JSONObject()
        if (p != null) {
            o.put("url", p.optJSONObject("thumbnail_large")?.optString("src") ?: "")
            o.put("thumb", p.optJSONObject("thumbnail")?.optString("src") ?: "")
            o.put("by", p.optString("photographer")).put("link", p.optString("link"))
        }
        runCatching { File(dir, "$hex.photo.json").writeText(o.toString()) }
        mergePhoto(hex, o)
        photoAsked += hex
        return true
    }

    /** Puts a planespotters photo into the airframe's details (an unknown airframe gets details with only the photo). */
    private fun mergePhoto(hex: String, o: JSONObject) {
        val ph = parsePlanespotters(o) ?: return
        _infos.update { m -> capped(m + (hex to (m[hex] ?: AircraftInfo(null, null, null, null, null, null, null)).let {
            it.copy(photoUrl = ph.photoUrl, thumbUrl = ph.thumbUrl, photoBy = ph.photoBy, photoLink = ph.photoLink)
        })) }
    }

    /** 429 (too many requests) and server errors: no requests for a minute, nothing is cached. */
    private fun backOff(code: Int) {
        AppLog.w("Flugzeugdaten: HTTP $code, Pause 60 s")
        pauseUntil = System.currentTimeMillis() + 60_000
    }

    /** Fetches the route for a callsign (adsbdb.com); cached for the session only. */
    private fun loadRoute(callsign: String): Boolean {
        val (code, body) = get("https://api.adsbdb.com/v0/callsign/${enc(callsign)}") ?: return false
        if (code != 200 && code != 404) { backOff(code); return false }
        val route = if (code == 200) runCatching {
            val r = JSONObject(body).getJSONObject("response").getJSONObject("flightroute")
            val o = r.optJSONObject("origin")
            val d = r.optJSONObject("destination")
            RouteInfo(
                r.optJSONObject("airline")?.optString("name")?.ifEmpty { null },
                o?.optString("iata_code")?.ifEmpty { null }, o?.optString("municipality")?.ifEmpty { null },
                d?.optString("iata_code")?.ifEmpty { null }, d?.optString("municipality")?.ifEmpty { null },
            )
        }.getOrNull() else null
        _routes.update { capped(it + (callsign to route)) }
        return true
    }

    /** A received call sign goes into the URL path: only as an encoded path segment. */
    private fun enc(s: String) = java.net.URLEncoder.encode(s.trim(), "UTF-8").replace("+", "%20")

    /** At most 3000 entries in memory (a day near an airport); the oldest go first. */
    private fun <V> capped(m: Map<String, V>): Map<String, V> =
        if (m.size <= 3000) m else m.entries.drop(m.size - 3000).associate { it.key to it.value }

    /** Reads registration, type, operator and photo URL from the adsbdb answer. */
    private fun parseInfo(o: JSONObject): AircraftInfo {
        fun s(k: String) = o.optString(k).takeIf { it.isNotBlank() && it != "null" }
        val manu = s("manufacturer")
        val type = s("type")
        return AircraftInfo(
            registration = s("registration"),
            type = listOfNotNull(manu, type?.removePrefix(manu ?: "")?.trim()).joinToString(" ").ifEmpty { null },
            icaoType = s("icao_type"),
            owner = s("registered_owner"),
            country = s("registered_owner_country_name"),
            photoUrl = s("url_photo")?.let(::photoUrlOk),
            thumbUrl = s("url_photo_thumbnail")?.let(::photoUrlOk),
        )
    }

    /** HTTP GET; returns (status, body) or null on network failure. */
    private fun get(url: String): Pair<Int, String>? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        // planespotters.net asks for a contact address in the User-Agent: the project page
        c.setRequestProperty("User-Agent", "PocketSpectra-Android (+https://github.com/Krypt0pr0xy/PocketSpectra)")
        c.setRequestProperty("Accept", "application/json")
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            code to body
        } finally {
            c.disconnect()
        }
    }.onFailure { AppLog.w("Flugzeugdaten nicht abrufbar: ${it.message}") }.getOrNull()
}

/**
 * A photo address from adsbdb's answer, only if it is https on a host known to serve the photos
 * (airport-data.com, adsbdb's own, planespotters.net and its image host plnspttrs.net): the image
 * loader contacts no other host an answer names.
 */
internal fun photoUrlOk(url: String): String? {
    val u = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    val host = u.host?.lowercase() ?: return null
    val known = listOf("airport-data.com", "adsbdb.com", "planespotters.net", "plnspttrs.net")
    return url.takeIf { u.scheme == "https" && known.any { host == it || host.endsWith(".$it") } }
}

/** The stored planespotters answer as photo fields; null without a usable photo. Photo page only on planespotters.net. */
internal fun parsePlanespotters(o: JSONObject): AircraftInfo? {
    fun s(k: String) = o.optString(k).takeIf { it.isNotBlank() && it != "null" }
    val url = s("url")?.let(::photoUrlOk) ?: return null
    val link = s("link")?.takeIf { l -> runCatching { java.net.URI(l) }.getOrNull()?.let { it.scheme == "https" && (it.host == "planespotters.net" || it.host == "www.planespotters.net") } == true }
    return AircraftInfo(null, null, null, null, null, url, s("thumb")?.let(::photoUrlOk), s("by"), link)
}

/** The details cache: files older than 90 days go, and beyond 5000 files the oldest. */
internal fun pruneCache(dir: File, now: Long = System.currentTimeMillis()) {
    val files = dir.listFiles()?.filter { it.isFile } ?: return
    val old = now - 90L * 24 * 3600 * 1000
    val keep = files.filter { if (it.lastModified() < old) { it.delete(); false } else true }
    if (keep.size > 5000) keep.sortedBy { it.lastModified() }.take(keep.size - 5000).forEach { it.delete() }
}
