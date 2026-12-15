// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.pocketspectra.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket

/** An rtl_tcp server found in the local network; [name]: its DNS-SD name if it announced itself. */
data class FoundServer(val host: String, val port: Int, val tuner: String, val name: String? = null) {
    val address: String get() = "$host:$port"
}

/**
 * State of the search: running ([done] of [total] addresses asked), and the servers found so far.
 * [noNetwork]: no WLAN/LAN; [notPrivate]: the network uses public addresses, nothing was asked.
 */
data class DiscoveryState(
    val scanning: Boolean = false,
    val servers: List<FoundServer> = emptyList(),
    val lastScan: Long = 0,
    val noNetwork: Boolean = false,
    val notPrivate: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
)

/** Which addresses the search may ask: pure, see ScanPlanTest. */
object ScanPlan {
    /** At most one /24: 253 neighbours. */
    const val MAX_HOSTS = 254
    /** Connections open at the same time. */
    const val PARALLEL = 24

    /** RFC 1918 only: 10/8, 172.16/12, 192.168/16. */
    fun isPrivate(a: ByteArray): Boolean {
        val b0 = a[0].toInt() and 0xFF
        val b1 = a[1].toInt() and 0xFF
        return b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168)
    }

    /**
     * The other addresses of the own subnet ([prefix] from the interface), never more than the
     * own /24 (a /16 home network is cut to the own /24), and none at all outside the private
     * ranges. Network and broadcast address and the own address are left out.
     */
    fun hosts(own: ByteArray, prefix: Int): List<String> {
        if (own.size != 4 || !isPrivate(own) || prefix !in 0..32) return emptyList()
        val p = maxOf(prefix, 24)
        val ip = own.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        val mask = if (p == 0) 0L else (0xFFFFFFFFL shl (32 - p)) and 0xFFFFFFFFL
        val net = ip and mask
        val size = 1L shl (32 - p)
        val range = if (size <= 2) (net until net + size) else (net + 1 until net + size - 1)
        return range.filter { it != ip }.take(MAX_HOSTS)
            .map { "${(it shr 24) and 0xFF}.${(it shr 16) and 0xFF}.${(it shr 8) and 0xFF}.${it and 0xFF}" }
    }

    /**
     * Whether [host] is one of the addresses [hosts] asks for this network: the rule for every
     * server a search lists (also one that announced itself by DNS-SD) and for the tap that
     * connects to it. Never a public, loopback or link-local address or another subnet.
     */
    fun allows(own: ByteArray, prefix: Int, host: ByteArray): Boolean =
        host.size == 4 && host.joinToString(".") { (it.toInt() and 0xFF).toString() } in hosts(own, prefix)

    /** Longest name from the network that is shown. */
    const val NAME_MAX = 32

    /**
     * A name announced on the network, for display: control, format (also direction overrides),
     * private-use and unassigned characters removed, white space collapsed, at most [NAME_MAX]
     * characters; null when nothing is left.
     */
    fun displayName(raw: String?): String? {
        if (raw == null) return null
        val bad = setOf(
            Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE,
            Character.UNASSIGNED, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
        ).map { it.toInt() }
        val cps = raw.codePoints().toArray()
            .map { if (Character.isWhitespace(it) || Character.isSpaceChar(it)) ' '.code else it }
            .filter { Character.getType(it) !in bad }
        val clean = String(cps.toIntArray(), 0, cps.size).replace(Regex(" +"), " ").trim()
        if (clean.isEmpty()) return null
        val n = clean.codePointCount(0, clean.length)
        return if (n <= NAME_MAX) clean else clean.substring(0, clean.offsetByCodePoints(0, NAME_MAX - 1)).trimEnd() + "…"
    }

    /** A network of the phone as [pickLan] sees it: its transports and its IPv4 addresses with prefix length. */
    class Net(val wifi: Boolean, val ethernet: Boolean, val vpn: Boolean, val addresses: List<Pair<ByteArray, Int>>)

    /**
     * The WLAN or LAN to search, from the phone's networks (the active one first): a VPN is never
     * taken, also not one that runs over Wi-Fi and reports the Wi-Fi transport, so the own Wi-Fi
     * subnet is searched and not the tunnel's. A private address is preferred over a public one,
     * also when a network has several; loopback is skipped. null: no WLAN/LAN with IPv4.
     */
    fun pickLan(nets: List<Net>): Pair<ByteArray, Int>? {
        val v4 = nets.filter { (it.wifi || it.ethernet) && !it.vpn }
            .flatMap { n -> n.addresses.filter { (a, _) -> a.size == 4 && (a[0].toInt() and 0xFF) != 127 } }
        return v4.firstOrNull { isPrivate(it.first) } ?: v4.firstOrNull()
    }

    /** Each server once (by address): the DNS-SD entry keeps its name, the swept one adds the tuner. */
    fun merge(a: List<FoundServer>, b: List<FoundServer>): List<FoundServer> =
        (a + b).groupBy { it.address }.values.map { same ->
            same.first().copy(name = same.firstNotNullOfOrNull { it.name }, tuner = same.firstOrNull { it.name == null }?.tuner ?: same.first().tuner)
        }.sortedBy { it.host.substringAfterLast('.').toIntOrNull() ?: 0 }
}


