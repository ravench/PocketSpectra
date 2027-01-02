// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import app.pocketspectra.i18n.tr

/**
 * Digital voice standard. [filter] = channel filter chosen by "Auto" (best in the host tests),
 * [raster] = channel spacing, [speech] = the voice is decoded. D-STAR speaks with AMBE, System
 * Fusion (YSF) with AMBE+2 (V/D mode 1 and 2) or IMBE (Voice FR), both through mbelib; M17 speaks
 * with Codec 2, P25 with IMBE (phase 1) or AMBE+2 (phase 2, two time slots) through mbelib, TETRA with ACELP through OpenACELP. NXDN in its two rates: NXDN48 (4800 bit/s, 6.25 kHz) and NXDN96 (9600 bit/s,
 * 12.5 kHz), AMBE+2 like DMR.
 */
enum class VoiceMode(val label: String, val filter: Int, val raster: Int, val speech: Boolean) {
    DMR("DMR", 12_500, 12_500, true),
    DPMR("dPMR", 8_000, 6_250, true),
    NXDN48("NXDN48", 8_000, 6_250, true),
    NXDN96("NXDN96", 12_500, 12_500, true),
    DSTAR("D-STAR", 8_000, 12_500, true),
    YSF("YSF", 12_500, 12_500, true),
    M17("M17", 10_000, 12_500, true),
    P25("P25", 12_500, 12_500, true),
    TETRA("TETRA", 25_000, 12_500, true),  // 25 kHz wide, amateur radio puts it on the 12.5 kHz raster too
}

/**
 * What the user picks in Digitale Sprache: [AUTO] detects the voice mode of every transmission
 * (all of them side by side, see app/src/main/cpp/voice_auto.h) and recognises Tetrapol, a P25
 * control channel and TETRA while nobody speaks by their type; [NXDN] detects its rate; every other choice runs only its decoder with its
 * filter. [modes] = the decoders it runs. Stored by its name; the former names NXDN48 and NXDN96
 * (stored settings, Auto Recorder programs) are [NXDN].
 */
enum class VoiceChoice(val label: String, val modes: List<VoiceMode>) {
    AUTO("Auto", VoiceMode.entries),
    DMR("DMR", listOf(VoiceMode.DMR)),
    DPMR("dPMR", listOf(VoiceMode.DPMR)),
    NXDN("NXDN", listOf(VoiceMode.NXDN48, VoiceMode.NXDN96)),
    DSTAR("D-STAR", listOf(VoiceMode.DSTAR)),
    YSF("YSF", listOf(VoiceMode.YSF)),
    M17("M17", listOf(VoiceMode.M17)),
    P25("P25", listOf(VoiceMode.P25)),
    TETRA("TETRA", listOf(VoiceMode.TETRA));

    /** More than one decoder: the engine detects which one (Engine.setVoiceAuto). */
    val detects: Boolean get() = modes.size > 1

    /**
     * The mask for Engine.setVoiceAuto: bit = VoiceMode ordinal, bit 9 = recognise TETRA, Tetrapol and
     * P25, bit 10 = a channel with analogue FM only plays as FM (Auto only); 0 = one decoder.
     */
    val mask: Int get() = if (!detects) 0 else modes.fold(0) { m, v -> m or (1 shl v.ordinal) } or (if (this == AUTO) NETWORKS or FM else 0)

    companion object {
        const val NETWORKS = 1 shl 9
        const val FM = 1 shl 10

        /** The choice a stored name means (a VoiceChoice or a former VoiceMode name), null if none. */
        fun of(name: String?): VoiceChoice? = when (name) {
            null -> null
            VoiceMode.NXDN48.name, VoiceMode.NXDN96.name -> NXDN
            else -> entries.firstOrNull { it.name == name }
        }

        /** The choice that runs [m]. */
        fun of(m: VoiceMode): VoiceChoice = entries.first { it != AUTO && m in it.modes }
    }
}

/**
 * Systems Auto recognises without decoding them (no voice, no traffic): shown by their type only,
 * with a way into their network display where the app has one ([function]).
 */
enum class VoiceSystem(val function: Function?) {
    TETRA(Function.TETRA), TETRA_DMO(null), TETRAPOL(Function.TETRAPOL), P25(Function.P25);

    /** The name shown; a TETRA main carrier in 430–440 MHz is an amateur radio repeater. */
    fun title(freq: Long): String = when (this) {
        TETRA -> if (freq in AMATEUR_70CM) tr("TETRA · Amateurfunk-Band") else tr("TETRA-Netz")
        TETRA_DMO -> "TETRA DMO"
        TETRAPOL -> "Tetrapol"
        P25 -> "P25"
    }

