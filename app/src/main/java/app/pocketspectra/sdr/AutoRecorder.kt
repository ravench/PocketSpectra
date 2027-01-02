// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.AppLog
import app.pocketspectra.data.Demod
import app.pocketspectra.data.formatFreq
import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount
import app.pocketspectra.sat.Observer
import app.pocketspectra.sat.Pass
import app.pocketspectra.sat.SATELLITES
import app.pocketspectra.sat.SatInfo
import app.pocketspectra.sat.findPasses
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * One step of a recording program: a function (analog radio or a decoder) on a frequency for a
 * time. [sat] (a catalogue number) makes it a satellite reception; in a program that starts at a
 * pass of that satellite the step lasts until the satellite has set. [demod] is the modulation
 * of an analog or SSTV step, [mode] the kind of a digital voice step (a [VoiceChoice] name or a former [VoiceMode] name) or
 * FT8/FT4/WSPR/JS8/Q65/MSK144/FST4 (a [Ft8Mode] name); a step without one runs with what is set when it starts.
 */
data class RecStep(
    val fn: Function,
    val freq: Long? = null,
    val demod: Demod? = null,
    val minutes: Int = 10,
    val sat: Int? = null,
    val mode: String? = null,
) {
    /** The voice choice of a digital voice step: Auto, a standard, or a former mode name (NXDN48/NXDN96: NXDN). */
    val voiceChoice: VoiceChoice? get() = if (fn == Function.DIGIVOICE) VoiceChoice.of(mode) else null
    /** Its label: a former mode name keeps its own (NXDN96), else the choice's. */
    val voiceLabel: String? get() = if (fn != Function.DIGIVOICE) null else VoiceMode.entries.firstOrNull { it.name == mode }?.label ?: voiceChoice?.label
    val ft8Mode: Ft8Mode? get() = if (fn == Function.FT8) Ft8Mode.entries.firstOrNull { it.name == mode } else null
}

/** When a program starts: by hand, at a time, or at the next pass of a satellite. */
enum class RecStart { NOW, TIME, PASS }

/**
 * A recording program: steps run one after the other, [rounds] times (0 = until stopped).
 * [armed] programs start by themselves at [nextAt]; [repeat] plans the next day (time) or the
 * next pass again after each run.
 */
data class RecPlan(
    val id: Long,
    val name: String,
    val steps: List<RecStep>,
    val rounds: Int = 1,
    val start: RecStart = RecStart.NOW,
    /** RecStart.TIME: the start time (ms); a repeating one moves on by a day */
    val at: Long = 0,
    val sat: Int? = null,
    val minElevation: Int = 20,
    val repeat: Boolean = false,
    val armed: Boolean = false,
    /** the start the alarm is set for (0 = none) */
    val nextAt: Long = 0,
    /** RecStart.PASS: end of the pass [nextAt] belongs to */
    val passEnd: Long = 0,
)

/** The running program: where it stands. */
data class RecLive(
    val plan: RecPlan,
    val round: Int,
    val step: Int,
    val stepStart: Long,
    val stepEnd: Long,
    val results: Int,
    val note: String = "",
    /** the recorder has seen the step's function run */
    val started: Boolean = false,
)

/** A finished report on disk. */
data class RecReport(val file: File, val title: String, val time: Long)

/** One line of the results: when it was heard, its text, optionally a picture. */
internal class RecItem(var time: Long, var text: String, var image: File? = null)

/** What one step brought: lines, signal statistics, notes (stick lost, nothing started …). */
internal class StepResult(val step: RecStep, val round: Int, val start: Long) {
    var end = start
    var freq: Long? = step.freq
    val items = LinkedHashMap<String, RecItem>()
    private var released = -1
    /** How many lines the step brought, also after [release]. */
    val count: Int get() = if (released >= 0) released else items.size
    val notes = mutableListOf<String>()
    var summary = ""
    private var snrN = 0
    private var snrSum = 0.0
    var snrMax: Float? = null
    private var levelN = 0
    private var levelSum = 0.0
    var clipMax = 0.0
    val snrAvg: Double? get() = if (snrN > 0) snrSum / snrN else null
    val levelAvg: Double? get() = if (levelN > 0) levelSum / levelN else null

    fun sample(snr: Float?, level: DoubleArray?) {
        if (snr != null && snr.isFinite()) { snrN++; snrSum += snr; snrMax = maxOf(snrMax ?: snr, snr) }
        if (level != null && level.size > 1 && level[1].isFinite()) { levelN++; levelSum += level[1]; clipMax = maxOf(clipMax, level[0]) }
    }

    fun note(s: String) { if (s !in notes) notes += s }

    /** Drops the lines once they are in the report file: a long program does not keep them all in memory. */
    fun release() { released = items.size; items.clear() }
}

/**
 * Auto recorder: runs programs of functions in the background (the stick service keeps the
 * process alive), collects what the decoders bring and writes a report (HTML) at the end.
 * Programs are kept in the preferences; a planned start is left to [alarm] (the Android app
 * sets an AlarmManager alarm, elsewhere a coroutine waits).
 */
object AutoRecorder {
    /** Starts programs at their time. */
    interface Alarm {
        fun set(plan: RecPlan)
        fun cancel(id: Long)
        /** whether the start comes on the minute (Android: exact alarms allowed) */
        val exact: Boolean get() = true
        /** opens the system setting that allows exact starts */
        fun requestExact(ctx: android.content.Context) {}
    }

    /** Waits in a coroutine: for the desktop, where the program runs as long as the window is open. */
    private object CoroutineAlarm : Alarm {
        private val jobs = HashMap<Long, Job>()
        override fun set(plan: RecPlan) {
            cancel(plan.id)
            jobs[plan.id] = Radio.scope.launch {
                if (plan.nextAt - WARN_BEFORE_MS > System.currentTimeMillis()) { waitUntil(plan.nextAt - WARN_BEFORE_MS); warn(plan.id) }
                waitUntil(plan.nextAt)
                if (tooLate(plan, System.currentTimeMillis())) missed(plan.id) else fire(plan.id)
            }
        }
        override fun cancel(id: Long) { jobs.remove(id)?.cancel() }

        /**
         * Waits for the wall clock in short steps: [delay] counts a monotonic clock that stands still
         * while the computer sleeps (lid closed), so one long delay would come late by the sleep.
         */
        private suspend fun waitUntil(t: Long) {
            while (true) {
                val left = t - System.currentTimeMillis()
                if (left <= 0) return
                delay(minOf(left, WAKE_STEP_MS))
            }
        }
    }

    /** How often a waiting start looks at the clock (after the computer woke up, it starts within this). */
    private const val WAKE_STEP_MS = 15_000L
    /** A start missed by more than this (the computer slept) is left out; a pass counts until its end. */
    internal const val LATE_MAX_MS = 10 * 60_000L

    /** Whether the start of [p] is too late at [now] to still run. */
    internal fun tooLate(p: RecPlan, now: Long): Boolean =
        if (p.start == RecStart.PASS && p.passEnd > 0) now >= p.passEnd - 60_000 else now - p.nextAt > LATE_MAX_MS

    /** A start that came too late (the computer slept through it): left out, a repeating program planned again. */
    internal fun missed(id: Long) {
        val p = _plans.value.firstOrNull { it.id == id } ?: return
        if (!p.armed) return
        AppLog.w("Auto-Recorder: ${p.name} verpasst (Rechner im Ruhezustand?)")
        skipped = id to p.nextAt
        fire(id)
    }

    var alarm: Alarm = CoroutineAlarm

    /**
     * Keeps the computer awake (true) or lets it sleep again (false); returns an error text when it
     * cannot. Set by the Linux edition (systemd-inhibit); null where the system wakes the app
     * itself (Android's alarm): no switch then.
     */
    var keepAwake: ((Boolean) -> String?)? = null
    private val _awakeError = MutableStateFlow<String?>(null)
    /** Why the computer cannot be kept awake (null: it is, or the switch is off). */
    val awakeError: StateFlow<String?> = _awakeError
    private val _keepAwakeOn = MutableStateFlow(false)
    val keepAwakeOn: StateFlow<Boolean> = _keepAwakeOn
    private var awakeJob: Job? = null