/**
 * Finds rtl_tcp servers in the phone's WLAN/LAN. Servers that announce themselves by DNS-SD
 * ("_rtl_tcp._tcp", [NsdBrowser]) are listed as they answer; for plain servers it tries the addresses of the own subnet that
 * [ScanPlan] allows (private ranges only, at most the own /24) on the rtl_tcp port and checks the
 * 12-byte greeting ("RTL0", tuner type, gain count). A server that is busy with another client
 * does not greet and is not listed.
 */
object NetDiscovery {
    private val _state = MutableStateFlow(DiscoveryState())
    val state: StateFlow<DiscoveryState> = _state
    private var job: Job? = null

    private const val CONNECT_MS = 350
    private const val READ_MS = 900

    private var autoDone = false

    /** Starts one search unless one runs. Nothing is connected: the servers found are listed. */
    fun scan(ctx: Context, extraPort: Int = 1234) {
        if (job?.isActive == true) return
        searches++
        val gen = begin()
        val app = ctx.applicationContext
        job = Radio.scope.launch {
            val lan = runCatching { localIpv4(app) }.getOrNull()
            val hosts = lan?.let { (own, prefix) -> ScanPlan.hosts(own, prefix) }.orEmpty()
            // servers that announce themselves (DNS-SD) appear while the addresses are being asked;
            // only on a network the sweep may ask, and only if they are in it
            val nsd = if (lan == null || hosts.isEmpty()) null else runCatching {
                NsdBrowser.create(app, accept = { a -> ScanPlan.allows(lan.first, lan.second, a.address) }) { f ->
                    update(gen) { it.copy(servers = ScanPlan.merge(it.servers, listOf(f))) }
                }
            }.getOrNull()
            try {
                nsd?.start()
                val started = System.currentTimeMillis()
                val found = when {
                    lan == null -> null
                    hosts.isEmpty() -> Found(emptyList(), notPrivate = true)
                    else -> runCatching { Found(sweep(gen, hosts, extraPort)) }.getOrElse {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        AppLog.w("Serversuche: ${it.message}"); null
                    }
                }
                // give announced servers a moment to answer even when the sweep was quick
                if (nsd != null) kotlinx.coroutines.delay((NSD_MIN_MS - (System.currentTimeMillis() - started)).coerceAtLeast(0))
                update(gen) {
                    val all = ScanPlan.merge(it.servers, found?.servers.orEmpty())
                    DiscoveryState(false, all, System.currentTimeMillis(), noNetwork = found == null && all.isEmpty(), notPrivate = found?.notPrivate == true, done = it.done, total = it.total)
                }
                val n = _state.value.servers.size
                if (n > 0) AppLog.i("Serversuche: $n rtl_tcp-Server gefunden")
            } finally {
                nsd?.stop()
            }
        }
    }

    /** The search at a start without a stick: once per process, not again every time the hint appears. */
    fun scanOnce(ctx: Context, extraPort: Int) {
        if (autoDone) return
        autoDone = true
        scan(ctx, extraPort)
    }

    /**
     * Whether a listed server may still be used: it is in the network the phone is on now, by
     * the same rule as the search. A server that no longer passes is taken off the list.
     */
    fun mayConnect(ctx: Context, s: FoundServer): Boolean {
        val lan = runCatching { localIpv4(ctx.applicationContext) }.getOrNull()
        val addr = runCatching { java.net.InetAddress.getByName(s.host) }.getOrNull()
        val ok = lan != null && addr is Inet4Address && ScanPlan.allows(lan.first, lan.second, addr.address)
        if (!ok) _state.update { it.copy(servers = it.servers.filter { f -> f.address != s.address }) }
        return ok
    }