    companion object {
        /** The 70 cm amateur band (DL), where TETRA repeaters and Direct Mode are amateur radio. */
        val AMATEUR_70CM = 430_000_000L..440_000_000L
    }
}

/** What Auto shows while it plays a channel with analogue FM only. */
fun fmLabel(): String = tr("FM (analog)")

/**
 * What the automatic choice found ([Engine.voiceAutoPoll]): the voice mode that won, or (only while
 * none did) a recognised system; for TETRA Direct Mode its activity: bursts per second over the
 * last 5 s and how long ago the last one came (-1 = none). [fm]: neither, the channel carries
 * analogue FM only and Auto plays it as FM.
 */
data class VoiceFound(val mode: VoiceMode?, val system: VoiceSystem?, val dmoPerSecond: Float = 0f, val dmoAgeMs: Long = -1, val fm: Boolean = false) {
    companion object {
        /** [mode ordinal + 1 or 0, system ordinal + 1 or 0, DMO bursts/s, ms since the last DMO burst or -1, 1 FM or 0] -> what was found. */
        fun parse(v: FloatArray?): VoiceFound {
            if (v == null || v.size < 4) return VoiceFound(null, null)
            val m = (v[0].toInt() - 1).takeIf { it in VoiceMode.entries.indices }?.let { VoiceMode.entries[it] }
            val s = if (m != null) null else (v[1].toInt() - 1).takeIf { it in VoiceSystem.entries.indices }?.let { VoiceSystem.entries[it] }
            val dmo = s == VoiceSystem.TETRA_DMO
            val fm = m == null && s == null && v.size >= 5 && v[4] > 0.5f
            return VoiceFound(m, s, if (dmo) v[2].coerceAtLeast(0f) else 0f, if (dmo && v[3].isFinite() && v[3] >= 0) v[3].toLong() else -1, fm)
        }
    }
}

/** One call: who called whom, when, on which slot; [end] = 0 while it is running. */
data class VoiceCall(
    val mode: VoiceMode,
    val start: Long,
    val end: Long = 0,
    val slot: Int = 0,
    val colorCode: Int = -1,   // DMR colour code / NXDN RAN (radio access number) / P25 NAC (network access code), -1 = not received
    val source: String = "",   // DMR radio ID / dPMR calling ID / NXDN unit ID / P25 radio ID ("" = not received)
    val target: String = "",   // DMR talk group or target ID / dPMR called ID / NXDN group or unit ID
    val group: Boolean = true,
    val freq: Long = 0,        // channel the call was heard on
    val encrypted: Boolean = false,  // DMR, NXDN, P25: announced as encrypted (privacy, cipher type); the decoder plays nothing
    val alias: String = "",    // DMR talker alias ("" = none sent)
    val position: String = "", // DMR, D-STAR, M17: "latitude, longitude" in degrees the radio sent with its voice
    val via: List<String> = emptyList(),  // D-STAR RPT1, RPT2 / YSF downlink, uplink / M17 sender and reflector of a repeated stream ("" = not sent)
    val text: String = "",     // D-STAR: the 20-character message, M17: the text message of the transmission
    val info: String = "",     // YSF: kind of transmission (V/D 1, V/D 2, Voice FR, Data FR: no voice) and DG-ID; NXDN: "EFR" (full rate vocoder); P25: emergency call
    val streamType: Char = ' ', // M17: V voice (3200), W voice + data (1600), D data, P packet, ' ' not yet known
    val can: Int = -1,         // M17 channel access number
    val signed: Boolean = false, // M17: signed stream (the signature is not checked)
) {
    val running: Boolean get() = end == 0L
    val seconds: Long get() = ((if (end == 0L) System.currentTimeMillis() else end) - start) / 1000
}

/** A busy logical slot of a Capacity Plus site: talk group 1-255, or with [private] the radio ID 1-65535 a private or data call goes to. */
data class CapacityPlusBusy(val lsn: Int, val private: Boolean, val id: Int) {
    /** Repeater (1, 2, ...) and time slot (1/2) of the logical slot. */
    val repeater: Pair<Int, Int> get() = (lsn + 1) / 2 to 2 - lsn % 2
}

/**
 * Motorola Capacity Plus as a DMR repeater broadcasts it (the engine reads its status and
 * neighbour CSBKs). [rest] = logical slot number of the rest channel 1-16 (0 = not known),
 * [site] = own site number (0 = not sent), [neighbours] = site number and its rest channel (0 =
 * not sent), [busy] = the busy logical slots of the last complete status (null = not known; empty
 * = none busy), [busyAt] = when a record last carried it,
 * [seen] = when it was last heard. Shown only; nothing of it goes into the call log.
 */