    /** The switch "Wach bleiben, solange ein Programm geplant ist". */
    fun setKeepAwake(on: Boolean) {
        Radio.prefs.recKeepAwake = on
        _keepAwakeOn.value = on
    }

    /** Whether the computer should stay awake: the switch is on and a program is planned or runs. */
    internal fun wantAwake(on: Boolean, plans: List<RecPlan>, live: RecLive?): Boolean =
        on && (live != null || plans.any { it.armed && it.nextAt > 0 })

    /** Follows the programs and the switch and holds the computer awake while [wantAwake]. */
    fun watchAwake() {
        val hold = keepAwake ?: return
        _keepAwakeOn.value = Radio.prefs.recKeepAwake
        awakeJob?.cancel()
        awakeJob = Radio.scope.launch {
            combine(_keepAwakeOn, _plans, _live) { on, plans, live -> wantAwake(on, plans, live) }
                .distinctUntilChanged()
                .collect { want -> _awakeError.value = runCatching { hold(want) }.getOrElse { it.message ?: it.toString() } }
        }
    }

    /** A planned start coming up while something else is received: shown so it can be skipped. */
    data class Upcoming(val id: Long, val name: String, val at: Long)
    private val _upcoming = MutableStateFlow<Upcoming?>(null)
    val upcoming: StateFlow<Upcoming?> = _upcoming
    /** Shows or (null) removes the notice outside the app (Android: a notification with "Überspringen"). */
    var notifier: ((Upcoming?) -> Unit)? = null
    /** The start the user skipped: program id and its start time. */
    @Volatile private var skipped: Pair<Long, Long>? = null
    /** How long before a planned start the notice comes. */
    const val WARN_BEFORE_MS = 60_000L
    /** A start nearer than this is not moved any more: its notice may be showing. */
    private const val SHIFT_MIN_MS = 3 * 60_000L

    /**
     * A minute before a planned start: when the user is receiving something (not a program),
     * the start would end it; the notice offers to skip this start.
     */
    fun warn(id: Long) {
        val p = _plans.value.firstOrNull { it.id == id } ?: return
        if (!p.armed || p.nextAt <= 0 || _live.value != null) return
        if (Radio.function.value == Function.IDLE) return  // nothing to end: no question
        val u = Upcoming(p.id, p.name, p.nextAt)
        _upcoming.value = u
        runCatching { notifier?.invoke(u) }
        AppLog.i("Auto-Recorder: ${p.name} startet in einer Minute, Hinweis gezeigt")
    }

    /** Skips the coming start of [id] (the notice's "Überspringen"); a repeating program stays planned. */
    fun skip(id: Long) {
        val u = _upcoming.value
        if (u != null && u.id == id) skipped = id to u.at
        _upcoming.value = null
        runCatching { notifier?.invoke(null) }
        AppLog.i("Auto-Recorder: nächster Start übersprungen")
    }

    /** The notice was read and the start may come ("OK"). */
    fun dismissUpcoming() {
        _upcoming.value = null
        runCatching { notifier?.invoke(null) }
    }

    private val _plans = MutableStateFlow<List<RecPlan>>(emptyList())
    val plans: StateFlow<List<RecPlan>> = _plans
    private val _live = MutableStateFlow<RecLive?>(null)
    val live: StateFlow<RecLive?> = _live
    private val _reports = MutableStateFlow<List<RecReport>>(emptyList())
    val reports: StateFlow<List<RecReport>> = _reports
    /** The last report written (to offer it right away). */
    private val _lastReport = MutableStateFlow<RecReport?>(null)
    val lastReport: StateFlow<RecReport?> = _lastReport

    private var job: Job? = null
    private var loaded = false

    /** How often a running step looks at the radio, and the length of a step's minute (both shortened by the tests). */
    @Volatile internal var tickMs = 1_000L
    @Volatile internal var minuteMs = 60_000L

    /** Functions a step can run (the satellite step is [Function.WXSAT] with a satellite). */
    val STEP_FUNCTIONS: List<Function> = listOf(
        Function.RADIO, Function.ADSB, Function.PAGER, Function.ISM, Function.DAB, Function.AIS, Function.ACARS,
        Function.VDL2, Function.APRS, Function.SONDE, Function.DIGIVOICE, Function.TETRA, Function.TETRAPOL,
        Function.P25, Function.MPT1327, Function.FT8, Function.SSTV, Function.FAX, Function.RTTY, Function.PSK, Function.OLIVIA, Function.MFSK, Function.DOMINO, Function.MT63,
        Function.NAVTEX, Function.LORA, Function.DCF77,
        Function.WXSAT,
    )

    /** Functions whose result is one running text. */
    private val TEXT = setOf(Function.RTTY, Function.PSK, Function.OLIVIA, Function.MFSK, Function.DOMINO, Function.MT63, Function.NAVTEX)

    /** Functions whose frequency the step sets (the others listen on fixed channels). */
    fun tunable(fn: Function): Boolean = fn in TUNABLE
    private val TUNABLE = setOf(
        Function.RADIO, Function.PAGER, Function.ISM, Function.APRS, Function.SONDE, Function.DIGIVOICE, Function.TETRA,
        Function.TETRAPOL, Function.P25, Function.MPT1327, Function.FT8, Function.SSTV, Function.FAX, Function.RTTY,
        Function.PSK, Function.OLIVIA, Function.MFSK, Function.DOMINO, Function.MT63, Function.NAVTEX,
    )

    /** A usual start frequency for a new step of [fn]. */
    fun defaultFreq(fn: Function): Long? = runCatching { currentFreq(fn) }.getOrNull() ?: fallbackFreq(fn)

    /** The frequency the function was last used on. */
    private fun currentFreq(fn: Function): Long? = when (fn) {
        Function.RADIO -> Radio.analog.value.freq
        Function.PAGER -> Radio.pagerFreq.value
        Function.ISM -> Radio.ismFreq.value
        Function.APRS -> Radio.aprsFreq.value
        Function.SONDE -> Radio.sondeFreq.value
        Function.DIGIVOICE -> Radio.voiceFreq.value
        Function.TETRA -> Radio.tetraFreq.value
        Function.TETRAPOL -> Radio.tetrapolFreq.value
        Function.P25 -> Radio.p25Freq.value
        Function.MPT1327 -> Radio.mpt1327Freq.value
        Function.FT8 -> Radio.ft8Freq.value
        Function.SSTV -> Radio.sstvFreq.value
        Function.FAX -> Radio.faxFreq.value
        Function.RTTY -> Radio.rttySettings.value.freq
        Function.PSK -> Radio.pskSettings.value.freq
        Function.OLIVIA -> Radio.oliviaSettings.value.freq
        Function.MFSK -> Radio.mfskSettings.value.freq
        Function.DOMINO -> Radio.dominoSettings.value.freq
        Function.MT63 -> Radio.mt63Settings.value.freq
        Function.NAVTEX -> Radio.navtexFreq.value
        else -> null
    }?.takeIf { it > 0 }

    private fun fallbackFreq(fn: Function): Long? = when (fn) {
        Function.RADIO -> 100_000_000
        Function.PAGER -> 466_075_000
        Function.ISM -> 433_920_000
        Function.APRS -> 144_800_000
        Function.SONDE -> 403_500_000
        Function.DIGIVOICE -> 438_412_500
        Function.TETRA -> 390_000_000
        Function.TETRAPOL -> 380_000_000
        Function.P25 -> 851_000_000
        Function.MPT1327 -> 170_000_000
        Function.FT8 -> 144_174_000
        Function.SSTV -> 145_800_000
        Function.FAX -> 3_855_000
        Function.RTTY -> 147_300
        Function.PSK -> 14_071_000
        Function.OLIVIA -> 14_072_900
        Function.MFSK -> 14_081_000
        Function.DOMINO -> 14_073_500
        Function.MT63 -> 14_110_000
        Function.NAVTEX -> NavtexFreqs.INTERNATIONAL
        else -> null
    }