    private const val NSD_MIN_MS = 3_000L

    /** Stops a running search; what was found so far stays listed. */
    fun cancel() {
        synchronized(this) {
            generation++
            _state.update { it.copy(scanning = false) }
        }
        job?.cancel()
        // probes still waiting for a connection or a greeting end now, not after their timeouts
        open.forEach { runCatching { it.close() } }
    }

    /**
     * Number of the current search. A cancelled search's probes and DNS-SD answers can still
     * arrive while the next one runs; [update] drops them, so its progress and list stay its own.
     */
    @Volatile private var generation = 0
    private val open: MutableSet<Socket> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Starts a new search's state; its number for [update]. */
    internal fun begin(): Int = synchronized(this) {
        _state.value = DiscoveryState(scanning = true)
        ++generation
    }

    /** Changes the state for search [gen] only while it is the current one. */
    internal fun update(gen: Int, f: (DiscoveryState) -> DiscoveryState) = synchronized(this) {
        if (gen == generation) _state.update(f)
    }

    /** Number of searches started in this process (tests: nothing searches unasked). */
    @Volatile var searches = 0
        private set

    private class Found(val servers: List<FoundServer>, val notPrivate: Boolean = false)

    /** Asks [hosts] on the rtl_tcp port (and [extraPort]); the servers that greeted. */
    private suspend fun sweep(gen: Int, hosts: List<String>, extraPort: Int): List<FoundServer> {
        val ports = listOf(1234, extraPort).distinct()
        val sem = Semaphore(ScanPlan.PARALLEL)
        val targets = hosts.flatMap { h -> ports.map { h to it } }
        update(gen) { it.copy(total = targets.size, done = 0) }
        return withContext(Dispatchers.IO) {
            coroutineScope {
                targets.map { (h, p) ->
                    async {
                        sem.withPermit { probe(gen, h, p).also { update(gen) { s -> s.copy(done = s.done + 1) } } }
                    }
                }.awaitAll().filterNotNull()
            }
        }.sortedBy { it.host.substringAfterLast('.').toIntOrNull() ?: 0 }
    }

    /** IPv4 address and prefix length of the WLAN or LAN ([ScanPlan.pickLan]). */
    @Suppress("DEPRECATION")  // allNetworks: the only way to see a LAN that is not the default network
    private fun localIpv4(ctx: Context): Pair<ByteArray, Int>? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val nets = (listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()).distinct().mapNotNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
            val lp = cm.getLinkProperties(n) ?: return@mapNotNull null
            ScanPlan.Net(
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                addresses = lp.linkAddresses.filter { it.address is Inet4Address }.map { it.address.address to it.prefixLength },
            )
        }
        return ScanPlan.pickLan(nets)
    }

    /** Connects to [host]:[port] and reads the rtl_tcp greeting; null when it is no (free) rtl_tcp server. */
    private fun probe(gen: Int, host: String, port: Int): FoundServer? {
        if (gen != generation) return null
        val s = Socket()
        open += s
        return try {
            // a cancel between the check above and the registration closes nothing: ask again
            if (gen != generation) null else greet(s, host, port)
        } catch (_: Exception) {
            null
        } finally {
            open -= s
            runCatching { s.close() }
        }
    }

    private fun greet(s: Socket, host: String, port: Int): FoundServer? {
        s.connect(InetSocketAddress(host, port), CONNECT_MS)
        s.soTimeout = READ_MS
        val buf = ByteArray(12)
        var n = 0
        val inp = s.getInputStream()
        while (n < 12) {
            val r = inp.read(buf, n, 12 - n)
            if (r < 0) break
            n += r
        }
        if (n < 12 || String(buf, 0, 4, Charsets.US_ASCII) != "RTL0") return null
        val tuner = ((buf[4].toInt() and 0xFF) shl 24) or ((buf[5].toInt() and 0xFF) shl 16) or
            ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
        return FoundServer(host, port, tunerName(tuner))
    }

    fun tunerName(t: Int): String = when (t) {
        1 -> "E4000"; 2 -> "FC0012"; 3 -> "FC0013"; 4 -> "FC2580"; 5 -> "R820T"; 6 -> "R828D"
        else -> "RTL-SDR"
    }
}