data class CapacityPlus(
    val colorCode: Int,
    val linked: Boolean,
    val rest: Int,
    val site: Int,
    val neighbours: List<Pair<Int, Int>>,
    val seen: Long,
    val busy: List<CapacityPlusBusy>? = null,
    val busyAt: Long = seen,
) {
    /** Repeater (1, 2, ...) and time slot (1/2) of the rest channel, null if not known. */
    val restRepeater: Pair<Int, Int>? get() = if (rest in 1..16) (rest + 1) / 2 to 2 - rest % 2 else null

    companion object {
        /** Shown this long after the last status CSBK (a rest channel sends them many times a second). */
        const val AGE_MS = 30_000L

        /**
         * The busy list is not known this long after the last record that carried one (the engine
         * ages it the same way while CSBKs come; this covers CSBKs that stop, e.g. when the rest
         * channel has moved and this carrier carries a call).
         */
        const val BUSY_AGE_MS = 5_000L

        /** After a frequency change, records from polls begun before this time has passed are dropped. */
        const val SETTLE_MS = 500L

        private val digits = Regex("[0-9]{1,5}")

        /** C|cc|linked|rest LSN|site|site:rest,…|LSN:G:talk group,LSN:P:radio ID,… ("?" not known) -> the state, null if a field is out of range. */
        fun parse(p: List<String>, now: Long): CapacityPlus? {
            if (p.size < 6 || p[0] != "C") return null
            val cc = p[1].toIntOrNull()?.takeIf { it in 0..15 } ?: return null
            val rest = p[3].toIntOrNull()?.takeIf { it in 0..16 } ?: return null
            val site = p[4].toIntOrNull()?.takeIf { it in 0..15 } ?: return null
            val nb = p[5].split(',').filter { it.isNotEmpty() }.map { e ->
                val (a, b) = e.split(':').let { (it.getOrNull(0)?.toIntOrNull() ?: -1) to (it.getOrNull(1)?.toIntOrNull() ?: -1) }
                if (a !in 1..15 || b !in 0..15) return null
                a to b
            }
            val busy = when (val b = p.getOrNull(6)) {
                null, "?" -> null
                else -> b.split(',').filter { it.isNotEmpty() }.map { e ->
                    val f = e.split(':')
                    if (f.size != 3 || !digits.matches(f[0]) || !digits.matches(f[2])) return null
                    val lsn = f[0].toInt().takeIf { it in 1..16 } ?: return null
                    val private = when (f[1]) { "G" -> false; "P" -> true; else -> return null }
                    val id = f[2].toInt().takeIf { if (private) it in 1..65535 else it in 1..255 } ?: return null
                    CapacityPlusBusy(lsn, private, id)
                }.also { l -> if (l.size > 16 || l.map { it.lsn }.toSet().size != l.size) return null }
            }
            return CapacityPlus(cc, p[2] == "1", rest, site, nb.take(6), now, busy, busyAt = now)
        }
    }
}

/** NXDN baud rate of the decoder for [mode], 0 = not NXDN. */
val VoiceMode.nxdnBaud: Int get() = when (this) { VoiceMode.NXDN48 -> 2400; VoiceMode.NXDN96 -> 4800; else -> 0 }

/**
 * An NXDN control channel as its CACs describe the site (SITE_INFO / SRV_INFO): [ran] of the
 * site, the Location ID as [category] (0 global, 2 regional, 1 local), [system] code and [site]
 * code; [seen] = when it was last heard. Shown only; nothing of it goes into the call log.
 */
data class NxdnSite(val ran: Int, val category: Int, val system: Int, val site: Int, val seen: Long) {
    companion object {
        /** Shown this long after the last CAC with the Location ID. */
        const val AGE_MS = 30_000L

        /** Q|RAN|category|system code|site code -> the site, null if a field is out of range (NXDN TS 1-A table 6.5-1). */
        fun parse(p: List<String>, now: Long): NxdnSite? {
            if (p.size < 5 || p[0] != "Q") return null
            val ran = p[1].toIntOrNull()?.takeIf { it in 0..63 } ?: return null
            val cat = p[2].toIntOrNull()?.takeIf { it in 0..2 } ?: return null
            val (systemBits, siteBits) = when (cat) { 0 -> 10 to 12; 2 -> 14 to 8; else -> 17 to 5 }
            val system = p[3].toIntOrNull()?.takeIf { it in 0 until (1 shl systemBits) } ?: return null
            val site = p[4].toIntOrNull()?.takeIf { it in 0 until (1 shl siteBits) } ?: return null
            return NxdnSite(ran, cat, system, site, now)
        }
    }
}