    /** Name of a step's function in lists and in the report. */
    fun label(fn: Function): String = when (fn) {
        Function.RADIO -> tr("Analog-Radio")
        Function.DAB -> "DAB+"
        Function.ISM -> tr("Sensoren")
        Function.ADSB -> "ADS-B"
        Function.PAGER -> tr("Pager")
        Function.SSTV -> "SSTV"
        Function.FAX -> tr("Fax")
        Function.RTTY -> "RTTY"
        Function.PSK -> "PSK31"
        Function.OLIVIA -> "Olivia"
        Function.HELL -> "Hellschreiber"
        Function.MFSK -> "MFSK"
        Function.DOMINO -> "DominoEX"
        Function.MT63 -> "MT63"
        Function.NAVTEX -> "NAVTEX"
        Function.DCF77 -> "DCF77"
        Function.WXSAT, Function.LRPT -> tr("Satellit")
        Function.AIS -> "AIS"
        Function.ACARS -> "ACARS"
        Function.APRS -> "APRS"
        Function.SATTLM -> tr("Sat-Telemetrie")
        Function.SONDE -> tr("Sonden")
        Function.VDL2 -> "VDL2"
        Function.DIGIVOICE -> tr("Digitale Sprache")
        Function.FT8 -> "FT8"
        Function.TETRA -> "TETRA"
        Function.TETRAPOL -> "Tetrapol"
        Function.P25 -> "P25"
        Function.MPT1327 -> "MPT1327"
        Function.HDLC4800 -> "HDLC 4800"
        Function.WMBUS -> "Wireless M-Bus"
        Function.IRIDIUM -> "Iridium"
        Function.LORA -> "LoRa"
        Function.DECT -> "DECT"
        Function.TV -> tr("Analog-TV")
        Function.DVBS -> "DVB-S/S2"
        Function.DVBT -> "DVB-T"
        Function.DVBT2 -> "DVB-T2"
        Function.IDLE -> "-"
    }

    fun stepLabel(s: RecStep): String {
        val sat = s.sat?.let { c -> SATELLITES.firstOrNull { it.catalog == c } }
        val what = if (sat != null) sat.name else fnLabel(s)
        val f = (sat?.freqHz ?: s.freq)?.let { " " + formatFreq(it) }.orEmpty()
        return what + f
    }

    /** The function's name, or the kind the step is planned for (DMR, FT4 …). */
    private fun fnLabel(s: RecStep): String = s.voiceLabel ?: s.ft8Mode?.label ?: label(s.fn)

    private fun reportDir(): File = File(Radio.filesDir, "autorec").apply { mkdirs() }

    /** Reads the programs and the reports and sets the alarms again (app start, after a reboot). */
    fun load() {
        if (!loaded) {
            loaded = true
            _plans.value = runCatching { plansFromJson(Radio.prefs.recPlans) }.getOrDefault(emptyList())
            if (_live.value == null) closeInterrupted()
            refreshReports()
            // fresh orbital elements move the planned passes by some seconds
            Radio.scope.launch(Dispatchers.Default) { Radio.satellites.tles.drop(1).collect { shiftPasses() } }
        }
        rearm()
    }

    /** Sets the alarm of every armed program; a passed start moves on (repeat) or disarms. */
    fun rearm() {
        val now = System.currentTimeMillis()
        val list = _plans.value.map { p ->
            if (!p.armed) p
            else if (p.nextAt > now - 60_000) p
            else (plannedNext(p, now) ?: p.copy(armed = false, nextAt = 0))
        }
        save(list)
        list.filter { it.armed && it.nextAt > 0 }.forEach { runCatching { alarm.set(it) } }
    }

    private fun save(list: List<RecPlan>) {
        _plans.value = list
        Radio.prefs.recPlans = plansToJson(list)
    }

    /**
     * Adds or replaces a program; an armed one is planned again. One that cannot be planned (no
     * location, no pass, the time has passed) is kept all the same, not planned, and the reason
     * is returned.
     */
    fun savePlan(p: RecPlan): String? {
        val planned = if (p.armed) plannedNext(p, System.currentTimeMillis()) else null
        val plan = planned ?: p.copy(armed = false, nextAt = 0, passEnd = 0)
        if (!plan.armed) runCatching { alarm.cancel(p.id) }
        val list = _plans.value.filter { it.id != plan.id } + plan
        save(list.sortedBy { it.id })
        if (plan.armed) { runCatching { alarm.set(plan) }; refreshOrbits(plan) }
        return if (p.armed && planned == null) armError(p) else null
    }

    /**
     * A program for one [pass] of [sat]: [link] received with [decoder] from the pass's rise to
     * its set (the alarm starts it also with the app closed). Returns the text for the user.
     */
    fun planPass(sat: SatInfo, link: app.pocketspectra.sat.SatLink, decoder: app.pocketspectra.sat.SatDecoder, pass: Pass): String {
        if (pass.aos - 60_000 <= System.currentTimeMillis()) return tr("Der Überflug hat schon begonnen: „Jetzt empfangen“ startet ihn.")
        val step = RecStep(Radio.satFunction(decoder), link.freqHz, minutes = ((pass.los - pass.aos) / 60_000 + 2).toInt().coerceIn(1, 24 * 60), sat = sat.catalog, mode = decoder.name)
        val p = RecPlan(
            System.currentTimeMillis(), "${sat.name} · ${decoder.label}", listOf(step), start = RecStart.PASS, sat = sat.catalog,
            minElevation = pass.maxElevation.toInt().coerceAtLeast(0), armed = true, nextAt = pass.aos - 60_000, passEnd = pass.los,
        )
        save((_plans.value + p).sortedBy { it.id })
        runCatching { alarm.set(p) }
        refreshOrbits(p)
        return tr("Geplant: {0}, Start {1} (Auto-Recorder)", p.name, java.text.SimpleDateFormat("EEE HH:mm", app.pocketspectra.i18n.I18n.locale).format(java.util.Date(pass.aos)))
    }

    /**
     * Takes over the programs of a file ([AutoRecorderFile]): one with the name of an existing
     * program replaces it, the others are added. Returns why some could not be planned.
     */
    fun importPlans(incoming: List<RecPlan>): List<String> {
        val free = _plans.value.toMutableList()
        var id = maxOf(System.currentTimeMillis(), (free.maxOfOrNull { it.id } ?: 0L) + 1)
        return incoming.mapNotNull { p ->
            val old = free.firstOrNull { it.name == p.name }?.also { free.remove(it) }
            savePlan(p.copy(id = old?.id ?: id++))?.let { "${p.name}: $it" }
        }
    }

    fun deletePlan(id: Long) {
        alarm.cancel(id)
        save(_plans.value.filter { it.id != id })
    }

    /** Arms or disarms a planned program; returns an error text when it cannot be planned. */
    fun arm(id: Long, on: Boolean): String? {
        val p = _plans.value.firstOrNull { it.id == id } ?: return null
        return savePlan(p.copy(armed = on))
    }

    private fun armError(p: RecPlan): String = when {
        p.start == RecStart.PASS && Radio.lastLocation() == null -> tr("Für Überflüge braucht es den Standort (im Satelliten-Bildschirm).")
        p.start == RecStart.PASS -> tr("Kein passender Überflug in den nächsten 3 Tagen.")
        p.start == RecStart.TIME -> tr("Die Startzeit ist vorbei.")
        else -> tr("Ein Programm „Von Hand“ startet mit der Starttaste.")
    }

    /** The next start of [p] after [now] (with the pass end for a pass), or null. */
    internal fun plannedNext(p: RecPlan, now: Long): RecPlan? = when (p.start) {
        RecStart.NOW -> null
        RecStart.TIME -> {
            val t = if (p.repeat) nextDaily(p.at, now) else p.at
            if (t <= now) null else p.copy(armed = true, nextAt = t, passEnd = 0)
        }
        RecStart.PASS -> nextPass(p, now)?.let { pass -> p.copy(armed = true, nextAt = pass.aos - 60_000, passEnd = pass.los) }
    }

    /**
     * The first start after [now] at the clock time of [at]: whole calendar days later, not
     * multiples of 24 hours, so 06:00 stays 06:00 across a change of summer time.
     */
    internal fun nextDaily(at: Long, now: Long): Long {
        if (at > now) return at
        var days = ((now - at) / 86_400_000L - 1).coerceAtLeast(0).toInt()
        while (true) {
            val t = Calendar.getInstance().apply { timeInMillis = at; add(Calendar.DAY_OF_MONTH, days) }.timeInMillis
            if (t > now) return t
            days++
        }
    }

    /** Next pass of the program's satellite with at least its minimum elevation (3 days ahead). */
    fun nextPass(p: RecPlan, now: Long = System.currentTimeMillis()): Pass? {
        val cat = p.sat ?: return null
        val tle = Radio.satellites.tles.value[cat] ?: return null
        val (lat, lon) = Radio.lastLocation() ?: return null
        return runCatching {
            findPasses(tle, Observer(lat, lon), now, 72, 0.0)
                .firstOrNull { it.maxElevation >= p.minElevation && it.aos - 60_000 > now }
        }.getOrNull()
    }

    /**
     * A program with a satellite gets fresh orbital elements when it is planned and when it starts,
     * if there is internet and the stored ones are older than 12 hours: a program that follows
     * every pass for weeks would otherwise reckon with ever older ones. Offline nothing changes.
     */
    private fun refreshOrbits(p: RecPlan) {
        if (p.start == RecStart.PASS || p.steps.any { it.sat != null }) Radio.satellites.syncIfNeeded()
    }

    /** Moves the planned passes to their times by the present elements. */
    internal suspend fun shiftPasses(now: Long = System.currentTimeMillis()) {
        val (lat, lon) = Radio.lastLocation() ?: return
        for (p in _plans.value) {
            if (!p.armed || p.start != RecStart.PASS || p.nextAt - now < SHIFT_MIN_MS) continue
            val tle = Radio.satellites.tles.value[p.sat ?: continue] ?: continue
            val passes = runCatching { findPasses(tle, Observer(lat, lon), p.nextAt - 3_600_000, 4, 0.0) }.getOrNull() ?: continue
            val moved = movedTo(p, passes) ?: continue
            if (moved.nextAt - now < WARN_BEFORE_MS || kotlin.math.abs(moved.nextAt - p.nextAt) < 1_000 && kotlin.math.abs(moved.passEnd - p.passEnd) < 1_000) continue
            withContext(Dispatchers.Main) {
                // unless it was changed, skipped or started meanwhile
                if (_plans.value.none { it === p }) return@withContext
                save(_plans.value.map { if (it === p) moved else it })
                runCatching { alarm.set(moved) }
                AppLog.i("Auto-Recorder: ${p.name} nach neuen Bahndaten um ${(moved.nextAt - p.nextAt) / 1000} s verschoben")
            }
        }
    }

    /** [p] planned for the one of [passes] that is the pass it was planned for (they overlap), or null. */
    internal fun movedTo(p: RecPlan, passes: List<Pass>): RecPlan? =
        passes.firstOrNull { it.aos < p.passEnd && it.los > p.nextAt + 60_000 }?.let { p.copy(nextAt = it.aos - 60_000, passEnd = it.los) }

    /** Called by the alarm: starts the program (unless another one runs) and plans its next start. */
    fun fire(id: Long) {
        val p = _plans.value.firstOrNull { it.id == id } ?: return
        if (!p.armed) return
        val skip = skipped?.let { it.first == id && it.second == p.nextAt } == true
        skipped = null
        dismissUpcoming()
        val next = if (p.repeat) plannedNext(p, maxOf(System.currentTimeMillis(), p.passEnd) + 60_000) else null
        save(_plans.value.map { if (it.id == id) next ?: it.copy(armed = false, nextAt = 0) else it })
        next?.let { runCatching { alarm.set(it) } }
        if (skip) {
            AppLog.i("Auto-Recorder: ${p.name} übersprungen")
            return
        }
        if (_live.value != null) {
            AppLog.w("Auto-Recorder: ${p.name} nicht gestartet, es läuft schon ein Programm")
            return
        }
        AppLog.i("Auto-Recorder: geplanter Start ${p.name}")
        start(p, p.passEnd.takeIf { p.start == RecStart.PASS && it > System.currentTimeMillis() })
    }

    /** Starts [p] now. [passEnd]: satellite steps of the program's satellite end with the pass. */
    fun start(p: RecPlan, passEnd: Long? = null) {
        if (job?.isActive == true || p.steps.isEmpty()) return
        // what a run that was killed left behind
        closeInterrupted()
        reportDir().listFiles { f -> f.name.endsWith(PART) || f.name.endsWith(".tmp") }?.forEach { it.delete() }
        val t0 = System.currentTimeMillis()
        _live.value = RecLive(p, 1, 0, t0, t0, 0)
        refreshOrbits(p)
        job = Radio.scope.launch(Dispatchers.Default) { run(p, passEnd, t0) }
    }

    /** Stops the running program; the report of what came so far is still written. */
    fun stop() { job?.cancel() }

    /** The function the running step started (IDLE: none). */
    @Volatile private var stepFn = Function.IDLE

    private suspend fun run(p: RecPlan, passEnd: Long?, t0: Long) {
        val results = mutableListOf<StepResult>()
        val file = reportFile(p, t0)
        val parts = File(file.path + PART)
        var written = 0
        var ending = tr("Programm beendet")
        var taken = false
        // each step goes to the disk as it ends and the report is written anew: a process that
        // is killed has lost nothing but the running step, and an endless program stays small
        fun flush(state: String, done: Boolean) {
            while (written < results.size) {
                // a write that failed half way is cut off again: the next flush writes the step once
                val before = parts.length()
                try {
                    parts.appendText(stepHtml(written, results[written]))
                } catch (e: Exception) {
                    runCatching { RandomAccessFile(parts, "rw").use { it.setLength(before) } }
                    throw e
                }
                results[written++].release()
            }
            writeReport(p, t0, System.currentTimeMillis(), results, state, file, parts, done)
        }
        stepFn = Function.IDLE
        try {
            var round = 1
            while (p.rounds == 0 || round <= p.rounds) {
                for ((i, s) in p.steps.withIndex()) {
                    val r = StepResult(s, round, System.currentTimeMillis())
                    results += r
                    val ok = runStep(p, round, i, s, r, passEnd)
                    if (!ok) { taken = true; ending = tr("Abgebrochen: eine andere Funktion wurde von Hand gestartet"); return }
                    runCatching { flush(tr("Läuft: {0}", p.name), false) }
                        .onFailure { AppLog.e("Auto-Recorder: Bericht nicht geschrieben: $it") }
                }
                round++
            }
        } catch (e: CancellationException) {
            ending = tr("Von Hand gestoppt")
            throw e
        } catch (e: Exception) {
            AppLog.e("Auto-Recorder: $e")
            ending = tr("Fehler: {0}", e.toString())
        } finally {
            withContext(NonCancellable) {
                // what the user started by hand meanwhile is not the recorder's to stop
                runCatching { withContext(Dispatchers.Main) { if (!taken && ownsRadio(stepFn)) Radio.stop() } }
                runCatching { flush(ending, true) }
                    .onFailure { AppLog.e("Auto-Recorder: Bericht nicht geschrieben: $it") }
                parts.delete()
                _live.value = null
                // the service the program kept between its steps
                runCatching { withContext(Dispatchers.Main) { Radio.programEnded() } }
            }
        }
    }

    /** Whether the radio runs the step's function [want], or nothing (a start that waits for the stick is the recorder's too). */
    private fun ownsRadio(want: Function): Boolean = Radio.function.value.let { it == want || it == Function.IDLE }