/**
 * A P25 phase 2 signal (TDMA). [readable] false: it is there, but the WACN, system ID and NAC its
 * scrambling starts from are not found (yet), so nothing of it can be read; the engine works them
 * out from the signal itself. [seen] = when the engine last reported it (with every poll).
 */
data class P25Phase2(val readable: Boolean, val wacn: Int, val system: Int, val nac: Int, val seen: Long) {
    companion object {
        /** Shown this long after the last report. */
        const val AGE_MS = 2_000L

        /** T|1 not readable, 2 read|WACN|system ID|NAC -> the state, null if a field is out of range. */
        fun parse(p: List<String>, now: Long): P25Phase2? {
            if (p.size < 5 || p[0] != "T") return null
            val state = p[1].toIntOrNull()?.takeIf { it in 1..2 } ?: return null
            val wacn = p[2].toIntOrNull()?.takeIf { it in 0..0xFFFFF } ?: return null
            val system = p[3].toIntOrNull()?.takeIf { it in 0..0xFFF } ?: return null
            val nac = p[4].toIntOrNull()?.takeIf { it in 0..0xFFF } ?: return null
            return P25Phase2(state == 2, wacn, system, nac, now)
        }
    }
}

/** Turns the engine's events into a call log; keeps the IDs of the last header per slot. */
class DigitalVoiceRunner(private val scope: CoroutineScope) {
    private val _calls = MutableStateFlow<List<VoiceCall>>(emptyList())
    val calls: StateFlow<List<VoiceCall>> = _calls
    private var job: Job? = null
    /**
     * Which start a poll belongs to. Cancelling the poll loop does not stop a read already in the
     * engine: without this, its records would land after [stop] and leave a call "running" for
     * good. Changed and compared under [lock], which also keeps [clear] out of a poll's update.
     */
    private var generation = 0
    private val lock = Any()
    private var mode = VoiceMode.DMR
    /** The engine detects the mode of each transmission among those of the choice ([found]). */
    private var detecting = false
    private val _found = MutableStateFlow<VoiceFound?>(null)
    /** What the engine's automatic choice found while [VoiceChoice.detects]; null otherwise. */
    val found: StateFlow<VoiceFound?> = _found
    /**
     * Called on the poll's thread when [found] names another mode or system ([other] true: Radio sets
     * the channel filter), or when only FM starts or ends ([other] false: the filter stays, and the
     * receiver's signal detector with it, which tells VoiceAuto that the carrier is still there).
     */
    var onFound: ((f: VoiceFound?, other: Boolean) -> Unit)? = null
    private val lastHeader = mutableMapOf<Int, VoiceCall>()
    private val _capacityPlus = MutableStateFlow<CapacityPlus?>(null)
    /** DMR: the Capacity Plus system the carrier belongs to, null if none was heard (see [CapacityPlus]). */
    val capacityPlus: StateFlow<CapacityPlus?> = _capacityPlus
    private val _nxdnSite = MutableStateFlow<NxdnSite?>(null)
    /** NXDN: the site of the control channel tuned to, null if none was heard (see [NxdnSite]). */
    val nxdnSite: StateFlow<NxdnSite?> = _nxdnSite
    private val _p25Phase2 = MutableStateFlow<P25Phase2?>(null)
    /** P25: the phase 2 signal on the channel, null if there is none (see [P25Phase2]). */
    val p25Phase2: StateFlow<P25Phase2?> = _p25Phase2
    /** Clock of [freq] changes (tests set their own). */
    internal var clock: () -> Long = System::currentTimeMillis
    @Volatile private var freqChangedAt = Long.MIN_VALUE / 2
    /**
     * Frequency new calls are logged with (the channel scan changes it). Another one forgets
     * Capacity Plus, the NXDN site and P25 phase 2, and C, Q and T records from polls begun before it or within
     * [CapacityPlus.SETTLE_MS] after it are dropped: they may still be of the old channel (the
     * engine forgets it only when it retunes, just after this).
     */
    @Volatile var freq: Long = 0
        set(v) {
            if (v != field) {
                freqChangedAt = clock()
                _capacityPlus.value = null
                _nxdnSite.value = null
                _p25Phase2.value = null
            }
            field = v
        }

    /** Starts polling the native decoder of [m] alone. */
    fun start(m: VoiceMode) = start(VoiceChoice.of(m), m, single = true)