    /** Runs one step; false when the user took the stick for something else. */
    private suspend fun runStep(p: RecPlan, round: Int, index: Int, s: RecStep, r: StepResult, passEnd: Long?): Boolean {
        val sat = s.sat?.let { c -> SATELLITES.firstOrNull { it.catalog == c } }
        val now = System.currentTimeMillis()
        val end = if (sat != null && passEnd != null && p.sat == sat.catalog) maxOf(passEnd + 30_000, now + 60_000)
        else now + s.minutes.coerceAtLeast(1) * minuteMs
        _live.value = RecLive(p, round, index, now, end, 0)
        val want = withContext(Dispatchers.Main) { startStep(s, sat, end).also { stepFn = it } }
        r.freq = s.freq ?: sat?.freqHz
        val col = Collector(want, r.start)
        var started = false
        var away = 0
        var lost = false
        while (System.currentTimeMillis() < end) {
            delay(tickMs)
            val fn = Radio.function.value
            val dev = Radio.device.value
            if (fn == want) { started = true; away = 0 }
            else if (started) {
                // without the stick nobody took it: the radio stops the function while it connects
                // again (a loose plug) and resumes it; a stick that stays away costs this step only
                if (dev !is DeviceState.Connected) away = 0
                // the satellite reception ends by itself at the pass end, the DAB+ search when it is through
                else if (fn == Function.IDLE && want in setOf(Function.WXSAT, Function.LRPT)) break
                else if (fn == Function.IDLE && want == Function.DAB && Radio.dab.value.let { !it.scanning && it.scanProgress >= 1f }) break
                else if (++away >= 5) { r.note(tr("Von Hand unterbrochen")); r.end = System.currentTimeMillis(); col.finish(r); return false }
            }
            when (dev) {
                is DeviceState.Error -> r.note(tr("Stick-Fehler: {0}", dev.message))
                DeviceState.NoDevice -> r.note(tr("Stick nicht verbunden"))
                is DeviceState.Reconnecting -> if (!lost) { lost = true; r.note(dev.reason) }
                else -> {}
            }
            if (started) {
                runCatching { Radio.pollInputLevel() }
                r.sample(Radio.snr.value, Radio.inputLevel.value)
                col.poll(r)
            }
            _live.update { it?.copy(results = r.items.size, started = started) }
        }
        if (!started) r.note(tr("Die Funktion ist nicht gestartet (Stick?)"))
        // satellite pictures are made after the reception: stop and wait for them
        if (want in setOf(Function.WXSAT, Function.LRPT) && started) {
            withContext(Dispatchers.Main) { if (ownsRadio(want)) Radio.stop() }
            val until = System.currentTimeMillis() + 180_000
            while (System.currentTimeMillis() < until && r.items.isEmpty()) { delay(2_000); col.poll(r) }
        }
        // a picture cut off by the end of the step (the satellite has set) is saved when the decoder stops
        if (want == Function.SSTV && started) {
            withContext(Dispatchers.Main) { if (ownsRadio(want)) Radio.stop() }
            Radio.sstv.awaitSaved()
            col.poll(r)
        }
        r.end = System.currentTimeMillis()
        col.finish(r)
        return true
    }

    /** Starts the step's function; returns the function that then runs. */
    private fun startStep(s: RecStep, sat: SatInfo?, end: Long): Function {
        val f = s.freq
        if (sat != null) {
            // the step's downlink and decoder (programs from before 1.20: the satellite's main one)
            val link = sat.links.firstOrNull { it.freqHz == s.freq } ?: sat.main
            val dec = app.pocketspectra.sat.SatDecoder.byName(s.mode) ?: Radio.satDecoder(sat, link)
            return Radio.startSatellite(sat, link, dec, end)
        }
        when (s.fn) {
            Function.RADIO -> {
                s.demod?.let { Radio.setDemod(it) }
                if (f != null) Radio.tuneOrStart(f) else Radio.startRadio()
            }
            Function.DAB -> Radio.dabScan()
            Function.ISM -> { f?.let { Radio.setIsmFreq(it) }; Radio.startIsm() }
            Function.ADSB -> Radio.startAdsb()
            Function.PAGER -> { f?.let { Radio.setPagerFreq(it) }; Radio.startPager() }
            Function.APRS -> { f?.let { Radio.setAprsFreq(it) }; Radio.startAprs() }
            Function.SONDE -> { f?.let { Radio.setSondeFreq(it) }; Radio.startSonde() }
            Function.VDL2 -> Radio.startVdl2()
            Function.TETRA -> { f?.let { Radio.setTetraFreq(it) }; Radio.startTetra() }
            Function.TETRAPOL -> { f?.let { Radio.setTetrapolFreq(it) }; Radio.startTetrapol() }
            Function.P25 -> { f?.let { Radio.setP25Freq(it) }; Radio.startP25() }
            Function.MPT1327 -> { f?.let { Radio.setMpt1327Freq(it) }; Radio.startMpt1327() }
            Function.DIGIVOICE -> {
                if (s.voiceChoice != null) s.mode?.let { Radio.setVoiceSetting(it) }
                f?.let { Radio.setVoiceFreq(it) }
                Radio.startDigitalVoice()
            }
            Function.AIS -> Radio.startAis()
            Function.ACARS -> Radio.startAcars()
            Function.FT8 -> {
                val mode = s.ft8Mode ?: Radio.ft8Mode.value
                if (f != null || mode != Radio.ft8Mode.value) Radio.setFt8(f ?: Radio.ft8Freq.value, mode)
                Radio.startFt8()
            }
            Function.SSTV -> {
                val demod = s.demod ?: Radio.sstvDemod.value
                if (f != null || demod != Radio.sstvDemod.value) Radio.setSstv(f ?: Radio.sstvFreq.value, demod)
                Radio.startSstv()
            }
            Function.FAX -> { f?.let { Radio.setFax(it) }; Radio.startFax() }
            Function.RTTY -> { f?.let { Radio.setRtty(Radio.rttySettings.value.copy(freq = it)) }; Radio.startRtty() }
            Function.PSK -> { f?.let { Radio.setPsk(Radio.pskSettings.value.copy(freq = it)) }; Radio.startPsk() }
            Function.OLIVIA -> { f?.let { Radio.setOlivia(Radio.oliviaSettings.value.copy(freq = it)) }; Radio.startOlivia() }
            Function.MFSK -> { f?.let { Radio.setMfsk(Radio.mfskSettings.value.copy(freq = it)) }; Radio.startMfsk() }
            Function.DOMINO -> { f?.let { Radio.setDomino(Radio.dominoSettings.value.copy(freq = it)) }; Radio.startDomino() }
            Function.MT63 -> { f?.let { Radio.setMt63(Radio.mt63Settings.value.copy(freq = it)) }; Radio.startMt63() }
            Function.NAVTEX -> { f?.let { Radio.setNavtex(it) }; Radio.startNavtex() }
            Function.LORA -> Radio.startLora()
            Function.DCF77 -> Radio.startDcf77()
            Function.WXSAT, Function.LRPT, Function.SATTLM, Function.HDLC4800, Function.WMBUS, Function.IRIDIUM, Function.DECT, Function.HELL, Function.TV, Function.DVBS, Function.DVBT, Function.DVBT2, Function.IDLE -> {}
        }
        return s.fn
    }

    // ------------------------------------------------------------------ collecting

    /** Takes what a function's result lists hold that is new since the step started. */
    private class Collector(val fn: Function, val since: Long) {
        private var textLen = -1
        private var lastRds = ""
        private val dcfSeen = HashSet<Long>()

        /** a list item: its key (a changed entity replaces its line), time (null: unknown) and text */
        private class Src(val flow: StateFlow<List<*>>, val key: (Any) -> String, val time: (Any) -> Long?, val text: (Any) -> String, val image: (Any) -> File? = { null })