    /**
     * Starts the decoders of [c] and polls them: one mode as before, or with [VoiceChoice.detects]
     * all of its modes side by side in the engine's automatic choice. [m] = the mode a single choice
     * runs (for a detecting one only where calls are logged until one is found); [single] runs [m]
     * alone whatever the choice.
     */
    fun start(c: VoiceChoice, m: VoiceMode, single: Boolean = false) {
        stop()
        detecting = c.detects && !single
        mode = m
        val detects = detecting
        if (detects) {
            Engine.setDmrDecoder(false)
            Engine.setDpmrDecoder(false)
            Engine.setNxdnDecoder(0)
            Engine.setSignallingDecoder(0)
            Engine.setM17Decoder(false)
            Engine.setVoiceAuto(c.mask)
            _found.value = VoiceFound(null, null)
        } else {
            Engine.setVoiceAuto(0)
            Engine.setDmrDecoder(m == VoiceMode.DMR)
            Engine.setDpmrDecoder(m == VoiceMode.DPMR)
            Engine.setNxdnDecoder(m.nxdnBaud)
            if (m == VoiceMode.M17) Engine.setM17Decoder(true)  // each of the two sets the one sink, the last call counts
            else Engine.setSignallingDecoder(if (m == VoiceMode.DSTAR) 1 else if (m == VoiceMode.YSF) 2 else if (m == VoiceMode.P25) 3 else if (m == VoiceMode.TETRA) 4 else 0)
        }
        val gen = synchronized(lock) { ++generation }
        job = scope.launch {
            while (isActive) {
                pollRound("Digitalfunk") {
                    val polledAt = clock()
                    val lines = Engine.digitalVoicePoll().lineSequence().filter { it.isNotBlank() }.toList()
                    val f = if (detects) VoiceFound.parse(Engine.voiceAutoPoll()) else null
                    synchronized(lock) {
                        if (gen == generation) {
                            lines.forEach { handle(it, polledAt = polledAt) }
                            if (f != null) found(f, clock())
                        }
                    }
                }
                expire()
                delay(200)
            }
        }
    }

    /**
     * The automatic choice reports [f]: another mode that won ends the calls of the others still
     * shown as running (their decoders were no longer fed, an end may not have come), and from then
     * on it is the mode new calls of an unclear record go to.
     */
    internal fun found(f: VoiceFound, now: Long = System.currentTimeMillis()) {
        val before = _found.value
        if (f.mode != null && f.mode != before?.mode) {
            mode = f.mode
            _calls.value = _calls.value.map { if (it.running && it.mode != f.mode) it.copy(end = now) else it }
        }
        if (f != before) {
            _found.value = f
            // the activity of Direct Mode changes with every poll: only another mode or system counts
            val other = f.mode != before?.mode || f.system != before?.system
            if (other || f.fm != before?.fm) onFound?.invoke(f, other)
        }
    }

    /** Stops polling. */
    fun stop() {
        job?.cancel()
        job = null
        if (Engine.loaded) {
            Engine.setVoiceAuto(0)
            Engine.setDmrDecoder(false)
            Engine.setDpmrDecoder(false)
            Engine.setNxdnDecoder(0)
            Engine.setSignallingDecoder(0)
            Engine.setM17Decoder(false)
        }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            generation++
            _calls.value = _calls.value.map { if (it.running) it.copy(end = now) else it }
            _capacityPlus.value = null
            _nxdnSite.value = null
            _p25Phase2.value = null
            _found.value = null
        }
    }

    /**
     * Forgets Capacity Plus once its CSBKs have stopped for [CapacityPlus.AGE_MS], its busy list after
     * [CapacityPlus.BUSY_AGE_MS], the NXDN site after [NxdnSite.AGE_MS],
     * P25 phase 2 after [P25Phase2.AGE_MS].
     */
    internal fun expire(now: Long = System.currentTimeMillis()) {
        _nxdnSite.value?.let { if (now - it.seen > NxdnSite.AGE_MS) _nxdnSite.value = null }
        _p25Phase2.value?.let { if (now - it.seen > P25Phase2.AGE_MS) _p25Phase2.value = null }
        val c = _capacityPlus.value ?: return
        if (now - c.seen > CapacityPlus.AGE_MS) _capacityPlus.value = null
        else if (c.busy != null && now - c.busyAt > CapacityPlus.BUSY_AGE_MS) _capacityPlus.value = c.copy(busy = null)
    }

    /** Forgets the call list. */
    fun clear() = synchronized(lock) {  // not between a poll's read of the list and its write
        _calls.value = _calls.value.filter { it.running }
    }

    /**
     * Takes one native record (D|… DMR, C|… DMR Capacity Plus, P|… dPMR, N|… NXDN, Q|… NXDN control
     * channel, S|… D-STAR, Y|… System Fusion, A|… P25, T|… P25 phase 2, T|… TETRA, M|… M17) and updates the call list. [polledAt] = when
     * the poll that brought it began.
     */
    internal fun handle(line: String, now: Long = System.currentTimeMillis(), polledAt: Long = now) {
        val p = line.split('|')
        if (p.size < 2) return
        if (p[0] == "C") {
            if ((mode == VoiceMode.DMR || detecting) && polledAt >= freqChangedAt + CapacityPlus.SETTLE_MS) CapacityPlus.parse(p, now)?.let { _capacityPlus.value = it }
            return
        }
        if (p[0] == "Q") {
            if ((mode.nxdnBaud > 0 || detecting) && polledAt >= freqChangedAt + CapacityPlus.SETTLE_MS) NxdnSite.parse(p, now)?.let { _nxdnSite.value = it }
            return
        }
        if (p[0] == "T") {
            if (mode == VoiceMode.P25 && polledAt >= freqChangedAt + CapacityPlus.SETTLE_MS) P25Phase2.parse(p, now)?.let { _p25Phase2.value = it }
            return
        }
        val list = _calls.value.toMutableList()
        if (p[0] == "D" && p.size >= 7) {
            val slot = p[2].toIntOrNull() ?: 0
            val cc = p[3].toIntOrNull() ?: -1
            val src = p[4].takeIf { it != "0" } ?: ""
            val dst = p[5].takeIf { it != "0" } ?: ""
            val group = p[6] == "1"
            val enc = p.getOrNull(7) == "1"
            val position = if (p.getOrNull(8).isNullOrEmpty() || p.getOrNull(9).isNullOrEmpty()) "" else "${p[8]}, ${p[9]}"
            val alias = p.getOrNull(10) ?: ""
            val i = list.indexOfFirst { it.running && it.mode == VoiceMode.DMR && it.slot == slot }
            when (p[1]) {
                "H" -> {
                    val h = VoiceCall(VoiceMode.DMR, now, slot = slot, colorCode = cc, source = src, target = dst, group = group, encrypted = enc, alias = alias, position = position)
                    lastHeader[slot] = h
                    if (i >= 0) list[i] = list[i].copy(source = src, target = dst, group = group, colorCode = cc, encrypted = enc, alias = alias, position = position)
                }
                "V" -> if (i < 0) {
                    val h = lastHeader[slot]?.takeIf { now - it.start < 3000 }
                    list.add(0, VoiceCall(VoiceMode.DMR, now, slot = slot, colorCode = h?.colorCode ?: -1, source = h?.source ?: "", target = h?.target ?: "", group = h?.group ?: true, freq = freq, encrypted = h?.encrypted ?: false, alias = h?.alias ?: "", position = h?.position ?: ""))
                }
                "E" -> if (i >= 0) list[i] = list[i].copy(end = now, source = list[i].source.ifEmpty { src }, target = list[i].target.ifEmpty { dst }, encrypted = list[i].encrypted || enc)
            }
        } else if (p[0] == "P" && p.size >= 4) {
            val i = list.indexOfFirst { it.running && it.mode == VoiceMode.DPMR }
            when (p[1]) {
                "V" -> if (i < 0) list.add(0, VoiceCall(VoiceMode.DPMR, now, target = p[2], source = p[3], freq = freq))
                "I" -> if (i >= 0) list[i] = list[i].copy(target = p[2].ifEmpty { list[i].target }, source = p[3].ifEmpty { list[i].source })
                "E" -> if (i >= 0) list[i] = list[i].copy(end = now, target = p[2].ifEmpty { list[i].target }, source = p[3].ifEmpty { list[i].source })
            }
        } else if (p[0] == "N" && p.size >= 8) {
            // N|kind|RAN|source|destination|group|encrypted|EFR|baud: each record tells all that is
            // known of the transmission so far (RAN -1 and IDs 0 = not yet); the baud names the rate
            // (older engines sent none: the mode decides)
            val m = when (p.getOrNull(8)) { "4800" -> VoiceMode.NXDN96; "2400" -> VoiceMode.NXDN48; else -> if (mode == VoiceMode.NXDN96) VoiceMode.NXDN96 else VoiceMode.NXDN48 }
            val ran = p[2].toIntOrNull()?.takeIf { it in 0..63 } ?: -1
            val src = p[3].takeIf { it != "0" && it.all(Char::isDigit) } ?: ""
            val dst = p[4].takeIf { it != "0" && it.all(Char::isDigit) } ?: ""
            val heard = VoiceCall(m, now, colorCode = ran, source = src, target = dst, group = p[5] == "1", freq = freq, encrypted = p[6] == "1", info = if (p[7] == "1") "EFR" else "")
            val i = list.indexOfFirst { it.running && it.mode == m }
            if (i >= 0 && p[1] == "V") {
                // a new transmission while one still runs (its end was not heard): that one ends here
                list[i] = list[i].copy(end = now)
                list.add(0, heard)
            } else if (i < 0) {
                if (p[1] != "E") list.add(0, heard)
            } else {
                val c = list[i]
                list[i] = c.copy(
                    colorCode = if (ran >= 0) ran else c.colorCode, source = src.ifEmpty { c.source }, target = dst.ifEmpty { c.target },
                    group = if (src.isNotEmpty() || dst.isNotEmpty()) heard.group else c.group, encrypted = c.encrypted || heard.encrypted,
                    info = heard.info.ifEmpty { c.info }, end = if (p[1] == "E") now else 0,
                )
            }
        } else if ((p[0] == "S" && p.size >= 10) || (p[0] == "Y" && p.size >= 9)) {
            // Every record tells all that is known of the transmission: V starts a call, H adds
            // to it, E ends it. The fields come from the air: only printable ASCII is kept.
            val heard = if (p[0] == "S") dstarCall(p, now) else ysfCall(p, now)
            val i = list.indexOfFirst { it.running && it.mode == heard.mode }
            val call = if (i >= 0) heard.copy(start = list[i].start, freq = list[i].freq) else heard
            val done = if (p[1] == "E") call.copy(end = now) else call
            if (i >= 0) list[i] = done else list.add(0, done)
        } else if (p[0] == "A" && p.size >= 8) {
            // Every record tells all that is known of the call: V starts one (a running one whose end
            // was missed ends there), H adds to it, E ends it. Phase 2 names its time slot (1/2), each
            // with its own call; phase 1 has none (0).
            val slot = p.getOrNull(8)?.toIntOrNull()?.takeIf { it in 1..2 } ?: 0
            val heard = VoiceCall(
                VoiceMode.P25, now, slot = slot, colorCode = p[2].toIntOrNull()?.takeIf { it in 0..0xFFF } ?: -1,
                source = p[3].takeIf { it != "0" && it.all(Char::isDigit) } ?: "", target = p[4].takeIf { it != "0" && it.all(Char::isDigit) } ?: "",
                group = p[5] == "1", freq = freq, encrypted = p[6] == "1", info = if (p[7] == "1") tr("Notruf") else "",
            )
            val i = list.indexOfFirst { it.running && it.mode == VoiceMode.P25 && it.slot == slot }
            if (i >= 0 && p[1] == "V") list[i] = list[i].copy(end = now)
            val done = if (p[1] == "E") heard.copy(end = now) else heard
            if (i >= 0 && p[1] != "V") list[i] = done.copy(start = list[i].start, freq = list[i].freq) else list.add(0, done)
        } else if (p[0] == "T" && p.size >= 9) {
            // As P25's. A base station's caller is not known: that is in the signalling of the call's set-up.
            val direct = p[2] == "1"
            val net = p[4].toIntOrNull()?.takeIf { it > 0 }?.let { "MCC $it · MNC ${p[5]}" }
            val heard = VoiceCall(
                VoiceMode.TETRA, now, slot = p[3].toIntOrNull() ?: 0,
                source = p[6].takeIf { it != "0" && it.all(Char::isDigit) } ?: "", target = p[7].takeIf { it != "0" && it.all(Char::isDigit) } ?: "",
                freq = freq, encrypted = p[8] == "1", info = listOfNotNull(if (direct) tr("Direktmodus") else tr("Basisstation"), net).joinToString(" · "),
            )
            val i = list.indexOfFirst { it.running && it.mode == VoiceMode.TETRA }
            if (i >= 0 && p[1] == "V") list[i] = list[i].copy(end = now)
            val done = if (p[1] == "E") heard.copy(end = now) else heard
            if (i >= 0 && p[1] != "V") list[i] = done.copy(start = list[i].start, freq = list[i].freq) else list.add(0, done)
        } else if (p[0] == "M" && p.size >= 13) {
            // Every record tells all that is known of the transmission: V starts one (a running
            // one whose end was missed ends there), H adds to it, E ends it.
            val heard = m17Call(p, now)
            val i = list.indexOfFirst { it.running && it.mode == VoiceMode.M17 }
            when (p[1]) {
                "V" -> {
                    if (i >= 0) list[i] = list[i].copy(end = now)
                    list.add(0, heard)
                }
                "H", "E" -> {
                    val done = if (p[1] == "E") heard.copy(end = now) else heard
                    if (i >= 0) list[i] = done.copy(start = list[i].start, freq = list[i].freq) else list.add(0, done)
                }
            }
        }
        _calls.value = list.take(300)
    }

    /** S|kind|MY|suffix|UR|RPT1|RPT2|latitude|longitude|text */
    private fun dstarCall(p: List<String>, now: Long): VoiceCall {
        val my = airText(p[2], 8)
        val suffix = airText(p[3], 4)
        val ur = airText(p[4], 8)
        return VoiceCall(
            VoiceMode.DSTAR, now, freq = freq,
            source = if (suffix.isEmpty() || my.isEmpty()) my else "$my/$suffix",
            target = ur,
            group = ur == "CQCQCQ",
            // a simplex transmission names no repeater ("DIRECT")
            via = listOf(airText(p[5], 8), airText(p[6], 8)).map { if (it == "DIRECT") "" else it },
            position = airPosition(p[7], p[8]),
            text = airText(p[9], 20),
        )
    }

    /** Y|kind|source|destination|downlink|uplink|data type|call mode|DG-ID */
    private fun ysfCall(p: List<String>, now: Long): VoiceCall {
        val dst = airText(p[3], 10)
        val group = p[7] != "3"
        val kind = when (p[6]) { "0" -> "V/D 1"; "1" -> "Data FR"; "2" -> "V/D 2"; "3" -> "Voice FR"; else -> "" }
        val dgId = p[8].toIntOrNull()?.takeIf { it in 1..99 }
        return VoiceCall(
            VoiceMode.YSF, now, freq = freq,
            source = airText(p[2], 10),
            // a group call goes to everybody: radios fill the field with asterisks (and their ID)
            target = if (group && (dst.isEmpty() || dst.startsWith("*"))) "ALL" else dst,
            group = group,
            via = listOf(airText(p[4], 10), airText(p[5], 10)),
            info = listOfNotNull(kind.ifEmpty { null }, dgId?.let { "DG-ID $it" }).joinToString(" · "),
        )
    }

    /** M|kind|source|destination|type|CAN|encrypted|signed|latitude|longitude|originator|reflector|text */
    private fun m17Call(p: List<String>, now: Long): VoiceCall {
        val src = airUtf8(p[2], 12)
        val originator = airUtf8(p[10], 12)
        val reflector = airUtf8(p[11], 12)
        val lat = p[8].toDoubleOrNull()
        val lon = p[9].toDoubleOrNull()
        val valid = lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0
        return VoiceCall(
            VoiceMode.M17, now, freq = freq,
            // a repeater or gateway sends with its own callsign and names the one who talks
            source = originator.ifEmpty { src },
            target = airUtf8(p[3], 12),
            via = if (originator.isEmpty()) emptyList() else listOf(src, reflector),
            streamType = p[4].firstOrNull()?.takeIf { it in "VWDP" } ?: ' ',
            can = p[5].toIntOrNull()?.takeIf { it in 0..15 } ?: -1,
            encrypted = p[6] == "1",
            signed = p[7] == "1",
            position = if (valid) "${p[8]}, ${p[9]}" else "",
            text = airUtf8(p[12], 52),
        )
    }
}