        private fun sources(): List<Src> = when (fn) {
            Function.ADSB -> listOf(Src(Radio.adsb.aircraft, { (it as Aircraft).hex }, { a -> (a as Aircraft).let { if (it.seenSec < 30) System.currentTimeMillis() else null } }, { describe(it) }))
            Function.PAGER -> listOf(Src(Radio.pager.messages, { it.toString() }, { (it as PagerMessage).time }, { describe(it) }))
            Function.ISM -> listOf(Src(Radio.rtl433.devices, { (it as IsmDevice).key }, { (it as IsmDevice).lastSeen }, { describe(it) }))
            Function.APRS -> listOf(Src(Radio.aprs.frames, { (it as Ax25Frame).let { f -> "${f.id}/${f.time}" } }, { (it as Ax25Frame).time }, { describe(it) }))
            Function.SATTLM -> listOf(Src(Radio.satTlm.frames, { (it as SatTlmFrame).let { f -> "${f.id}/${f.time}" } }, { (it as SatTlmFrame).time }, { describe(it) }))
            Function.LORA -> listOf(
                Src(Radio.lora.packets, { (it as MeshPacket).let { p -> "${p.id}/${p.time}" } }, { (it as MeshPacket).time }, { describe(it) }),
                Src(Radio.lora.nodes, { (it as MeshNode).let { n -> "${n.net}/${n.key}" } }, { (it as MeshNode).lastSeen }, { describe(it) }),
            )
            Function.SONDE -> listOf(Src(Radio.sonde.sondes, { (it as Sonde).let { s -> s.type + s.serial } }, { (it as Sonde).lastSeen }, { describe(it) }))
            Function.VDL2 -> listOf(Src(Radio.vdl2.messages, { it.toString() }, { (it as Vdl2Message).time }, { describe(it) }))
            Function.ACARS -> listOf(Src(Radio.acars.messages, { it.toString() }, { (it as AcarsMessage).time }, { describe(it) }))
            Function.AIS -> listOf(Src(Radio.ais.ships, { (it as Ship).mmsi.toString() }, { (it as Ship).lastSeen }, { describe(it) }))
            Function.TETRA -> listOf(Src(Radio.tetra.seen, { (it as TetraSeen).let { t -> "${t.mcc}/${t.mnc}/${t.colour}/${t.tunedHz}" } }, { (it as TetraSeen).last }, { describe(it) }))
            Function.TETRAPOL -> listOf(Src(Radio.tetrapol.seen, { (it as TetrapolSeen).let { t -> "${t.countryCode}/${t.network}/${t.bsId}/${t.tunedHz}" } }, { (it as TetrapolSeen).last }, { describe(it) }))
            Function.P25 -> listOf(Src(Radio.p25.seen, { (it as P25Seen).let { t -> "${t.nac}/${t.tunedHz}" } }, { (it as P25Seen).last }, { describe(it) }))
            Function.DIGIVOICE -> listOf(Src(Radio.voice.calls, { (it as VoiceCall).let { c -> "${c.mode}/${c.start}/${c.slot}/${c.freq}" } }, { (it as VoiceCall).start }, { describe(it) }))
            Function.FT8 -> listOf(Src(Radio.ft8.messages, { (it as Ft8Message).id }, { (it as Ft8Message).time }, { describe(it) }))
            Function.SSTV -> listOf(Src(Radio.sstv.images, { (it as SstvImage).file.path }, { (it as SstvImage).time }, { (it as SstvImage).let { i -> "SSTV " + i.mode + (if (i.freqHz > 0) " · " + app.pocketspectra.data.formatFreq(i.freqHz) else "") } }, { (it as SstvImage).file }))
            Function.FAX -> listOf(Src(Radio.fax.images, { (it as SstvImage).file.path }, { (it as SstvImage).time }, { tr("Fax") + " " + (it as SstvImage).mode }, { (it as SstvImage).file }))
            Function.MFSK -> listOf(Src(Radio.mfsk.images, { (it as SstvImage).file.path }, { (it as SstvImage).time }, { (it as SstvImage).mode }, { (it as SstvImage).file }))
            Function.WXSAT, Function.LRPT -> listOf(Src(Radio.apt.images, { (it as WxImage).file.path }, { (it as WxImage).time }, { (it as WxImage).title }, { (it as WxImage).file }))
            else -> emptyList()
        }

        fun poll(r: StepResult) {
            val now = System.currentTimeMillis()
            for (s in sources()) {
                for (item in s.flow.value) {
                    if (item == null) continue
                    val t = runCatching { s.time(item) }.getOrNull() ?: continue
                    if (t < since - 2_000) continue
                    val k = s.key(item)
                    val text = runCatching { s.text(item) }.getOrDefault(item.toString())
                    val old = r.items[k]
                    if (old == null) r.items[k] = RecItem(minOf(t, now), text, s.image(item))
                    else { old.text = text; old.image = s.image(item) ?: old.image }
                }
            }
            when (fn) {
                Function.RADIO -> {
                    val d = Radio.rds.value
                    if (d.synced && (d.ps.isNotBlank() || d.rt.isNotBlank())) {
                        val pi = if (d.pi >= 0) "PI %04X".format(d.pi) else ""
                        val line = listOf(pi, d.ps.trim(), d.rt.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
                        // each text once (a scrolling PS repeats itself), with the time it was first heard
                        if (line != lastRds) { lastRds = line; r.items.getOrPut("rds:$line") { RecItem(now, "RDS $line") } }
                    }
                }
                in TEXT -> {
                    val t = (when (fn) { Function.PSK -> Radio.psk; Function.OLIVIA -> Radio.olivia; Function.MFSK -> Radio.mfsk; Function.DOMINO -> Radio.domino; Function.MT63 -> Radio.mt63; Function.NAVTEX -> Radio.navtex; else -> Radio.rtty }).text.value
                    if (textLen < 0) textLen = t.length
                    else if (t.length != textLen) {
                        val add = if (t.length > textLen) t.substring(textLen) else t
                        textLen = t.length
                        val cur = r.items["text"]
                        if (cur == null) r.items["text"] = RecItem(now, add) else cur.text = (cur.text + add).takeLast(200_000)
                    }
                }
                Function.DCF77 -> {
                    val st = Radio.dcf77.state.value
                    val u = st.utcMs
                    if (u != null && st.sinceConfirmed == 0L) {
                        val minute = (u + (now - st.wallMs)) / 60_000
                        if (dcfSeen.add(minute)) {
                            val diff = st.phoneDiffMs?.let { tr(", Handy weicht {0} ms ab", it) }.orEmpty()
                            r.items["dcf$minute"] = RecItem(now, tr("Zeit empfangen: {0} UTC", utcText(minute * 60_000)) + diff)
                        }
                    }
                }
                else -> {}
            }
        }

        /** Final state of functions that report a status rather than a list. */
        fun finish(r: StepResult) {
            poll(r)
            r.summary = when (fn) {
                Function.DAB -> {
                    val d = Radio.dab.value
                    d.stations.forEach { st -> r.items["dab${st.sid}"] = RecItem(r.end, "${st.label.trim()} (${st.ensemble.trim()}, ${st.channel}${if (st.bitrate > 0) ", ${st.bitrate} kbit/s" else ""})") }
                    if (d.scanning) tr("Suchlauf nicht fertig geworden") else ""
                }
                Function.MPT1327 -> Radio.mpt1327.stats.value.let {
                    tr("Steuerkanal: {0}, System {1}, Codewörter gut {2}, schlecht {3}", if (it.locked) tr("ja") else tr("nein"), it.sys?.toString() ?: "-", it.good, it.bad)
                }
                Function.DCF77 -> Radio.dcf77.state.value.let { if (it.carrier) "" else tr("Kein Träger gefunden") }
                Function.LRPT -> Radio.lrpt.status.value.let { if (it.message.isNotBlank()) it.message else "" }
                else -> ""
            }
        }
    }

    private fun utcText(ms: Long): String = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date(ms))

    private fun f1(v: Double?) = v?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "-"