/** A text field received over the air for display: printable ASCII only, at most [max] characters, no outer blanks. */
internal fun airText(s: String, max: Int): String = s.take(max).map { if (it in ' '..'~') it else '?' }.joinToString("").trim()

/** "latitude, longitude" from two number fields, "" unless both are valid degrees. */
internal fun airPosition(lat: String, lon: String): String {
    val la = lat.toDoubleOrNull() ?: return ""
    val lo = lon.toDoubleOrNull() ?: return ""
    if (la.isNaN() || lo.isNaN() || la < -90 || la > 90 || lo < -180 || lo > 180) return ""
    return "$lat, $lon"
}

/**
 * Text received over the air (UTF-8) for display: control and format characters (line breaks,
 * direction overrides, zero-width marks) become spaces, runs of spaces one, at most [max]
 * characters, no outer blanks.
 */
internal fun airUtf8(s: String, max: Int): String {
    val sb = StringBuilder()
    var i = 0
    while (i < s.length && sb.length < max) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        val t = Character.getType(cp)
        val bad = Character.isISOControl(cp) || t == Character.FORMAT.toInt() || t == Character.SURROGATE.toInt() ||
            t == Character.PRIVATE_USE.toInt() || t == Character.UNASSIGNED.toInt() || t == Character.LINE_SEPARATOR.toInt() ||
            t == Character.PARAGRAPH_SEPARATOR.toInt()
        if (bad || Character.isWhitespace(cp)) {
            if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
        } else {
            sb.appendCodePoint(cp)
        }
    }
    return sb.toString().trim()
}