    /** One readable line per result. */
    internal fun describe(item: Any): String = when (item) {
        is PagerMessage -> listOf(item.protocol, item.address + (item.function?.let { "/$it" } ?: ""), item.type).joinToString(" ") + ": " + item.text
        is Aircraft -> {
            val info = runCatching { Radio.aircraftDb.infos.value[item.hex] }.getOrNull()
                ?.let { i -> listOfNotNull(i.registration, i.type).joinToString(" ").ifBlank { null } }
            listOfNotNull(
                item.hex.uppercase(), item.callsign?.trim()?.takeIf { it.isNotEmpty() }, info,
                item.altitudeFt?.let { "$it ft" }, item.speedKt?.let { "${it.toInt()} kt" },
                item.squawk?.let { "Squawk $it" }, item.distanceKm?.let { "${f1(it)} km" }, "${item.messages} msg",
            ).joinToString(" · ")
        }
        is MeshPacket -> listOfNotNull(
            item.net.label, item.channel, (item.fromName ?: item.from)?.let { f -> f + (item.to?.let { " → " + (item.toName ?: it) } ?: "") },
            item.kind.name.lowercase(), item.text, "${f1(item.snrDb.toDouble())} dB",
        ).joinToString(" · ")
        is MeshNode -> listOfNotNull(
            item.net.label, item.title, item.role, item.lat?.let { "%.5f, %.5f".format(java.util.Locale.ROOT, it, item.lon) }, "${item.packets} Pakete",
        ).joinToString(" · ")
        is Ax25Frame -> item.tnc2() ?: "${item.source}>${item.dest}: ${item.text}"
        is Sonde -> listOfNotNull(item.type, item.serial.ifEmpty { null }, item.altM?.let { "${it.toInt()} m" },
            if (item.lat != null && item.lon != null) String.format(Locale.ROOT, "%.4f, %.4f", item.lat, item.lon) else null,
            item.climb?.let { "${f1(it)} m/s" }, item.distanceKm?.let { "${f1(it)} km" }, app.pocketspectra.data.countOf(item.frames, tr("Rahmen||Einzahl"), tr("Rahmen"))).joinToString(" · ")
        is Vdl2Message -> listOf("${item.src} → ${item.dst}", item.registration, item.flight, item.label).filter { it.isNotBlank() }.joinToString(" · ") +
            (if (item.text.isNotBlank()) ": " + item.text else "")
        is AcarsMessage -> listOfNotNull(item.registration.ifBlank { null }, item.flight?.ifBlank { null }, item.label.ifBlank { null }).joinToString(" · ") +
            (if (item.text.isNotBlank()) ": " + item.text else "")
        is Ship -> listOfNotNull(item.mmsi.toString(), item.name?.ifBlank { null }, item.callsign?.ifBlank { null }, item.destination?.ifBlank { null }?.let { "→ $it" },
            item.sogKn?.let { "${f1(it)} kn" }, item.distanceKm?.let { "${f1(it)} km" }).joinToString(" · ")
        is IsmDevice -> listOfNotNull(item.model, item.id?.let { "ID $it" }, item.channel?.let { "Ch $it" }).joinToString(" ") + ": " +
            item.fields.entries.joinToString(", ") { "${it.key}=${it.value}" } + " (${item.count}×)"
        is TetraSeen -> "MCC ${item.mcc} MNC ${item.mnc} LA ${item.la} " + tr("Farbe") + " ${item.colour} · " + formatFreq(item.dlHz) + if (item.encrypted) " · " + tr("verschlüsselt") else ""
        is TetrapolSeen -> tr("Land {0} Netz {1} BS {2}", item.countryCode, item.network, item.bsId) + (item.la?.let { " LA $it" } ?: "") + " · " + formatFreq(item.tunedHz)
        is P25Seen -> "NAC %03X".format(item.nac) + listOfNotNull(item.wacn?.let { " WACN %05X".format(it) }, item.sysid?.let { " SYS %03X".format(it) }, item.site?.let { " Site $it" }).joinToString("") + " · " + formatFreq(item.tunedHz)
        is VoiceCall -> listOf(item.mode.name, if (item.slot > 0) "TS${item.slot}" else "", item.source.ifEmpty { "?" } + " → " + (if (item.group) "TG " else "") + item.target.ifEmpty { "?" },
            item.alias, item.text, item.info, if (item.encrypted) tr("verschlüsselt") else "",
            if (item.end > item.start) "${(item.end - item.start) / 1000} s" else "").filter { it.isNotBlank() }.joinToString(" · ")
        is Ft8Message -> "${item.snr} dB · ${item.freq} Hz · ${item.text}" + (item.distanceKm?.let { " · ${it.toInt()} km" } ?: "")
        else -> item.toString()
    }

    // ------------------------------------------------------------------ report

    fun refreshReports() {
        _reports.value = (reportDir().listFiles { f -> f.name.endsWith(".html") } ?: emptyArray())
            .map { RecReport(it, titleOf(it), it.lastModified()) }.sortedByDescending { it.time }
    }

    private fun titleOf(f: File): String = runCatching {
        f.bufferedReader().use { r -> generateSequence { r.readLine() }.take(20).firstNotNullOfOrNull { Regex("<title>(.*)</title>").find(it)?.groupValues?.get(1) } }
            ?.let { unescape(it) }
    }.getOrNull() ?: f.nameWithoutExtension

    fun deleteReport(r: RecReport) { r.file.delete(); refreshReports(); if (_lastReport.value?.file == r.file) _lastReport.value = null }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

    private fun timeText(ms: Long, pattern: String = "dd.MM.yyyy HH:mm:ss") = SimpleDateFormat(pattern, Locale.ROOT).format(Date(ms))

    private fun duration(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    /** Ending of the file that collects the steps of a running program. */
    private const val PART = ".part"

    private fun reportFile(p: RecPlan, t0: Long): File {
        val safe = p.name.replace(Regex("[^A-Za-z0-9äöüÄÖÜ_-]+"), "_").take(40)
        return File(reportDir(), "${timeText(t0, "yyyyMMdd-HHmmss")}_$safe.html")
    }

    /**
     * Writes the HTML report (pictures embedded, so the one file can be shared or printed) to
     * [f]: the head with the overview of [results], then the steps as [parts] holds them.
     * [done]: the program has ended (before that the report says that it still runs).
     */
    internal fun writeReport(p: RecPlan, t0: Long, t1: Long, results: List<StepResult>, ending: String, f: File, parts: File, done: Boolean): File {
        val fresh = !f.exists()
        val tmp = File(f.path + ".tmp")
        tmp.bufferedWriter().use { w ->
            w.write(reportHead(p, t0, t1, results, ending, sourceText(), running = !done))
            if (parts.isFile) parts.bufferedReader().use { it.copyTo(w) }
            w.write(REPORT_END)
        }
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        if (fresh || done) refreshReports()
        if (done) {
            AppLog.i("Auto-Recorder: Bericht ${f.name}, ${results.sumOf { it.count }} Resultate")
            _lastReport.value = RecReport(f, reportTitle(p, t0), f.lastModified())
        }
        return f
    }

    private const val REPORT_END = "</body></html>"

    /** Around the ending of a report whose program still runs (in the head's line, see [closeInterrupted]). */
    private const val RUNNING = "<!--running-->"
    private const val RUNNING_END = "<!--/running-->"

    /**
     * A report that still says "Läuft" while no program runs is from a run that was killed (the
     * process ended by Android or by hand): its ending says so instead. Its time is kept, so the
     * list keeps its order.
     */
    internal fun closeInterrupted() {
        reportDir().listFiles { f -> f.name.endsWith(".html") }?.forEach { f ->
            runCatching {
                val head = f.bufferedReader().use { it.readLine() } ?: return@runCatching
                if (RUNNING !in head) return@runCatching
                val time = f.lastModified()
                val fixed = head.replace(Regex(Regex.escape(RUNNING) + ".*?" + Regex.escape(RUNNING_END))) { esc(tr("Unterbrochen: die App wurde beendet")) }
                val tmp = File(f.path + ".tmp")
                f.bufferedReader().use { r ->
                    r.readLine()
                    tmp.bufferedWriter().use { w -> w.write(fixed); w.write("\n"); r.copyTo(w) }
                }
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                f.setLastModified(time)
                AppLog.i("Auto-Recorder: Bericht ${f.name} als unterbrochen markiert")
            }.onFailure { AppLog.w("Auto-Recorder: Bericht ${f.name} nicht markiert: $it") }
        }
    }

    private fun reportTitle(p: RecPlan, t0: Long) = tr("Auto-Recorder: {0}, {1}", p.name, timeText(t0, "dd.MM.yyyy HH:mm"))

    /** The report as one HTML page (pictures embedded). */
    internal fun reportHtml(p: RecPlan, t0: Long, t1: Long, results: List<StepResult>, ending: String, source: String): String =
        reportHead(p, t0, t1, results, ending, source) + results.mapIndexed { i, r -> stepHtml(i, r) }.joinToString("") + REPORT_END

    /** Title, times, ending and the overview table. The title stays in the first line ([titleOf] reads it). */
    private fun reportHead(p: RecPlan, t0: Long, t1: Long, results: List<StepResult>, ending: String, source: String, running: Boolean = false): String {
        val title = reportTitle(p, t0)
        val total = results.sumOf { it.count }
        val h = StringBuilder()
        h.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        h.append("<title>").append(esc(title)).append("</title><style>")
        h.append("body{font-family:sans-serif;margin:16px;color:#111;background:#fff}h1{font-size:20px}h2{font-size:16px;margin-top:24px;border-bottom:1px solid #ccc}")
        h.append("table{border-collapse:collapse;width:100%;font-size:13px}td,th{border:1px solid #ddd;padding:4px 6px;text-align:left;vertical-align:top}th{background:#f2f2f2}")
        h.append(".dim{color:#666;font-size:12px}.note{color:#a40}pre{white-space:pre-wrap;font-size:12px}img{max-width:100%;margin:6px 0}td.t{white-space:nowrap}")
        h.append("</style></head><body>")
        h.append("<h1>").append(esc(title)).append("</h1>")
        h.append("<p class=\"dim\">").append(esc(tr("Start {0}, Ende {1}, Dauer {2}", timeText(t0), timeText(t1), duration(t1 - t0)))).append("<br>")
        h.append(esc(tr("Quelle: {0}", source))).append("<br>")
        if (running) h.append(RUNNING).append(esc(ending)).append(RUNNING_END) else h.append(esc(ending))
        h.append(" · PocketSpectra</p>")
        h.append("<h2>").append(esc(tr("Übersicht"))).append("</h2><table><tr>")
        listOf(tr("Schritt"), tr("Funktion"), tr("Frequenz"), tr("Dauer"), tr("Resultate"), tr("SNR Ø / max"), tr("Pegel Ø")).forEach { h.append("<th>").append(esc(it)).append("</th>") }
        h.append("</tr>")
        results.forEachIndexed { i, r ->
            h.append("<tr><td>").append(i + 1).append(if (p.rounds != 1) " (${r.round})" else "").append("</td><td>").append(esc(stepName(r.step)))
            h.append("</td><td>").append(esc(r.freq?.let { formatFreq(it) } ?: "-")).append("</td><td>").append(duration(r.end - r.start))
            h.append("</td><td>").append(r.count).append("</td><td>").append(f1(r.snrAvg)).append(" / ").append(f1(r.snrMax?.toDouble()))
            h.append(" dB</td><td>").append(r.levelAvg?.let { f1(it) + " dBFS" } ?: "-").append("</td></tr>")
        }
        h.append("</table><p>").append(esc(trCount(total, N("{0} Resultat insgesamt"), N("{0} Resultate insgesamt"), total))).append("</p>\n")
        return h.toString()
    }

    /** One step of the report: its notes and what it received. */
    private fun stepHtml(i: Int, r: StepResult): String {
        val h = StringBuilder()
        h.append("<h2>").append(i + 1).append(". ").append(esc(stepName(r.step))).append(r.freq?.let { " · " + esc(formatFreq(it)) } ?: "").append("</h2>")
        h.append("<p class=\"dim\">").append(esc("${timeText(r.start, "HH:mm:ss")} – ${timeText(r.end, "HH:mm:ss")}"))
        if (r.clipMax > 0.001) h.append(" · ").append(esc(tr("Übersteuerung bis {0} %", f1(r.clipMax * 100))))
        h.append("</p>")
        if (r.summary.isNotBlank()) h.append("<p>").append(esc(r.summary)).append("</p>")
        r.notes.forEach { h.append("<p class=\"note\">").append(esc(it)).append("</p>") }
        if (r.items.isEmpty()) h.append("<p class=\"dim\">").append(esc(tr("Nichts empfangen"))).append("</p>")
        else if (r.step.fn in TEXT) r.items.values.forEach { h.append("<pre>").append(esc(it.text)).append("</pre>") }
        else {
            h.append("<table><tr><th>").append(esc(tr("Zeit"))).append("</th><th>").append(esc(tr("Inhalt"))).append("</th></tr>")
            r.items.values.sortedBy { it.time }.take(5_000).forEach { item ->
                h.append("<tr><td class=\"t\">").append(timeText(item.time, "HH:mm:ss")).append("</td><td>").append(esc(item.text))
                item.image?.let { img -> embed(img)?.let { h.append("<br><img src=\"").append(it).append("\">") } }
                h.append("</td></tr>")
            }
            h.append("</table>")
            if (r.items.size > 5_000) h.append("<p class=\"dim\">").append(esc(trCount(r.items.size - 5_000, N("… und {0} weiteres"), N("… und {0} weitere"), r.items.size - 5_000))).append("</p>")
        }
        return h.append("\n").toString()
    }

    private fun stepName(s: RecStep): String {
        val sat = s.sat?.let { c -> SATELLITES.firstOrNull { it.catalog == c } }
        // SSTV's NFM is "FM", as in the step dialog
        val demod = s.demod?.let { if (s.fn == Function.SSTV && it == Demod.NFM) "FM" else it.label }
        return sat?.name ?: (fnLabel(s) + (if (s.fn == Function.RADIO || s.fn == Function.SSTV) demod?.let { " $it" } ?: "" else ""))
    }

    private fun sourceText(): String = Radio.source.value.let { src ->
        if (src.network) "rtl_tcp ${src.host}:${src.port}" else (Radio.device.value as? DeviceState.Connected)?.shown ?: tr("USB-Stick")
    }

    /** A picture as data URL (PNG/JPEG up to 4 MB), null when it cannot be read. */
    private fun embed(f: File): String? = runCatching {
        if (!f.isFile || f.length() > 4_000_000) return null
        val mime = if (f.name.endsWith(".jpg", true) || f.name.endsWith(".jpeg", true)) "image/jpeg" else "image/png"
        "data:$mime;base64," + java.util.Base64.getEncoder().encodeToString(f.readBytes())
    }.getOrNull()

    // ------------------------------------------------------------------ storage

    internal fun plansToJson(list: List<RecPlan>): String {
        val a = JSONArray()
        list.forEach { p ->
            val steps = JSONArray()
            p.steps.forEach { s ->
                steps.put(JSONObject().put("fn", s.fn.name).put("min", s.minutes).apply {
                    s.freq?.let { put("freq", it) }; s.demod?.let { put("demod", it.id) }; s.sat?.let { put("sat", it) }; s.mode?.let { put("mode", it) }
                })
            }
            a.put(
                JSONObject().put("id", p.id).put("name", p.name).put("steps", steps).put("rounds", p.rounds).put("start", p.start.name)
                    .put("at", p.at).put("minEl", p.minElevation).put("repeat", p.repeat).put("armed", p.armed)
                    .put("nextAt", p.nextAt).put("passEnd", p.passEnd).apply { p.sat?.let { put("sat", it) } },
            )
        }
        return a.toString()
    }

    internal fun plansFromJson(json: String): List<RecPlan> {
        val a = JSONArray(json)
        return (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                val sa = o.getJSONArray("steps")
                val steps = (0 until sa.length()).mapNotNull { j ->
                    val s = sa.getJSONObject(j)
                    val fn = runCatching { Function.valueOf(s.getString("fn")) }.getOrNull() ?: return@mapNotNull null
                    RecStep(
                        fn, if (s.has("freq")) s.getLong("freq") else null, if (s.has("demod")) Demod.byId(s.getInt("demod")) else null,
                        s.optInt("min", 10).coerceIn(1, 24 * 60), if (s.has("sat")) s.getInt("sat") else null,
                        if (s.has("mode")) s.getString("mode") else null,
                    )
                }
                RecPlan(
                    o.getLong("id"), o.getString("name"), steps, o.optInt("rounds", 1).coerceAtLeast(0),
                    runCatching { RecStart.valueOf(o.optString("start", "NOW")) }.getOrDefault(RecStart.NOW), o.optLong("at", 0),
                    if (o.has("sat")) o.getInt("sat") else null, o.optInt("minEl", 20), o.optBoolean("repeat", false),
                    o.optBoolean("armed", false), o.optLong("nextAt", 0), o.optLong("passEnd", 0),
                )
            }.getOrNull()
        }
    }
}
