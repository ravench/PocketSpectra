// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Central controller of the app. The UI never talks to the native engine directly: it calls
 * functions of [Radio] (startRadio, tune, dabPlay, startAdsb, ...) and observes its StateFlows.
 *
 * Only one function can use the stick at a time ([Function]); [Radio.switchTo] stops the old
 * one, sets the engine mode and starts polling. A poll loop watches the stick and starts an
 * automatic reconnect when it stops delivering data.
 */
package app.pocketspectra.sdr

import app.pocketspectra.data.BandPreset
import app.pocketspectra.data.BAND_PRESETS
import app.pocketspectra.ui.DigitalNav
import app.pocketspectra.ui.bandFavoriteKey
import app.pocketspectra.i18n.tr

import app.pocketspectra.data.countOf

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import app.pocketspectra.AppLog
import app.pocketspectra.Diagnostics
import app.pocketspectra.RadioService
import app.pocketspectra.data.Airlines
import app.pocketspectra.data.Band
import app.pocketspectra.data.DAB_CHANNELS
import app.pocketspectra.data.DabStation
import app.pocketspectra.data.Demod
import app.pocketspectra.data.Memory
import app.pocketspectra.data.OfflineMapStore
import app.pocketspectra.data.Prefs
import app.pocketspectra.data.Recording
import app.pocketspectra.data.RecordingStore
import app.pocketspectra.data.dabChannelFreq
import app.pocketspectra.data.formatFreq
import app.pocketspectra.data.formatMhz
import app.pocketspectra.data.memoriesFromJson
import app.pocketspectra.data.memoriesToJson
import app.pocketspectra.sat.SatelliteStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** What the stick is currently used for. Exactly one at a time. */
enum class Function { IDLE, RADIO, DAB, ISM, ADSB, PAGER, SSTV, FAX, RTTY, DCF77, WXSAT, LRPT, AIS, ACARS, APRS, SONDE, VDL2, DIGIVOICE, FT8, TETRA, TETRAPOL, P25, MPT1327 }

/** Connection state of the USB stick, shown in the header and in the device hint. */
sealed interface DeviceState {
    /** No supported stick plugged in. */
    data object NoDevice : DeviceState
    /** Stick found, Android's USB permission dialog is open. */
    data object WaitingForPermission : DeviceState
    /** Stick open; [info] is the readable name, [gains] the tuner's gain steps (0.1 dB). */
    data class Connected(val info: String, val gains: List<Int>) : DeviceState {
        /** [info] for the screen: the engine's German words ("Wiedergabe", tuner "Unbekannt") translated. */
        val shown: String get() = when {
            info.startsWith("Wiedergabe ") -> tr("Wiedergabe {0}", info.removePrefix("Wiedergabe "))
            else -> info.replace("Tuner Unbekannt", tr("Tuner unbekannt"))
        }
    }
    /** Opening failed; [message] is shown to the user. */
    data class Error(val message: String) : DeviceState
    /** Connection dropped, the app is trying to reopen the stick on its own. */
    data class Reconnecting(val attempt: Int, val reason: String) : DeviceState
    /** First connection to an rtl_tcp server ([target] = "host:port") is being set up. */
    data class Connecting(val target: String) : DeviceState
}

/**
 * Data rate of the rtl_tcp connection while something receives: [mbit] arrives, [neededMbit] the
 * current mode needs (sample rate x 16 bit). [slow] = clearly too little for several seconds.
 */
data class NetLink(val mbit: Float, val neededMbit: Float, val slow: Boolean)

/** Running recordings: files and bytes so far (null = not recording). */
data class RecState(
    val audio: java.io.File? = null,
    val raw: java.io.File? = null,
    val started: Long = 0,
    val audioBytes: Long = 0,
    val rawBytes: Long = 0,
    val dropped: Long = 0,
)

/** Where the stick is: on the phone's USB port, or on an rtl_tcp server in the LAN/WLAN. */
data class SourceConfig(val network: Boolean, val host: String, val port: Int) {
    /** "192.168.1.20:1234" (IPv6 in brackets) for messages. */
    val address: String get() = if (host.contains(':')) "[$host]:$port" else "$host:$port"
}

/** Everything the radio screen shows about the tuned station (frequency, mode, filter, squelch). */
data class AnalogState(
    val freq: Long,
    val demod: Demod,
    val bandwidth: Int,
    val step: Int,
    val squelch: Float,
    val center: Long = freq,
    val sampleRate: Int = 1_920_000,
    /** Noise reduction for NFM/AM/SSB/CW: 0 off, 1 light, 2 medium, 3 strong. */
    val nr: Int = 0,
    /** Automatic fine tuning (AFC) and snapping to the signal when tapping the spectrum. */
    val afc: Boolean = false,
)

/** Morse decoder of the CW mode: switch, decoded text (the newest [CwState.MAX_TEXT] characters) and speed. */
data class CwState(val on: Boolean = false, val text: String = "", val wpm: Int = 0) {
    /** Adds newly decoded text; old text beyond [MAX_TEXT] is dropped at a word boundary where there is one. */
    fun append(more: String, wpm: Int): CwState {
        if (more.isEmpty()) return if (wpm == this.wpm) this else copy(wpm = wpm)
        var t = text + more
        if (t.length > MAX_TEXT) {
            t = t.substring(t.length - MAX_TEXT)
            val sp = t.indexOf(' ')
            if (sp in 0 until 40) t = t.substring(sp + 1)
        }
        return copy(text = t, wpm = wpm)
    }

    companion object {
        const val MAX_TEXT = 2000
    }
}

/** RDS data of the current FM station (empty when none is received). */
data class RdsState(
    val synced: Boolean = false,
    val quality: Float = 0f,
    val pi: Int = -1,
    val pty: Int = -1,
    val tp: Boolean = false,
    val ta: Boolean = false,
    val ps: String = "",
    val rt: String = "",
    val clock: String = "",
    val af: List<Int> = emptyList(),
    val rtPartial: String = "",
    val blocks: Long = 0,
    val goodBlocks: Long = 0,
) {
    val hasData get() = pi >= 0 || ps.isNotEmpty()

    /** True about every 5 minutes, for a status line in the log (error report). */
    fun groupsLogDue(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastLog < 300_000) return false
        lastLog = now
        return true
    }

    companion object {
        private var lastLog = 0L
        /** Parses the native RDS record (see jni.cpp rdsInfo). */
        fun parse(s: String): RdsState {
            val f = s.split('\u001f')
            if (f.size < 10) return RdsState()
            return RdsState(
                synced = f[0] == "1", quality = f[1].toFloatOrNull() ?: 0f, pi = f[2].toIntOrNull() ?: -1,
                pty = f[3].toIntOrNull() ?: -1, tp = f[4] == "1", ta = f[5] == "1", ps = f[6], rt = f[7], clock = f[8],
                af = f[9].split(',').mapNotNull { it.toIntOrNull() },
                rtPartial = f.getOrNull(10) ?: "", blocks = f.getOrNull(11)?.toLongOrNull() ?: 0,
                goodBlocks = f.getOrNull(12)?.toLongOrNull() ?: 0,
            )
        }
    }
}

/** CTCSS tones (Hz) in the order of the native ToneSquelch::kTones. */
val CTCSS_TONES = floatArrayOf(
    67.0f, 69.3f, 71.9f, 74.4f, 77.0f, 79.7f, 82.5f, 85.4f, 88.5f, 91.5f,
    94.8f, 97.4f, 100.0f, 103.5f, 107.2f, 110.9f, 114.8f, 118.8f, 123.0f, 127.3f,
    131.8f, 136.5f, 141.3f, 146.2f, 151.4f, 156.7f, 159.8f, 162.2f, 165.5f, 167.9f,
    171.3f, 173.8f, 177.3f, 179.9f, 183.5f, 186.2f, 189.9f, 192.8f, 196.6f, 199.5f,
    203.5f, 206.5f, 210.7f, 218.1f, 225.7f, 229.1f, 233.6f, 241.8f, 250.3f, 254.1f,
)

/** Standard DCS codes (octal digits written as decimal), as ToneSquelch::kCodes. */
val DCS_CODES = intArrayOf(
    23, 25, 26, 31, 32, 36, 43, 47, 51, 53, 54, 65, 71, 72, 73, 74, 114, 115, 116, 122,
    125, 131, 132, 134, 143, 145, 152, 155, 156, 162, 165, 172, 174, 205, 212, 223, 225, 226, 243, 244,
    245, 246, 251, 252, 255, 261, 263, 265, 266, 271, 274, 306, 311, 315, 325, 331, 332, 343, 346, 351,
    356, 364, 365, 371, 411, 412, 413, 423, 431, 432, 445, 446, 452, 454, 455, 462, 464, 465, 466, 503,
    506, 516, 523, 526, 532, 546, 565, 606, 612, 624, 627, 631, 632, 654, 662, 664, 703, 712, 723, 731,
    732, 734, 743, 754,
)

/** "88,5 Hz" */
fun ctcssLabel(index: Int): String = String.format(app.pocketspectra.i18n.I18n.locale, "%.1f Hz", CTCSS_TONES[index.coerceIn(0, CTCSS_TONES.size - 1)])

/** "D023N" / "D023I" */
fun dcsLabel(code: Int): String = "D%03d%s".format(kotlin.math.abs(code), if (code < 0) "I" else "N")

/**
 * The tuner's IF filter as the engine has set it: [state] 1 narrowed, 0 automatic (as wide as the
 * sample rate), -1 tuner without filter control, -2 rtl_tcp, -3 direct sampling, -4 playback,
 * -5 no stick, -6 the last write failed (width unknown); [widthHz] its width (0 = unknown).
 */
data class TunerFilter(val state: Int, val widthHz: Int)

/**
 * The engine's list of interference lines, five values per line: [hz, width Hz, level dBFS,
 * origin (0 automatic, 1 marked by hand, 2 factory calibration), filtered (1 removed now, 0 listed
 * only)]. An incomplete
 * group at the end and lines without a frequency are left out.
 */
internal fun parseSpurLines(v: DoubleArray?): List<Radio.SpurLine> {
    if (v == null) return emptyList()
    return (0 until v.size / 5).map { i -> v.copyOfRange(5 * i, 5 * i + 5) }
        .filter { it[0] > 0.0 && it[0].isFinite() }
        .map { Radio.SpurLine(it[0], it[1], it[2], manual = it[3] != 0.0, filtered = it[4] != 0.0, factory = it[3] == 2.0) }
}

/** NFM squelch type: [mode] 0 noise, 1 CTCSS, 2 DCS; [ctcss] tone index, [dcs] code (negative = inverted). */
data class ToneSetting(val mode: Int = 0, val ctcss: Int = 8, val dcs: Int = 23)

/** Signalling the receiver hears right now: CTCSS index (-1 none), DCS code (0 none). */
data class ToneHeard(val ctcss: Int = -1, val dcs: Int = 0)

/** Live values from the analog receiver, refreshed every 150 ms. */
data class SignalState(
    val db: Float = -120f,
    val stereo: Boolean = false,
    val squelchOpen: Boolean = true,
    val afcHz: Float = 0f,
    /** UKW: filter width in use (also when automatic) and stereo share of the blend (0 = mono) */
    val wfmWidth: Int = 0,
    val stereoShare: Float = 1f,
)

/**
 * Automatic calibration: on/off, the last correction it applied (0 = stick was already right),
 * when, and the stations it was measured on.
 */
data class CalState(
    val enabled: Boolean = true,
    val lastStep: Int? = null,
    val at: Long = 0,
    val sources: List<String> = emptyList(),
)

/** Frequency correction the AFC suggests for the stick (ppm to add), with the number of stations it is based on. */
data class PpmSuggestion(val deltaPpm: Int, val stations: Int)

/** One programme of the current DAB ensemble as reported by welle.io. */
data class DabService(val sid: Int, val label: String, val bitrate: Int, val plus: Boolean)

/** State of the DAB+ screen: stored station list, scan progress, current programme, text and slide. */
data class DabUiState(
    val stations: List<DabStation> = emptyList(),
    val favorites: Set<Int> = emptySet(),
    val scanning: Boolean = false,
    val scanProgress: Float = 0f,
    val scanChannel: String = "",
    val scanFound: Int = 0,
    val current: DabStation? = null,
    val channel: String = "",
    val status: String = "",
    val ensemble: String = "",
    val services: List<DabService> = emptyList(),
    val dls: String = "",
    val audioMode: String = "",
    val snr: Float = 0f,
    val sync: Boolean = false,
    val signal: Int = -1,
    val slide: ImageBitmap? = null,
)

/** Stick settings from the settings sheet; persisted in [Prefs] and applied on every (re)connect. */
data class Settings(
    val gain: Int,
    val ppm: Int,
    val biasTee: Boolean,
    val directSampling: Boolean,
    val stereo: Boolean,
    val deemph75: Boolean,
    /** tuner filter as narrow as the running function needs (off: as wide as the sample rate) */
    val tunerFilter: Boolean = true,
    val spurFilter: Boolean = true,
    /** what gain "Automatisch" ([gain] = -1) runs: per function, the stick's AGC or the app's control */
    val gainMode: GainMode = GainMode.APP,
)

/** App-wide controller for the stick. All UI talks to this object. */
// Holds only the application context (set in init), which lives as long as the process.
@SuppressLint("StaticFieldLeak")
object Radio : UsbConnector.Listener {
    private lateinit var app: Context
    /** The app's private folder (reports of the auto recorder). */
    val filesDir: java.io.File get() = app.filesDir
    lateinit var prefs: Prefs
        private set
    private lateinit var usb: UsbConnector
    lateinit var rtl433: Rtl433Runner
        private set
    lateinit var adsb: AdsbRunner
    lateinit var ais: AisRunner
    lateinit var acars: AcarsRunner
        private set
    lateinit var aprs: AprsRunner
        private set
    lateinit var sonde: SondeRunner
        private set
    lateinit var vdl2: Vdl2Runner
    lateinit var tetra: TetraRunner
        private set
    lateinit var tetrapol: TetrapolRunner
        private set
    lateinit var p25: P25Runner
        private set
    lateinit var mpt1327: Mpt1327Runner
        private set
    lateinit var voice: DigitalVoiceRunner
        private set
    lateinit var pager: PagerRunner
        private set
    /** Tone signalling decoders of the radio (DTMF, selcall, dual tones), see [setToneSystems]. */
    lateinit var toneSignals: ToneSignalRunner
        internal set  // tests put in a runner with stand-in processes
    lateinit var aircraftDb: AircraftDb
        private set
    lateinit var sstv: SstvRunner
        private set
    lateinit var ft8: Ft8Runner
    lateinit var fax: FaxRunner
    lateinit var rtty: RttyRunner
        private set
    lateinit var dcf77: Dcf77Runner
        private set
    lateinit var satellites: SatelliteStore
        private set
    lateinit var apt: AptRunner
        private set
    lateinit var lrpt: LrptRunner
        private set
    lateinit var offlineMaps: OfflineMapStore
        private set

    private var lastLoopError = 0L

    /** Logs an exception of one round of a background loop (at most every 10 s), the loop goes on. */
    internal fun loopError(what: String, e: Exception) {
        val now = System.currentTimeMillis()
        if (now - lastLoopError < 10_000) return
        lastLoopError = now
        Diagnostics.record("Fehler in $what", e)
    }

    // a failing background job must never take the whole app down
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Diagnostics.record("Hintergrundfehler", e) },
    )

    private val _device = MutableStateFlow<DeviceState>(DeviceState.NoDevice)
    val device: StateFlow<DeviceState> = _device
    private val _function = MutableStateFlow(Function.IDLE)
    val function: StateFlow<Function> = _function
    private val _analog = MutableStateFlow(AnalogState(100_000_000, Demod.WFM, 180_000, 100_000, -100f))
    val analog: StateFlow<AnalogState> = _analog
    private val _signal = MutableStateFlow(SignalState())
    val signal: StateFlow<SignalState> = _signal
    private val _tone = MutableStateFlow(ToneSetting())
    /** squelch type of the radio (NFM) */
    val tone: StateFlow<ToneSetting> = _tone
    private val _toneHeard = MutableStateFlow(ToneHeard())
    val toneHeard: StateFlow<ToneHeard> = _toneHeard
    private val _toneSystems = MutableStateFlow<Set<ToneSystem>>(emptySet())
    /** tone signalling systems the radio decodes in NFM (empty = off) */
    val toneSystems: StateFlow<Set<ToneSystem>> = _toneSystems
    private val _cw = MutableStateFlow(CwState())
    val cw: StateFlow<CwState> = _cw
    private val _snr = MutableStateFlow<Float?>(null)
    /** SNR of the running function in dB for the title bar; null where there is no single channel (AIS, ISM, ...) */
    val snr: StateFlow<Float?> = _snr
    private val _focus = MutableStateFlow(false)
    /**
     * Spectrum button "Fokus" (on) or "Spektrum" (off), the same for every demodulator: on, the
     * stick takes only the tuned signal. The radio (all modes but WFM) and the pager then run at the
     * narrow input of 240 kS/s instead of 1.92 MS/s, the tuner filter is set as narrow as the
     * channel allows (on R820T/R828D sticks, whatever the switch in the settings says) and the
     * spectrum shows the channel instead of the whole band: strong signals beside it are kept out
     * by the hardware, before the ADC. WFM keeps the full input (it needs it), with the filter narrow.
     */
    val focus: StateFlow<Boolean> = _focus
    private val _tunerFilter = MutableStateFlow<TunerFilter?>(null)
    /** The tuner filter while a function runs, else null. */
    val tunerFilter: StateFlow<TunerFilter?> = _tunerFilter
    // a scanner is being started: the whole band stays set although it does not run yet
    private var scanStarting = false
    private val wholeLock = Any()
    private val _autoGainDb = MutableStateFlow<Float?>(null)
    /** Gain in dB the app's own gain control holds (gain "Automatisch"), else null. */
    val autoGainDb: StateFlow<Float?> = _autoGainDb
    private val _rds = MutableStateFlow(RdsState())
    val rds: StateFlow<RdsState> = _rds
    private val _dab = MutableStateFlow(DabUiState())
    val dab: StateFlow<DabUiState> = _dab
    private val _memories = MutableStateFlow<List<Memory>>(emptyList())
    val memories: StateFlow<List<Memory>> = _memories
    // the user's own quick-select entries (Extras → Schnellwahl), after the built-in ones
    private val _userPresets = MutableStateFlow<List<BandPreset>>(emptyList())
    val userPresets: StateFlow<List<BandPreset>> = _userPresets
    val scanner by lazy { Scanner(scope) }
    private val _settings = MutableStateFlow(Settings(-1, 0, false, false, true, false))
    val settings: StateFlow<Settings> = _settings
    private val _source = MutableStateFlow(SourceConfig(false, "", 1234))
    val source: StateFlow<SourceConfig> = _source
    private val _rec = MutableStateFlow(RecState())
    val rec: StateFlow<RecState> = _rec
    /** Raw recording currently used as sample source instead of a stick (null = real stick). */
    private val _playback = MutableStateFlow<Recording?>(null)
    val playback: StateFlow<Recording?> = _playback
    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress
    private val _netLink = MutableStateFlow<NetLink?>(null)
    val netLink: StateFlow<NetLink?> = _netLink
    private val _ismFreq = MutableStateFlow(433_920_000L)
    val ismFreq: StateFlow<Long> = _ismFreq
    private val _ismAnalyze = MutableStateFlow(false)
    val ismAnalyze: StateFlow<Boolean> = _ismAnalyze
    private val _pagerFreq = MutableStateFlow(439_987_500L)
    val pagerFreq: StateFlow<Long> = _pagerFreq
    private val _pagerListen = MutableStateFlow(false)
    val pagerListen: StateFlow<Boolean> = _pagerListen
    private val _pagerWide = MutableStateFlow(false)
    /** Pager wideband switch: the known channels near the tuned one are decoded at once. */
    val pagerWide: StateFlow<Boolean> = _pagerWide
    private val _pagerChannels = MutableStateFlow<List<Long>>(emptyList())
    /** Channels the pager decodes right now (one in normal mode, several in wideband). */
    val pagerChannels: StateFlow<List<Long>> = _pagerChannels
    private val _sstvFreq = MutableStateFlow(145_800_000L)
    val sstvFreq: StateFlow<Long> = _sstvFreq
    private val _sstvDemod = MutableStateFlow(Demod.NFM)
    val sstvDemod: StateFlow<Demod> = _sstvDemod
    private val _sstvListen = MutableStateFlow(true)
    val sstvListen: StateFlow<Boolean> = _sstvListen
    private val _ft8Freq = MutableStateFlow(14_074_000L)
    /** Dial frequency (USB): the signals are 200 to 3000 Hz above it. */
    val ft8Freq: StateFlow<Long> = _ft8Freq
    private val _ft8Mode = MutableStateFlow(Ft8Mode.FT8)
    val ft8Mode: StateFlow<Ft8Mode> = _ft8Mode
    private val _ft8Listen = MutableStateFlow(false)
    val ft8Listen: StateFlow<Boolean> = _ft8Listen
    private val _faxFreq = MutableStateFlow(7_880_000L)
    /** Assigned frequency of the fax station (the receiver is tuned 1.9 kHz below in USB). */
    val faxFreq: StateFlow<Long> = _faxFreq
    private val _faxListen = MutableStateFlow(false)
    val faxListen: StateFlow<Boolean> = _faxListen
    private val _rtty = MutableStateFlow(RttySettings())
    val rttySettings: StateFlow<RttySettings> = _rtty
    private val _rttyListen = MutableStateFlow(false)
    val rttyListen: StateFlow<Boolean> = _rttyListen
    private val _dcf77Listen = MutableStateFlow(false)
    val dcf77Listen: StateFlow<Boolean> = _dcf77Listen

    private var pollJob: Job? = null
    private var dabJob: Job? = null
    private var dabStateJob: Job? = null
    private var lastSlideId = -1
    /** Function to start once the stick is open; forgotten after [PENDING_MS] or a stop. */
    private var pendingFunction: Function? = null
        set(v) { field = v; pendingSince = System.currentTimeMillis() }
    private var pendingSince = 0L
    /** The pending DAB start is a station scan, not a station. */
    private var pendingDabScan = false
    private var resumeDab: DabStation? = null
    private var recoverJob: Job? = null
    /** When a reconnect last got the USB stick back (a new failure soon after starts with a reset). */
    private var lastUsbRecovery = 0L
    // settings, calibrator and AFC estimates are changed from the main thread, the poll loop and
    // the DAB job: every read-modify-write of them holds this lock (reentrant)
    private val calLock = Any()
    private var lastOverruns = 0L
    private var lastOverrunLog = 0L
    // network source: idle connection closed to save traffic, reopened when a function starts
    @Volatile private var netParked = false
    /** Park and function start exclude each other: a park either finishes (netParked) or does nothing. */
    private val parkLock = Any()
    private var parkJob: Job? = null
    private val kick = Channel<Unit>(Channel.CONFLATED)  // "try again now" (stick plugged in, permission granted)

    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null

    /** Called once from the Application: loads preferences, memories and all decoder runners. */
    fun init(ctx: Context) {
        app = ctx.applicationContext
        prefs = Prefs(app)
        usb = UsbConnector(app, this)
        rtl433 = Rtl433Runner(app)
        adsb = AdsbRunner(app, scope)
        ais = AisRunner(scope)
        acars = AcarsRunner(scope)
        aprs = AprsRunner(app, scope)
        sonde = SondeRunner(scope)
        vdl2 = Vdl2Runner(scope)
        tetra = TetraRunner(scope)
        tetrapol = TetrapolRunner(scope)
        p25 = P25Runner(scope)
        mpt1327 = Mpt1327Runner(scope)
        voice = DigitalVoiceRunner(scope)
        pager = PagerRunner(app)
        toneSignals = ToneSignalRunner { ToolProcess(app, "multimon") }
        aircraftDb = AircraftDb(app, scope).apply { enabled = prefs.adsbOnline }
        sstv = SstvRunner(app, scope)
        ft8 = Ft8Runner(scope)
        fax = FaxRunner(app, scope, prefs.faxSlant)
        rtty = RttyRunner(scope)
        dcf77 = Dcf77Runner(scope)
        satellites = SatelliteStore(app, scope)  // no download here: the satellite screen asks for it
        apt = AptRunner(app, scope)
        lrpt = LrptRunner(app, scope, apt) {
            // the demodulator ended by itself or the file reached its limit: end the function
            scope.launch(Dispatchers.Main) { if (_function.value == Function.LRPT) stop() }
        }
        offlineMaps = OfflineMapStore(app, scope)
        scope.launch(Dispatchers.IO) { Airlines.load(app) }
        adsb.onAircraft = { list -> if (aircraftDb.enabled) list.forEach { aircraftDb.request(it.hex, it.callsign) } }
        audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val d = prefs.lastDemod
        _analog.value = AnalogState(prefs.lastFreq, d, prefs.bandwidthFor(d), prefs.step, prefs.squelchFor(d), nr = prefs.noiseReduction, afc = prefs.afc)
        _cw.value = CwState(on = prefs.cwDecode)
        _memories.value = prefs.memories
        _userPresets.value = prefs.userPresets
        _focus.value = prefs.focus
        _settings.value = Settings(
            prefs.gain, prefs.ppm, prefs.biasTee, prefs.directSampling, prefs.stereo, prefs.deemphasis75, prefs.tunerFilter, prefs.spurFilter,
            prefs.gainMode,
        )
        _source.value = SourceConfig(prefs.networkSource, prefs.netHost, prefs.netPort)
        AppLog.serverHost = _source.value.host.trim('[', ']').ifBlank { null }
        _calibration.value = CalState(enabled = prefs.autoCalibrate)
        _dab.update { it.copy(stations = prefs.dabStations, favorites = prefs.dabFavorites) }
        _ismFreq.value = prefs.ismFreq
        _pagerFreq.value = prefs.pagerFreq
        _pagerWide.value = prefs.pagerWide
        _aprsFreq.value = prefs.aprsFreq
        _aprsBaud.value = prefs.aprsBaud
        _sondeFreq.value = prefs.sondeFreq
        _vdl2Freq.value = prefs.vdl2Freq
        _tetraFreq.value = prefs.tetraFreq
        _tetrapolFreq.value = prefs.tetrapolFreq
        _tetrapolRaster.value = if (prefs.tetrapolRaster == 10_000) 10_000 else 12_500
        _p25Freq.value = prefs.p25Freq
        _p25Raster.value = if (prefs.p25Raster == 6_250) 6_250 else 12_500
        _mpt1327Freq.value = prefs.mpt1327Freq
        _voiceFreq.value = prefs.voiceFreq
        _voiceBw.value = prefs.voiceBw
        _voiceSquelch.value = prefs.voiceSquelch
        _tone.value = ToneSetting(prefs.toneMode, prefs.toneCtcss.coerceIn(0, CTCSS_TONES.size - 1), prefs.toneDcs)
        _toneSystems.value = prefs.toneSystems
        _voiceMode.value = runCatching { VoiceMode.valueOf(prefs.voiceMode) }.getOrDefault(VoiceMode.DMR)
        _sstvFreq.value = prefs.sstvFreq
        _sstvDemod.value = prefs.sstvDemod
        _ft8Freq.value = prefs.ft8Freq
        _ft8Mode.value = if (prefs.ft8Ft4) Ft8Mode.FT4 else Ft8Mode.FT8
        _faxFreq.value = prefs.faxFreq
        _rtty.value = prefs.rtty
    }

    // ------------------------------------------------------------------ device

    /**
     * Looks for a stick and opens it (asking for permission if needed). With the network source
     * the connection is set up in the background; the function waiting in [pendingFunction]
     * starts once it is open.
     */
    fun connect(): Boolean {
        if (_device.value is DeviceState.Connected && !netParked) return true
        if (recoverJob?.isActive == true) {
            kick.trySend(Unit)
            return false
        }
        val src = _source.value
        // a cancelled attempt may still be inside its open: wait for it in the background
        // (recover joins it) instead of opening a second connection beside it
        if (!src.network && recoverJob?.isCompleted == false) {
            recover(tr("Warte auf Stick …"), pendingFunction)
            return false
        }
        if (src.network) {
            if (src.host.isBlank()) {
                _device.value = DeviceState.NoDevice
                return false
            }
            recover(tr("Verbinde mit {0}", src.address), pendingFunction, initial = true)
            return false
        }
        val d = usb.findDevice()
        if (d == null) {
            AppLog.i("connect: kein Stick am USB (Geräte: ${usb.describeAll()})")
            _device.value = DeviceState.NoDevice
            return false
        }
        if (!usb.hasPermission(d)) {
            AppLog.i("connect: frage USB-Erlaubnis an")
            _device.value = DeviceState.WaitingForPermission
            usb.requestPermission(d)
            return false
        }
        if (openDevice(d)) {
            onOpened()
            return true
        }
        // the first attempt often fails right after plugging in: keep trying in the background
        recover(tr("Stick antwortet nicht"), pendingFunction)
        return false
    }

    /** Opens the USB device and the native driver. Safe to call from a background thread. */
    private fun openDevice(d: android.hardware.usb.UsbDevice): Boolean {
        val fd = usb.open(d)
        if (fd < 0) {
            AppLog.w("USB-Gerät ${usb.describe(d)} ließ sich nicht öffnen")
            return false
        }
        val r = Engine.open(fd)
        if (r < 0) {
            AppLog.w("Treiber konnte ${usb.describe(d)} nicht öffnen (Fehler $r)")
            usb.close()
            return false
        }
        return true
    }

    /** Stick is open: apply settings, then resume what was running or requested before. */
    private fun onOpened() {
        lastOverruns = 0L  // the new connection counts from zero
        Engine.spurReset()  // another stick, phone or charger: the interference lines are learned anew
        selectDeviceCorrection()
        syncManualSpurs()
        loadFactoryCal()
        applySettings()
        _device.value = DeviceState.Connected(Engine.info(), Engine.gains().toList())
        // a start asked for long ago (stick plugged in an hour later) is not carried out
        if (System.currentTimeMillis() - pendingSince > PENDING_MS) pendingFunction = null
        AppLog.i("Stick verbunden: ${Engine.info()} · Funktion fortsetzen: $pendingFunction")
        pendingFunction?.let { f ->
            pendingFunction = null
            when (f) {
                Function.RADIO -> startRadio()
                Function.DAB -> if (pendingDabScan) dabScan() else resumeDab?.let { dabPlay(it) }
                Function.ISM -> startIsm()
                Function.ADSB -> startAdsb()
                Function.PAGER -> startPager()
                Function.SSTV -> startSstv()
                Function.FAX -> startFax()
                Function.RTTY -> startRtty()
                Function.DCF77 -> startDcf77()
                Function.WXSAT -> wxTarget?.let { startWx(it.freq, it.name, it.northbound, it.until) }
                Function.LRPT -> wxTarget?.let { startLrpt(it.freq, it.name, it.until) }
                Function.AIS -> startAis()
                Function.ACARS -> startAcars()
                Function.APRS -> startAprs()
                Function.SONDE -> startSonde()
                Function.VDL2 -> startVdl2()
                Function.DIGIVOICE -> startDigitalVoice()
                Function.FT8 -> startFt8()
                Function.TETRA -> startTetra()
                Function.TETRAPOL -> startTetrapol()
                Function.P25 -> startP25()
                Function.MPT1327 -> startMpt1327()
                Function.IDLE -> {}
            }
        }
        resumeDab = null
        pendingDabScan = false
        if (_function.value == Function.IDLE) {
            stopRxService()
            scheduleNetPark()
        }
    }

    /**
     * Automatic reconnect after a USB glitch, a stalled stream or a re-plugged stick.
     * Closes everything, reopens the stick with short back-off and resumes [resume]
     * (the function that was running) so the user does not have to do anything.
     */
    private fun recover(reason: String, resume: Function?, initial: Boolean = false) {
        if (recoverJob?.isActive == true) return
        // a stick that fails again soon after a plain reopen gets the USB reset at once
        var resetFirst = !initial && System.currentTimeMillis() - lastUsbRecovery < USB_REPEAT_MS
        if (resume != null && resume != Function.IDLE) {
            pendingFunction = resume
            if (resume == Function.DAB) resumeDab = _dab.value.current ?: resumeDab
        }
        val keepService = pendingFunction != null
        val src = _source.value
        cancelPark()
        netParked = false
        if (initial) {
            AppLog.i("$reason · Funktion danach: $resume")
            _device.value = DeviceState.Connecting(src.address)
        } else {
            AppLog.w("Verbindung gestört: $reason · Funktion $resume · verbinde neu")
            _device.value = DeviceState.Reconnecting(0, reason)
        }
        val timeout = if (initial) NET_CONNECT_TIMEOUT_MS else RECONNECT_TIMEOUT_MS
        var netError = -1
        val previous = recoverJob
        recoverJob = scope.launch {
            // a cancelled attempt finishes its open (and closes it again) before this one starts
            previous?.join()
            val self = coroutineContext.job
            // close the driver first, off the main thread: cancelling a hung stream can take a second
            withContext(Dispatchers.IO) {
                Engine.close()
                usb.close()
            }
            withContext(Dispatchers.Main) { if (_function.value != Function.IDLE) switchTo(Function.IDLE, keepService) }
            RadioService.refresh(app)
            val started = System.currentTimeMillis()
            var usbResets = 0  // a stick that does not come back is not reset endlessly
            var attempt = 0
            var askedPermission = false
            while (isActive && System.currentTimeMillis() - started < timeout) {
                // give the stick a moment to settle (power dip, re-enumeration)
                withTimeoutOrNull(BACKOFF_MS[attempt.coerceAtMost(BACKOFF_MS.lastIndex)]) { kick.receive() }
                attempt++
                if (src.network) {
                    if (!initial) _device.value = DeviceState.Reconnecting(attempt, reason)
                    // not cancellable: a connection made while "cancel" was pressed must be closed
                    // again, not left open (the server would stay busy). The close happens inside
                    // the same block: withContext throws on return into a cancelled coroutine.
                    netError = withContext(NonCancellable + Dispatchers.IO) {
                        val r = Engine.openTcp(src.host, src.port, NET_TIMEOUT_MS)
                        if (r >= 0 && !self.isActive) { Engine.close(); -1 } else r
                    }
                    if (netError >= 0) {
                        AppLog.i("rtl_tcp ${src.address} verbunden nach $attempt Versuch(en), ${(System.currentTimeMillis() - started)} ms")
                        handOver(self, usbToo = false)
                        return@launch
                    }
                    ensureActive()
                    continue
                }
                val d = usb.findDevice()
                if (d == null) {
                    _device.value = DeviceState.Reconnecting(attempt, tr("Warte auf Stick …"))
                    continue
                }
                if (!usb.hasPermission(d)) {
                    // permission is lost when the stick is re-plugged (unless "always" was ticked)
                    _device.value = DeviceState.WaitingForPermission
                    if (!askedPermission) {
                        askedPermission = true
                        withContext(Dispatchers.Main) { usb.requestPermission(d) }
                    }
                    continue
                }
                // recovery ladder (as in rtl-tcp-android): first a plain reopen; when that fails, or
                // the stick failed again shortly after one, a USB port reset (USBDEVFS_RESET) first,
                // which brought a stick back that stayed on the bus but delivered nothing
                if (usbResetDue(initial, resetFirst, attempt, usbResets)) {
                    resetFirst = false
                    usbResets++
                    val r = withContext(NonCancellable + Dispatchers.IO) {
                        val fd = usb.open(d)
                        if (fd < 0) -1 else Engine.usbReset(fd).also { usb.close() }
                    }
                    AppLog.w("USB-Reset des Sticks (${usbResets}.): ${if (r == 0) "ok" else "Fehler $r"}")
                    if (r == 0) { _device.value = DeviceState.Reconnecting(attempt, tr("Stick wird zurückgesetzt …")); delay(1_500); continue }
                }
                _device.value = DeviceState.Reconnecting(attempt, reason)
                // cancelled meanwhile: do not keep the stick open (closed inside the block, see above)
                val opened = withContext(NonCancellable + Dispatchers.IO) {
                    val ok = openDevice(d)
                    if (ok && !self.isActive) { Engine.close(); usb.close(); false } else ok
                }
                if (opened) {
                    AppLog.i("wieder verbunden nach $attempt Versuch(en), ${(System.currentTimeMillis() - started)} ms")
                    lastUsbRecovery = System.currentTimeMillis()
                    handOver(self, usbToo = true)
                    return@launch
                }
                ensureActive()
            }
            // gave up
            if (src.network) {
                AppLog.e("rtl_tcp ${src.address}: aufgegeben nach $attempt Versuchen (Fehler $netError)")
                _device.value = DeviceState.Error(
                    when (netError) {
                        -2 -> tr("Unter {0} antwortet kein rtl_tcp-Server. Stimmt der Port?", src.address)
                        -3 -> tr("rtl_tcp unter {0} ist belegt: Ein anderes Gerät ist schon verbunden.", src.address)
                        else -> tr("Server {0} nicht erreichbar. Läuft rtl_tcp dort und ist dieses Gerät im selben Netz?", src.address)
                    },
                )
            } else {
                AppLog.e("Wiederverbinden aufgegeben nach $attempt Versuchen (Stick sichtbar: ${usb.findDevice() != null})")
                _device.value = if (usb.findDevice() == null) DeviceState.NoDevice
                else DeviceState.Error(tr("Verbindung zum Stick verloren. Stick ab- und wieder anstecken."))
            }
            withContext(Dispatchers.Main) { leaveReconnect() }
        }
    }

    /**
     * The end of a reconnect that opened the stick or the rtl_tcp connection: [onOpened] on the
     * main thread, or, when the attempt [self] was stopped meanwhile (a stop that ran on the main
     * thread before this), the device is closed again. Not cancellable: a cancelled switch to the
     * main thread would throw before either happened and leave the device open, and the next
     * connect would open the stick a second time.
     */
    private suspend fun handOver(self: Job, usbToo: Boolean) = withContext(NonCancellable + Dispatchers.Main) {
        if (self.isActive) {
            onOpened()
        } else {
            AppLog.i("Verbinden abgebrochen: geöffnetes Gerät wieder geschlossen")
            withContext(Dispatchers.IO) {
                Engine.close()
                if (usbToo) usb.close()
            }
        }
    }

    /**
     * The end of a reconnect that did not get the stick back (gave up, USB permission denied,
     * cancelled by the user): nothing is resumed, the service (wake lock, notification) and the
     * audio focus are let go.
     */
    private fun leaveReconnect() {
        pendingFunction = null
        resumeDab = null
        if (_function.value == Function.IDLE) {
            abandonFocus()
            stopRxService()
        }
        RadioService.refresh(app)
    }

    override fun onPermissionResult(granted: Boolean) {
        AppLog.i("USB-Erlaubnis: ${if (granted) "erteilt" else "verweigert"}")
        if (_source.value.network || _playback.value != null) return
        if (granted) {
            connect()
        } else {
            recoverJob?.cancel()
            _device.value = DeviceState.Error(tr("USB-Zugriff wurde verweigert"))
            leaveReconnect()
        }
    }

    override fun onDetached() {
        AppLog.w("Stick vom USB getrennt (Funktion ${_function.value})")
        if (_source.value.network || _playback.value != null) return  // not the stick in use
        val running = _function.value
        if (running != Function.IDLE || recoverJob?.isActive == true) {
            // wait a while for the stick to come back (loose plug, OTG adapter wobble)
            recover(tr("Stick wurde getrennt"), running)
        } else {
            _device.value = DeviceState.NoDevice
            // closing a stick that just vanished can block for a second: not on the main thread
            scope.launch(Dispatchers.IO) {
                Engine.close()
                usb.close()
            }
        }
    }

    override fun onAttached() {
        AppLog.i("Stick am USB erkannt")
        if (_source.value.network || _playback.value != null) return
        when {
            recoverJob?.isActive == true -> kick.trySend(Unit)
            _device.value !is DeviceState.Connected && _device.value != DeviceState.WaitingForPermission -> connect()
        }
    }

    /**
     * Returns true if the stick is ready. Otherwise remembers [f] and starts connecting; the
     * function is then started automatically once the stick is open.
     */
    private fun ensureDevice(f: Function): Boolean {
        _playback.value?.let { p ->
            if (p.function == f) return true
            // another function than the recorded one: back to the real stick
            pendingFunction = f
            stopPlayback()
            return false
        }
        // a park that is closing the connection right now finishes first, then netParked tells
        cancelPark()
        if (_device.value is DeviceState.Connected && !netParked) return true
        pendingFunction = f
        return connect()
    }

    /** Writes the current [Settings] to the engine. */
    private fun applySettings() {
        val s = _settings.value
        applyGain()
        Engine.setPpm(s.ppm)
        Engine.setBiasTee(s.biasTee)
        Engine.setDirectSampling(s.directSampling)
        Engine.setStereo(s.stereo)
        Engine.setDeemphasis(if (s.deemph75) 75f else 50f)
        Engine.setTunerFilter(s.tunerFilter || _focus.value)
        Engine.setSpurFilter(s.spurFilter)
        Engine.setVolume(1f) // no in-app volume: the phone buttons set the level
        Engine.setNoiseReduction(_analog.value.nr)
        Engine.setAfc(afcFor(_function.value))
    }

    /**
     * The AFC a function runs with, for its start and for every settings change while it runs:
     * off where the signal must stay where it is (VDL2, TETRA) or the decoder finds the carrier
     * itself (DCF77), always on for the sondes, the radio's switch otherwise.
     */
    private fun afcFor(f: Function): Boolean = when (f) {
        Function.VDL2, Function.TETRA, Function.TETRAPOL, Function.P25, Function.MPT1327, Function.DCF77 -> false
        Function.SONDE -> true
        else -> _analog.value.afc
    }

    /** Changes settings from the UI, stores them and applies them right away if connected. */
    fun updateSettings(transform: (Settings) -> Settings) {
        synchronized(calLock) {
            val old = _settings.value
            val s = transform(old)
            _settings.value = s
            if (s.ppm != old.ppm) {
                calibrator.reset()  // all values were measured against the old correction
                ppmChangedAt = System.currentTimeMillis()
                deviceKey?.let { prefs.setPpmFor(it, s.ppm) }
            }
            prefs.gain = s.gain
            prefs.ppm = s.ppm
            prefs.biasTee = s.biasTee
            prefs.directSampling = s.directSampling
            prefs.stereo = s.stereo
            prefs.deemphasis75 = s.deemph75
            prefs.tunerFilter = s.tunerFilter
            prefs.spurFilter = s.spurFilter
            prefs.gainMode = s.gainMode
            if (_device.value is DeviceState.Connected) applySettings()
        }
    }

    /**
     * Switches between the USB stick and an rtl_tcp server (or to another server address).
     * Closes the current device and connects to the new one; what was running continues there.
     */
    fun setSource(network: Boolean, host: String, port: Int) {
        val s = SourceConfig(network, host.trim(), port)
        prefs.networkSource = s.network
        prefs.netHost = s.host
        prefs.netPort = s.port
        AppLog.i("Stick-Anschluss: ${if (s.network) "Netzwerk ${s.address}" else "USB"}")
        val running = _function.value
        val previous = recoverJob
        previous?.cancel()
        cancelPark()
        pendingFunction = running.takeIf { it != Function.IDLE }
        if (running == Function.DAB) resumeDab = _dab.value.current
        switchTo(Function.IDLE)
        _source.value = s
        AppLog.serverHost = _source.value.host.trim('[', ']').ifBlank { null }
        scope.launch(Dispatchers.Main) {
            previous?.join()  // a cancelled attempt finishes (and closes) its open first
            withContext(Dispatchers.IO) {
                Engine.close()
                usb.close()
            }
            netParked = false
            _device.value = DeviceState.NoDevice
            connect()
        }
    }

    /**
     * Closes the rtl_tcp connection by hand (button "Trennen"), so another client can use the
     * server's stick. Reception stops; a later start or "Verbinden" connects again.
     */
    fun disconnectNet() {
        if (!_source.value.network) return
        AppLog.i("rtl_tcp: von Hand getrennt")
        val previous = recoverJob
        stop()
        previous?.cancel()
        cancelPark()
        scope.launch(Dispatchers.Main) {
            previous?.join()
            withContext(Dispatchers.IO) { Engine.close() }
            netParked = false
            _device.value = DeviceState.NoDevice
        }
    }

    // ------------------------------------------------------------------ recordings

    /** Records what is heard (radio, DAB+) as WAV; the name contains the station. */
    fun startAudioRecording(): Boolean {
        if (_rec.value.audio != null || !canSkip()) return false
        val f = RecordingStore.audioFile(app.filesDir, mediaTitle())
        if (!Engine.recordAudio(f.absolutePath)) return false
        AppLog.i("Tonaufnahme: ${f.name}")
        _rec.update { it.copy(audio = f, started = System.currentTimeMillis(), audioBytes = 0) }
        return true
    }

    // centre frequency and sample rate the raw recording's file name was made with
    @Volatile private var rawCenter = 0L
    @Volatile private var rawRate = 0

    /** Last function that received (stays after stop): the antenna calculator starts on its frequency. */
    @Volatile var lastFunction: Function = Function.RADIO
        private set

    /**
     * Frequency of the running (or last used) function for the antenna calculator, null where
     * there is none in its range (DCF77 at 77.5 kHz).
     */
    fun antennaFreq(): Long? = (if (_function.value != Function.IDLE) _function.value else lastFunction).let { f ->
        if (f == Function.DCF77) null else frequencyOf(f)
    }

    /** The frequency [f] receives on (or would, started now); shown above the digital decoders. */
    fun frequencyOf(f: Function): Long? = when (f) {
        Function.IDLE, Function.RADIO -> _analog.value.freq
        Function.DAB -> _dab.value.let { d -> (d.current?.channel ?: d.channel).let { ch -> DAB_CHANNELS.firstOrNull { it.first == ch }?.second } }
            ?: 202_928_000L
        Function.ISM -> _ismFreq.value
        Function.ADSB -> 1_090_000_000L
        Function.PAGER -> _pagerFreq.value
        Function.SSTV -> _sstvFreq.value
        Function.FAX -> FaxStations.dialHz(_faxFreq.value)
        Function.RTTY -> RttyStations.dialHz(_rtty.value.freq)
        Function.DCF77 -> DCF77_HZ
        Function.WXSAT -> wxTarget?.freq ?: 137_500_000L
        Function.LRPT -> wxTarget?.freq ?: 137_900_000L
        Function.AIS -> 162_000_000L
        Function.ACARS -> ACARS_CENTER_EU
        Function.APRS -> _aprsFreq.value
        Function.SONDE -> _sondeFreq.value
        Function.VDL2 -> _vdl2Freq.value
        Function.DIGIVOICE -> _voiceFreq.value
        Function.FT8 -> _ft8Freq.value
        Function.TETRA -> _tetraFreq.value
        Function.TETRAPOL -> _tetrapolFreq.value
        Function.P25 -> _p25Freq.value
        Function.MPT1327 -> _mpt1327Freq.value
    }

    /** Records the raw samples of the running function (cu8 with metadata in the file name). */
    fun startRawRecording(): Boolean {
        val f = _function.value
        if (_rec.value.raw != null || f == Function.IDLE || _playback.value != null) return false
        val tuned = when (f) {
            Function.RADIO -> _analog.value.freq
            Function.PAGER -> _pagerFreq.value
            Function.APRS -> _aprsFreq.value
            Function.SONDE -> _sondeFreq.value
            Function.VDL2 -> _vdl2Freq.value
            Function.TETRA -> _tetraFreq.value
            Function.TETRAPOL -> _tetrapolFreq.value
            Function.P25 -> _p25Freq.value
            Function.MPT1327 -> _mpt1327Freq.value
            Function.DIGIVOICE -> _voiceFreq.value
            Function.FT8 -> _ft8Freq.value
            Function.ISM -> _ismFreq.value
            else -> Engine.centerFrequency()
        }
        rawCenter = Engine.centerFrequency()
        rawRate = Engine.sampleRate()
        val file = RecordingStore.rawFile(app.filesDir, f, rawCenter, rawRate, tuned)
        if (!Engine.recordIq(file.absolutePath)) return false
        AppLog.i("Rohsignal-Aufnahme: ${file.name}")
        _rec.update { it.copy(raw = file, started = if (it.audio == null) System.currentTimeMillis() else it.started, rawBytes = 0) }
        return true
    }

    /** Ends the WAV recording. */
    fun stopAudioRecording() {
        if (_rec.value.audio == null) return
        Engine.recordAudio(null)
        _rec.update { it.copy(audio = null) }
    }

    /** Ends the raw I/Q recording. */
    fun stopRawRecording() {
        if (_rec.value.raw == null) return
        Engine.recordIq(null)
        _rec.update { it.copy(raw = null) }
    }

    /** Ends all running recordings (function change, stick lost). */
    fun stopRecordings() {
        stopAudioRecording()
        stopRawRecording()
    }

    /**
     * Plays a raw recording instead of the stick and starts the function it was made with.
     * Starting another function (or [stopPlayback]) goes back to the real stick.
     */
    fun playRecording(r: Recording) {
        val f = r.function ?: return
        if (!r.playable) return
        val previous = recoverJob
        previous?.cancel()
        cancelPark()
        pendingFunction = null
        switchTo(Function.IDLE)
        scope.launch(Dispatchers.Main) {
            previous?.join()  // a cancelled attempt finishes (and closes) its open first
            val res = withContext(Dispatchers.IO) {
                Engine.close()
                usb.close()
                Engine.openFile(r.file.absolutePath, r.sampleRate, r.centerHz)
            }
            if (res != 0) {
                _device.value = DeviceState.Error(tr("Aufnahme {0} lässt sich nicht abspielen", r.file.name))
                return@launch
            }
            AppLog.i("Wiedergabe: ${r.file.name}")
            deviceKey = null  // a recording keeps the error of the stick it was made with
            syncManualSpurs()  // so the lines marked on the previous stick are taken out of the engine
            loadFactoryCal()   // and its factory calibration: a recording has none
            netParked = false
            _playback.value = r
            _playbackProgress.value = 0f
            _device.value = DeviceState.Connected(Engine.info(), emptyList())
            when (f) {
                Function.RADIO -> {
                    _analog.update { it.copy(freq = r.tunedHz) }
                    startRadio()
                }
                Function.ISM -> {
                    _ismFreq.value = r.centerHz
                    startIsm()
                }
                Function.PAGER -> {
                    _pagerFreq.value = r.tunedHz
                    startPager()
                }
                Function.ADSB -> startAdsb()
                Function.AIS -> startAis()
                Function.ACARS -> startAcars()
                Function.APRS -> {
                    _aprsFreq.value = r.tunedHz
                    startAprs()
                }
                Function.SONDE -> {
                    _sondeFreq.value = r.tunedHz
                    startSonde()
                }
                Function.VDL2 -> {
                    _vdl2Freq.value = r.tunedHz
                    startVdl2()
                }
                Function.DIGIVOICE -> {
                    _voiceFreq.value = r.tunedHz
                    startDigitalVoice()
                }
                else -> {}
            }
        }
    }

    /** Ends playback and reconnects the real stick (USB or network). */
    fun stopPlayback() {
        if (_playback.value == null) return
        AppLog.i("Wiedergabe beendet")
        val resume = pendingFunction
        switchTo(Function.IDLE)
        _playback.value = null
        pendingFunction = resume
        scope.launch(Dispatchers.Main) {
            withContext(Dispatchers.IO) { Engine.close() }
            _device.value = DeviceState.NoDevice
            connect()
        }
    }

    // ------------------------------------------------------------------ common

    /**
     * Changes the active function: stops the runner of the old one, sets the engine mode
     * (sample rate) for the new one, takes or releases audio focus and keeps the foreground
     * service running while anything receives. [keepService] is used during a reconnect.
     */
    private fun switchTo(f: Function, keepService: Boolean = false) {
        // a function asked for during the factory calibration ends it first (it holds the stick)
        if (f != Function.IDLE) cancelFactoryCal(wait = true)
        if (_function.value == f) return
        // leave the old function
        if (_function.value == Function.RADIO) {
            scanner.stop()
            // the Morse decoder belongs to the radio: DCF77 uses the same CW receiver
            if (Engine.loaded) Engine.setCwDecoder(false)
        }
        when (_function.value) {
            Function.DAB -> {
                dabJob?.cancel()
                dabStateJob?.cancel()
                lastSlideId = -1  // the same slide on the next start is shown again
                _dab.update {
                    it.copy(
                        scanning = false, current = null, status = "", dls = "", slide = null,
                        channel = "", services = emptyList(), ensemble = "", sync = false, signal = -1,
                    )
                }
            }
            Function.ISM -> rtl433.stop()
            Function.ADSB -> adsb.stop()
            Function.PAGER -> {
                pager.stop()
                _pagerChannels.value = emptyList()
                Engine.setAudioMuted(false)
            }
            Function.SSTV -> {
                sstv.stop()
                Engine.setAudioMuted(false)
            }
            Function.FT8 -> {
                ft8.stop()
                Engine.setAudioMuted(false)
            }
            Function.FAX -> {
                fax.stop()
                Engine.setAudioMuted(false)
            }
            Function.RTTY -> {
                rtty.stop()
                Engine.setAudioMuted(false)
            }
            Function.DCF77 -> {
                dcf77.stop()
                Engine.setAudioMuted(false)
                Engine.setAfc(_analog.value.afc)  // was switched off for the decoder
            }
            Function.WXSAT -> {
                apt.stop()
                Engine.setAudioMuted(false)
                wxStopJob?.cancel()
            }
            Function.LRPT -> {
                lrpt.stop()
                wxStopJob?.cancel()
            }
            Function.AIS -> ais.stop()
            Function.ACARS -> acars.stop()
            Function.APRS -> {
                aprs.stop()
                Engine.setAudioMuted(false)
            }
            Function.SONDE -> {
                sondeScanner.stop()
                sonde.stop()
                Engine.setAfc(_analog.value.afc)  // was on for the sonde
                Engine.setAudioMuted(false)
            }
            Function.DIGIVOICE -> {
                voiceScanner.stop()
                voice.stop()
            }
            Function.VDL2 -> {
                vdl2.stop()
                Engine.setAudioMuted(false)
                Engine.setAfc(_analog.value.afc)  // was switched off for the PSK signal
            }
            Function.TETRA -> {
                tetraSearch?.cancel()
                tetraSearch = null
                _tetraSearching.value = false
                syncTunerWhole()
                tetra.stop()
                Engine.setAudioMuted(false)
                Engine.setAfc(_analog.value.afc)
            }
            Function.TETRAPOL -> {
                tetrapolSearch?.cancel()
                tetrapolSearch = null
                _tetrapolSearching.value = false
                syncTunerWhole()
                tetrapol.stop()
                Engine.setAudioMuted(false)
                Engine.setAfc(_analog.value.afc)
            }
            Function.P25 -> {
                p25Search?.cancel()
                p25Search = null
                _p25Searching.value = false
                syncTunerWhole()
                p25.stop()
                Engine.setAudioMuted(false)
                Engine.setAfc(_analog.value.afc)
            }
            Function.MPT1327 -> {
                mpt1327.stop()
                Engine.setAudioMuted(false)
                Engine.setAfc(_analog.value.afc)
            }
            else -> {}
        }
        stopRecordings()  // the sample rate changes, a raw recording would become unusable
        syncTunerWhole()  // the old function's scans and searches are over: the next one starts with its own width
        AppLog.i("Funktion ${_function.value} -> $f")
        _function.value = f
        if (f != Function.IDLE) lastFunction = f
        applyToneSignals()  // after the function is set: a late start of the radio's decoders then sees it
        _snr.value = null  // the poll loop fills it again for the new function
        applyGain()
        snrHold.clear()
        Engine.setAnalogNarrow(false, false)  // full input unless DMR/dPMR asks for less
        if (Engine.loaded) Engine.setToneSquelch(0, 0)  // tone squelch only in the radio
        Engine.setMode(
            when (f) {
                Function.IDLE -> NativeSdr.MODE_IDLE
                Function.RADIO -> NativeSdr.MODE_ANALOG
                Function.DAB -> NativeSdr.MODE_DAB
                Function.ISM -> NativeSdr.MODE_ISM
                Function.ADSB -> NativeSdr.MODE_ADSB
                Function.PAGER -> NativeSdr.MODE_ANALOG
                Function.SSTV -> NativeSdr.MODE_ANALOG
                Function.FAX -> NativeSdr.MODE_ANALOG
                Function.RTTY -> NativeSdr.MODE_ANALOG
                Function.DCF77 -> NativeSdr.MODE_ANALOG
                Function.WXSAT -> NativeSdr.MODE_ANALOG
                Function.LRPT -> NativeSdr.MODE_ISM  // raw 250 kS/s I/Q into a FIFO
                Function.AIS -> NativeSdr.MODE_AIS
                Function.ACARS -> NativeSdr.MODE_ACARS
                Function.APRS -> NativeSdr.MODE_ANALOG
                Function.SONDE -> NativeSdr.MODE_ANALOG
                Function.VDL2 -> NativeSdr.MODE_ANALOG
                Function.DIGIVOICE -> NativeSdr.MODE_ANALOG
                Function.FT8 -> NativeSdr.MODE_ANALOG
                Function.TETRA -> NativeSdr.MODE_ANALOG
                Function.TETRAPOL -> NativeSdr.MODE_ANALOG
                Function.P25 -> NativeSdr.MODE_ANALOG
                Function.MPT1327 -> NativeSdr.MODE_ANALOG
            },
        )
        if (f == Function.IDLE) {
            pollJob?.cancel()
            _netLink.value = null
            _tunerFilter.value = null
            _playsSound.value = false
            if (!keepService) {
                abandonFocus()
                stopRxService()
                scheduleNetPark()
            }
        } else {
            parkJob?.cancel()
            updateFocus()
            startPolling()
            // after a reconnect in the background the service is still running; starting it again
            // from the background is not allowed on Android 12+
            // "started" is what this object asked for, not the service's own flag: that turns false
            // only in onDestroy, a main-loop turn after stopService(), so a start in the same turn
            // as a stop would have started nothing
            if (!serviceWanted) {
                serviceWanted = true
                runCatching { ContextCompat.startForegroundService(app, Intent(app, RadioService::class.java)) }
                    .onFailure {
                        serviceWanted = false
                        AppLog.w("Hintergrunddienst nicht startbar (${it.javaClass.simpleName}): Empfang läuft ohne Benachrichtigung und kann von Android beendet werden")
                    }
            }
        }
        RadioService.refresh(app)
    }

    private var serviceWanted = false

    private fun stopRxService() {
        serviceWanted = false
        app.stopService(Intent(app, RadioService::class.java))
    }

    /**
     * rtl_tcp streams even while nothing receives (at least 4 Mbit/s). After a short idle time the
     * connection is closed; the device stays shown as connected and is reopened by [ensureDevice].
     */
    private fun scheduleNetPark() {
        parkJob?.cancel()
        if (!_source.value.network || _playback.value != null) return
        parkJob = scope.launch {
            delay(NET_PARK_MS)
            withContext(Dispatchers.IO) {
                synchronized(parkLock) {
                    // cancelled by a start (under the same lock): leave the connection alone
                    if (isActive && _function.value == Function.IDLE && _device.value is DeviceState.Connected && recoverJob?.isActive != true) {
                        Engine.close()
                        netParked = true
                        AppLog.i("rtl_tcp: Verbindung im Leerlauf getrennt")
                    }
                }
            }
        }
    }

    /**
     * Cancels the idle park under its lock: a park that is closing the connection right now
     * finishes first (and sets netParked), one that has not started does nothing. Every path that
     * closes or reopens the device itself (start, reconnect, source change, playback) goes
     * through here, so the connection is never closed from two threads at once and a stale
     * "parked" flag is not left on a fresh connection.
     */
    private fun cancelPark() = synchronized(parkLock) { parkJob?.cancel() }

    /** Stops reception (also cancels a running reconnect). */
    fun stop() {
        // a start that waits for the stick is called off too
        pendingFunction = null
        resumeDab = null
        pendingDabScan = false
        if (recoverJob?.isActive == true) {
            recoverJob?.cancel()
            _device.value = if (!_source.value.network && usb.findDevice() == null) DeviceState.NoDevice
            else DeviceState.Error(tr("Verbinden abgebrochen"))
            switchTo(Function.IDLE)
            leaveReconnect()
            return
        }
        switchTo(Function.IDLE)
    }

    /** Every 150 ms: stall/lost check (-> reconnect), signal level and RDS for the UI. */
    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var rateT = System.currentTimeMillis()
            var rateBytes = Engine.netBytes()
            var slowSince = 0L
            while (isActive) {
                try {
                    val now = System.currentTimeMillis()
                    if (_rec.value.audio != null || _rec.value.raw != null) {
                        val b = Engine.recordBytes()
                        _rec.update { it.copy(audioBytes = b[0], rawBytes = b[1], dropped = b[2]) }
                    }
                    if (_playback.value != null) _playbackProgress.value = Engine.playbackProgress()
                // the file name holds centre frequency and rate: a retune (scanner, other channel,
                // tuning outside the window) or a new rate ends the recording, else playback
                // would tune to the wrong place
                if (_rec.value.raw != null && (Engine.centerFrequency() != rawCenter || Engine.sampleRate() != rawRate)) {
                    AppLog.i("Rohsignal-Aufnahme beendet: Mitte oder Abtastrate geändert")
                    withContext(Dispatchers.Main) { stopRawRecording() }
                }
                    // network: measured data rate against what the mode needs, once per second
                    if (_source.value.network && now - rateT >= 1000) {
                        val b = Engine.netBytes()
                        val mbit = ((b - rateBytes) * 8.0 / (now - rateT) / 1000.0).toFloat()
                        val needed = Engine.sampleRate() * 16f / 1e6f
                        slowSince = if (mbit < needed * 0.9f) (if (slowSince == 0L) now else slowSince) else 0L
                        val slow = slowSince != 0L && now - slowSince >= 3000
                        if (slow && _netLink.value?.slow != true) AppLog.w("rtl_tcp zu langsam: %.1f von %.1f Mbit/s".format(java.util.Locale.US, mbit, needed))
                        _netLink.value = NetLink(mbit, needed, slow)
                        rateT = now
                        rateBytes = b
                    }
                    val stalled = Engine.msSinceData() > STALL_MS
                    val lost = Engine.isLost()
                    if (Engine.isStreamError() || stalled || lost) {
                        val net = _source.value.network
                        val why = when {
                            net && stalled -> tr("Server liefert keine Daten")
                            net -> tr("Netzwerkverbindung unterbrochen")
                            Engine.isStreamError() -> tr("USB-Übertragung gestört")
                            stalled -> tr("Stick liefert keine Daten")
                            else -> tr("Stick antwortet nicht")
                        }
                        withContext(Dispatchers.Main) { recover(why, _function.value) }
                        break
                    }
                    val ov = Engine.overruns()
                    if (ov > lastOverruns && System.currentTimeMillis() - lastOverrunLog > 10_000) {
                        AppLog.w("Verarbeitung zu langsam: ${ov / 1024} KB verworfen")
                        lastOverruns = ov
                        lastOverrunLog = System.currentTimeMillis()
                    }
                    if (_function.value == Function.RADIO || _function.value == Function.PAGER || _function.value == Function.SSTV || _function.value == Function.FAX || _function.value == Function.RTTY || _function.value == Function.WXSAT || _function.value == Function.DIGIVOICE) {
                        val afc = Engine.afcHz()
                        val wfm = if (_analog.value.demod == Demod.WFM) Engine.wfmStatus() else null
                        _signal.value = SignalState(
                            Engine.signalDb(), Engine.stereoLocked(), Engine.squelchOpen(), afc,
                            wfmWidth = wfm?.get(0)?.toInt() ?: 0, stereoShare = wfm?.get(1) ?: 1f,
                        )
                        if (_function.value == Function.RADIO) trackPpm(afc, _signal.value.squelchOpen)
                        if (_function.value == Function.RADIO && _analog.value.demod == Demod.CW && _cw.value.on) {
                            val more = Engine.cwPoll()
                            val wpm = Engine.cwWpm()
                            _cw.update { it.append(more, wpm) }
                        }
                        if (_function.value == Function.RADIO && _analog.value.demod == Demod.NFM) {
                            val h = Engine.toneHeard()
                            val heard = ToneHeard(h[0], h[1])
                            if (heard != _toneHeard.value) _toneHeard.value = heard
                        } else if (_toneHeard.value != ToneHeard()) _toneHeard.value = ToneHeard()
                        if (wfm != null && wfm[6].toInt() != wfmSeq) {
                            wfmSeq = wfm[6].toInt()
                            if (_function.value == Function.RADIO) calibrateFm(wfm[5])
                        }
                    }
                    updateTunerFilter()
                    _snr.value = currentSnr()
                    tickAutoGain()
                    val rdsNow = if (_function.value == Function.RADIO && _analog.value.demod == Demod.WFM) RdsState.parse(Engine.rdsInfo()) else RdsState()
                    // status line for the error report: only while UKW plays, every 5 minutes, no radio text
                    if (_function.value == Function.RADIO && _analog.value.demod == Demod.WFM && rdsNow.groupsLogDue())
                        AppLog.i("RDS ${formatMhz(_analog.value.freq)}: Pegel=${_signal.value.db.toInt()} dB stereo=${_signal.value.stereo} sync=${rdsNow.synced} Qualität=${(rdsNow.quality * 100).toInt()}% Blöcke=${rdsNow.goodBlocks}/${rdsNow.blocks} PI=${rdsNow.pi}")
                    // station name / radio text on the lock screen
                    val textChanged = rdsNow.ps != _rds.value.ps || rdsNow.rt != _rds.value.rt
                    if (rdsNow != _rds.value) {
                        if (rdsNow.ps.isNotEmpty() && rdsNow.ps != _rds.value.ps) AppLog.i("RDS ${formatMhz(_analog.value.freq)}: ${rdsNow.ps}")
                        _rds.value = rdsNow
                    }
                    if (textChanged) RadioService.refresh(app)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    loopError("Abfrage", e)  // one bad round must not end the loop
                }
                delay(150)
            }
        }
    }

    /**
     * SNR for the title bar: the analog receiver measures every function that runs through it,
     * DAB+ takes welle.io's value while in sync, ADS-B the mean message level over the noise floor. Rounded to 1 dB so the flow does not fire on noise.
     */
    private fun currentSnr(): Float? = when (_function.value) {
        Function.RADIO, Function.PAGER, Function.SSTV, Function.FAX, Function.RTTY, Function.DCF77, Function.WXSAT, Function.APRS, Function.SONDE,
        Function.VDL2, Function.DIGIVOICE, Function.FT8, Function.TETRA, Function.TETRAPOL, Function.P25, Function.MPT1327 -> Engine.channelSnr().takeIf { !it.isNaN() }
        Function.DAB -> _dab.value.takeIf { it.sync }?.snr
        Function.ADSB -> adsb.snr.value?.toFloat()
        // no channel measurement of their own: the strongest line of the spectrum over its noise floor
        Function.ISM, Function.AIS, Function.ACARS, Function.LRPT -> spectrumSnr()
        else -> null
    }?.let { Math.round(it.coerceIn(0f, 60f)).toFloat() }

    private val snrSpec = FloatArray(NativeSdr.SPECTRUM_BINS)
    private var snrFrame = 0
    private val snrHold = ArrayDeque<Pair<Long, Float>>()

    /**
     * SNR from the spectrum: highest bin over the median (noise floor) of the inner 80 % of the
     * band, without the bins at the stick's centre (DC). Bursts (433 MHz, AIS) are held for 3 s.
     */
    private fun spectrumSnr(): Float? {
        val id = Engine.peekSpectrum(snrSpec)
        val now = System.currentTimeMillis()
        if (id != 0 && id != snrFrame) {
            snrFrame = id
            val n = snrSpec.size
            // inside the tuner filter only (outside it the filter has taken the noise away), and
            // without the stick's DC spike in the centre bins
            val tf = _tunerFilter.value
            val rate = Engine.sampleRate()
            val half = if (tf?.state == 1 && rate > 0) minOf(n * 4 / 10, (n * 0.45 * tf.widthHz / rate).toInt()) else n * 4 / 10
            val bins = (n / 2 - half until n / 2 + half).filter { kotlin.math.abs(it - n / 2) > 2 }.map { snrSpec[it] }
            if (bins.isNotEmpty()) {
                val floor = bins.sorted()[bins.size / 2]
                snrHold.addLast(now to (bins.max() - floor))
            }
        }
        while (snrHold.isNotEmpty() && now - snrHold.first().first > 3_000) snrHold.removeFirst()
        return snrHold.maxOfOrNull { it.second }
    }

    /**
     * The whole band for the tuner filter while a scanner or a search measures or hops across it:
     * the scanners, and the TETRA, Tetrapol and P25 searches (their range is the band or more, so no
     * write per hop). Before a scanner starts this is set at once ([starting]), so its first
     * measurement already has it; when a scan or search ends it is taken back at once, and the poll
     * loop takes it back when a scan has ended by itself.
     */
    private fun syncTunerWhole(starting: Boolean = false) = synchronized(wholeLock) {
        if (starting) scanStarting = true
        if (!Engine.loaded) return@synchronized
        Engine.setTunerFilterWhole(
            scanStarting || scanner.running || sondeScanner.running || voiceScanner.running ||
                _tetraSearching.value || _tetrapolSearching.value || _p25Searching.value,
        )
    }

    /** Runs a scanner's [start] with the whole band already set for the tuner filter. */
    private fun startScanWhole(start: () -> Unit) {
        syncTunerWhole(starting = true)
        try { start() } finally { synchronized(wholeLock) { scanStarting = false } }
    }

    /** From the poll loop: the scanners' whole band, and what the engine has set, for the screen and the gain control. */
    private fun updateTunerFilter() {
        syncTunerWhole()
        val t = Engine.tunerFilter()
        val v = TunerFilter(t.getOrElse(0) { 0 }, t.getOrElse(1) { 0 })
        if (v != _tunerFilter.value) {
            if (v.state >= 0 && v.widthHz != _tunerFilter.value?.widthHz)
                AppLog.i("Tunerfilter ${v.widthHz / 1000} kHz (${if (v.state == 1) "eng" else "automatisch"})")
            _tunerFilter.value = v
        }
    }

    /** Short text for the notification. */
    fun nowPlaying(): String = if (_device.value is DeviceState.Reconnecting) tr("Verbinde neu mit dem Stick …") else when (_function.value) {
        Function.RADIO -> "${_analog.value.demod.label} · ${formatMhz(_analog.value.freq)}"
        Function.DAB -> _dab.value.current?.let { "DAB+ · ${it.label}" } ?: "DAB+"
        Function.ISM -> (if (_ismAnalyze.value) tr("Signalanalyse · ") else tr("Sensoren · ")) + formatMhz(_ismFreq.value, 2)
        Function.ADSB -> "ADS-B · ${countOf(adsb.aircraft.value.count { !it.stale }, tr("Flugzeug"), tr("Flugzeuge"))}"
        Function.PAGER -> tr("Pager · {0}", formatMhz(_pagerFreq.value, 4))
        Function.SSTV -> "SSTV · ${formatFreq(_sstvFreq.value)}"
        Function.FAX -> tr("Wetterfax · {0}", formatFreq(_faxFreq.value))
        Function.RTTY -> "RTTY · ${formatFreq(_rtty.value.freq)}"
        Function.DCF77 -> tr("Zeitzeichen DCF77")
        Function.WXSAT -> tr("Wettersatellit · {0} · {1}", wxTarget?.name ?: "", countOf(apt.lines.value, tr("Zeile"), tr("Zeilen")))
        Function.LRPT -> tr("Meteor LRPT · {0}", wxTarget?.name ?: "")
        Function.AIS -> "AIS · ${countOf(ais.ships.value.size, tr("Schiff"), tr("Schiffe"))}"
        Function.ACARS -> "ACARS · ${countOf(acars.messages.value.size, tr("Nachricht"), tr("Nachrichten"))}"
        Function.APRS -> "APRS · ${countOf(aprs.stations.value.size, tr("Station"), tr("Stationen"))}"
        Function.SONDE -> tr("Radiosonde · {0}", formatMhz(_sondeFreq.value, 3))
        Function.VDL2 -> "VDL2 · ${countOf(vdl2.messages.value.size, tr("Nachricht"), tr("Nachrichten"))}"
        Function.DIGIVOICE -> "${_voiceMode.value.label} · ${formatMhz(_voiceFreq.value, 4)}"
        Function.FT8 -> "${_ft8Mode.value.label} · ${formatFreq(_ft8Freq.value)}"
        Function.TETRA -> "TETRA · ${formatMhz(_tetraFreq.value, 4)}"
        Function.TETRAPOL -> "Tetrapol · ${formatMhz(_tetrapolFreq.value, 4)}"
        Function.P25 -> "P25 · ${formatMhz(_p25Freq.value, 4)}"
        Function.MPT1327 -> "MPT1327 · ${formatMhz(_mpt1327Freq.value, 4)}"
        Function.IDLE -> tr("Gestoppt")
    }

    /** Radio and DAB+ have stations to step through (lock screen, headset, car buttons). */
    fun canSkip(): Boolean = _function.value == Function.RADIO || _function.value == Function.DAB

    /** Lock screen title: station name (RDS, memory, DAB) or what is running. */
    fun mediaTitle(): String = when (_function.value) {
        Function.RADIO -> {
            val a = _analog.value
            _rds.value.ps.trim().ifEmpty { null }
                ?: _memories.value.firstOrNull { it.freq == a.freq }?.name
                ?: formatMhz(a.freq)
        }
        Function.DAB -> _dab.value.current?.label ?: "DAB+"
        else -> nowPlaying()
    }

    /** Second line: radio text / DAB text, or mode and frequency. */
    fun mediaSubtitle(): String = when (_function.value) {
        Function.RADIO -> _rds.value.rt.trim().ifEmpty { "${_analog.value.demod.label} · ${formatMhz(_analog.value.freq)}" }
        Function.DAB -> _dab.value.dls.trim().ifEmpty { "DAB+" }
        else -> "Pocket Spectra"
    }

    /**
     * Next / previous station. Radio: through the stored channels (sorted by frequency), without
     * any stored: one tuning step. DAB+: through the favourites, without any: all stations.
     */
    fun skipStation(dir: Int) {
        when (_function.value) {
            Function.RADIO -> {
                val a = _analog.value
                val mem = _memories.value.sortedBy { it.freq }
                if (mem.isEmpty()) {
                    tuneBy(dir.toLong() * a.step)
                } else {
                    val next = if (dir > 0) mem.firstOrNull { it.freq > a.freq } ?: mem.first()
                    else mem.lastOrNull { it.freq < a.freq } ?: mem.last()
                    tuneMemory(next)
                }
            }
            Function.DAB -> {
                val d = _dab.value
                val list = d.stations.filter { it.sid in d.favorites }.ifEmpty { d.stations }
                if (list.isEmpty()) return
                val i = list.indexOfFirst { it.sid == d.current?.sid }
                dabPlay(list[Math.floorMod(i + dir, list.size)])
            }
            else -> {}
        }
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ audio focus

    /**
     * Audio focus for radio and DAB: a call or navigation prompt lowers the volume, another
     * music app taking over stops reception.
     */
    private fun requestFocus() {
        if (focusRequest != null) return
        lateinit var req: AudioFocusRequest
        req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            // during a call the request waits for the call to end instead of failing
            .setAcceptsDelayedFocusGain(true)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> scope.launch(Dispatchers.Main) {
                        val f = _function.value
                        if (playsAudio(f)) {
                            stop()
                        } else if (focusRequest === req) {
                            // a data function with "listen" on keeps receiving, silent; the request
                            // is given up so the next start or listen switch asks for it again
                            audioManager.abandonAudioFocusRequest(req)
                            focusRequest = null
                            Engine.setVolume(0f)
                        }
                    }
                    // phone call, voice assistant: silent until it is over
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> Engine.setVolume(0f)
                    // navigation prompt: quieter underneath
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> Engine.setVolume(0.2f)
                    AudioManager.AUDIOFOCUS_GAIN -> Engine.setVolume(1f)
                }
            }
            .build()
        when (audioManager.requestAudioFocus(req)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                focusRequest = req
                // a loss under the previous request (call, then stop) left the volume at 0 or
                // ducked, and a new request gets no callback when it is granted
                Engine.setVolume(1f)
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                // a call is going on: silent until Android grants the focus (AUDIOFOCUS_GAIN)
                focusRequest = req
                Engine.setVolume(0f)
            }
            // not held: no loss will ever be reported for it; the next start asks again. The
            // volume stays as it is: never turned up while the focus was refused
            else -> AppLog.w("Audiofokus nicht erhalten")
        }
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        if (Engine.loaded) Engine.setVolume(1f)  // no callback comes any more to undo a loss
    }

    // ------------------------------------------------------------------ analog radio

    /** Starts the analog radio with the last frequency and mode. */
    fun startRadio() {
        if (!ensureDevice(Function.RADIO)) return
        switchTo(Function.RADIO)
        val a = _analog.value
        Engine.setAudioMuted(false)  // nothing a data function or a scan left behind
        Engine.setDemod(a.demod.id, a.bandwidth)
        Engine.setSquelch(a.squelch)
        // noise reduction and AFC may have been changed while another function was running
        Engine.setNoiseReduction(a.nr)
        Engine.setAfc(a.afc)
        Engine.setCwDecoder(_cw.value.on)
        applyTone()
        Engine.setAnalogNarrow(narrowInput(), true)
        tune(a.freq)
    }

    /** Switches between "Fokus" and the whole spectrum ([focus]); takes effect at once. */
    fun setFocus(on: Boolean) {
        if (on == _focus.value) return
        prefs.focus = on
        _focus.value = on
        AppLog.i(if (on) "Fokus: nur das eingestellte Signal" else "Fokus aus: ganzes Spektrum")
        if (!Engine.loaded) return
        Engine.setTunerFilter(_settings.value.tunerFilter || on)
        applyFocusInput()
    }

    /** Whether the running function takes the narrow input now (Fokus; never while the radio scans or in WFM). */
    private fun narrowInput(scanEnded: Boolean = false): Boolean = _focus.value && when (_function.value) {
        Function.RADIO -> _analog.value.demod != Demod.WFM && (scanEnded || !scanner.running)
        Function.PAGER -> !_pagerWide.value  // wideband needs the whole band
        else -> false
    }

    /** Puts the radio or the pager on the input [narrowInput] asks for and retunes it there. */
    private fun applyFocusInput(scanEnded: Boolean = false) {
        val hz = when (_function.value) {
            Function.RADIO -> _analog.value.freq
            Function.PAGER -> _pagerFreq.value
            else -> return
        }
        val narrow = narrowInput(scanEnded)
        if (Engine.sampleRate() < 1_000_000 == narrow) return
        Engine.setAnalogNarrow(narrow, true)
        val center = Engine.analogTune(hz)
        _analog.update { it.copy(center = center, sampleRate = Engine.sampleRate()) }
    }

    /** Squelch type of the radio (NFM: noise, CTCSS tone or DCS code). */
    fun setTone(t: ToneSetting) {
        prefs.toneMode = t.mode
        prefs.toneCtcss = t.ctcss
        prefs.toneDcs = t.dcs
        _tone.value = t
        applyTone()
    }

    /** Tone signalling decoders of the radio (NFM): the chosen systems, empty = off. */
    fun setToneSystems(s: Set<ToneSystem>) {
        prefs.toneSystems = s
        _toneSystems.value = s
        applyToneSignals()
    }

    /** Deletes the list of decoded tone sequences. */
    fun clearToneLog() = toneSignals.clear()

    private val toneLock = Any()
    private var toneJob: Job? = null  // under toneLock
    private var toneJobSets: Set<ToneSystem>? = null  // what a scanner start on its way decodes, under toneLock
    /** Counts the stops: a start on its way that sees another value is thrown away (ToneSignalRunner.start). */
    @Volatile private var toneGen = 0
    /** The channel the scanner listens to now, null while it looks for the next one (or does not run). */
    @Volatile private var scanToneHz: Long? = null
    /** Wait before the decoders start on a frequency tuned by hand ([TONE_RESTART_MS]; tests make it long). */
    @Volatile internal var toneRestartMs = TONE_RESTART_MS

    /** Whether the tone decoders belong on now: the radio receives NFM and systems are chosen. */
    private fun toneWanted() = _function.value == Function.RADIO && _analog.value.demod == Demod.NFM && _toneSystems.value.isNotEmpty() && Engine.loaded

    /**
     * Runs the tone signalling decoders while the radio receives NFM with systems chosen, and stops
     * them otherwise. A new frequency (or choice) stops them at once and starts them anew once it
     * has stayed for [TONE_RESTART_MS]: a sequence is never put down for the wrong channel, and
     * turning the knob does not start a process per step. While the scanner runs it has its own
     * way, see [scanToneSignals]: [_analog]'s frequency is then only the channel heard last.
     */
    private fun applyToneSignals() = synchronized(toneLock) {
        if (!this::toneSignals.isInitialized) return@synchronized
        if (!toneWanted()) {
            stopToneSignals()
            return@synchronized
        }
        if (scanner.running) {
            scanToneSignals(scanToneHz)
            return@synchronized
        }
        val sets = _toneSystems.value
        val f = _analog.value.freq
        if (toneSignals.isRunning(f, sets)) return@synchronized
        stopToneSignals()
        val g = toneGen
        toneJob = scope.launch {
            delay(toneRestartMs)
            // asked again under the runner's lock: a stop or a change meanwhile throws the start away
            toneSignals.start(sets, f) { toneGen == g && toneWanted() && _analog.value.freq == f && _toneSystems.value == sets }
        }
    }

    /**
     * The scanner: the decoders keep running from channel to channel and their lines are put down
     * for the channel it listens to ([hz]), or dropped while it looks for the next one (null). On a
     * channel they start at once, without the wait of [applyToneSignals]: the scanner has already
     * waited for the carrier, and a five-tone call at the start of a transmission is short.
     */
    private fun scanToneSignals(hz: Long?) = synchronized(toneLock) {
        scanToneHz = hz
        if (!this::toneSignals.isInitialized) return@synchronized
        if (!toneWanted()) {
            stopToneSignals()
            return@synchronized
        }
        val sets = _toneSystems.value
        if (toneSignals.runningSystems() == sets || (toneJob?.isActive == true && toneJobSets == sets)) {
            toneSignals.relabel(hz)  // a start on its way keeps this label
            return@synchronized
        }
        stopToneSignals()
        if (hz == null) return@synchronized  // nothing to start between two channels
        toneSignals.relabel(hz)
        val g = toneGen
        toneJobSets = sets
        toneJob = scope.launch { toneSignals.start(sets, null) { toneGen == g && toneWanted() && _toneSystems.value == sets } }
    }

    /** Ends the tone decoders and a start that is still on its way; the next [applyToneSignals] starts them again. */
    private fun stopToneSignals() = synchronized(toneLock) {
        toneGen++  // before the runner's lock: a start that has passed its wait sees it there
        toneJob?.cancel()
        toneJob = null
        toneJobSets = null
        if (this::toneSignals.isInitialized) toneSignals.stop()
    }

    private fun applyTone() {
        if (!Engine.loaded) return
        val t = _tone.value
        val on = _function.value == Function.RADIO
        Engine.setToneSquelch(if (on) t.mode else 0, if (t.mode == 1) t.ctcss else t.dcs)
    }

    /**
     * True if the stick can receive below 24 MHz (RTL-SDR Blog V4, or V3 with direct sampling).
     * rtl_tcp does not send the stick name: there an R828D tuner is taken as V4.
     */
    val hfCapable: Boolean
        get() = _settings.value.directSampling ||
            (_device.value as? DeviceState.Connected)?.info?.let {
                it.contains("V4") || (_source.value.network && it.contains("R828D"))
            } == true

    /** Tunes the radio (stops a running scan). */
    fun tune(hz: Long) {
        if (scanner.running) scanner.stop()
        tuneInternal(hz)
    }

    private fun tuneInternal(hz: Long) {
        val f = hz.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
        prefs.lastFreq = f
        if (_function.value == Function.RADIO) {
            val center = Engine.analogTune(f)
            _analog.update { it.copy(freq = f, center = center, sampleRate = Engine.sampleRate()) }
            applyToneSignals()
        } else {
            _analog.update { it.copy(freq = f) }
        }
        RadioService.refresh(app)
    }

    /** Tunes relative to the current frequency (buttons, digit swipe). */
    fun tuneBy(deltaHz: Long) {
        var f = _analog.value.freq + deltaHz
        // 8.33 kHz steps land on the air band's channel grid (25 kHz / 3 from 118 MHz), not on
        // multiples of 8333 Hz that drift away from it
        if (kotlin.math.abs(deltaHz) == 8_333L) {
            val n = kotlin.math.round((f - 118_000_000L) * 3.0 / 25_000.0)
            f = 118_000_000L + kotlin.math.round(n * 25_000.0 / 3.0).toLong()
        }
        tune(f)
    }

    /** Tunes and starts the radio if something else was running (band plan, memories). */
    fun tuneOrStart(hz: Long) {
        tune(hz)
        if (_function.value != Function.RADIO) startRadio()
    }

    /** Changes the demodulator; bandwidth comes from the per-mode preference, step from the mode. */
    fun setDemod(d: Demod) {
        if (scanner.running) scanner.stop()
        val bw = prefs.bandwidthFor(d)
        prefs.lastDemod = d
        prefs.step = d.defaultStep
        _analog.update { it.copy(demod = d, bandwidth = bw, step = d.defaultStep, squelch = prefs.squelchFor(d)) }
        // the other functions share this receiver with their own settings: startRadio() applies it later
        if (_function.value == Function.RADIO) {
            Engine.setDemod(d.id, bw)
            Engine.setSquelch(_analog.value.squelch)
            applyFocusInput()  // WFM needs the full input, the others take the narrow one in Fokus
            applyToneSignals()  // NFM only
        }
    }

    /** Channel filter width in Hz (remembered per demodulator). */
    fun setBandwidth(bw: Int) {
        val d = _analog.value.demod
        prefs.setBandwidthFor(d, bw)
        _analog.update { it.copy(bandwidth = bw) }
        if (_function.value == Function.RADIO) Engine.setDemod(d.id, bw)
    }

    /** Tuning step in Hz for the arrow buttons and the tuning knob. */
    fun setStep(step: Int) {
        prefs.step = step
        _analog.update { it.copy(step = step) }
    }

    /** Squelch threshold in dB (narrow modes only; WFM stays open). */
    /** Switches the automatic fine tuning (AM, AM-Sync, NFM, CW). */
    fun setAfc(on: Boolean) {
        prefs.afc = on
        _analog.update { it.copy(afc = on) }
        if (_function.value == Function.RADIO) Engine.setAfc(on)
        if (!on) _ppmSuggestion.value = null
    }

    private val _ppmSuggestion = MutableStateFlow<PpmSuggestion?>(null)
    /** Switches the Morse decoder of the CW mode (remembered). */
    fun setCwDecode(on: Boolean) {
        prefs.cwDecode = on
        _cw.update { it.copy(on = on, wpm = 0) }
        if (_function.value == Function.RADIO) Engine.setCwDecoder(on)
    }

    fun clearCwText() = _cw.update { it.copy(text = "") }

    /** Set when the AFC found the same relative error on several stations: the stick is off. */
    val ppmSuggestion: StateFlow<PpmSuggestion?> = _ppmSuggestion
    private val ppmEstimates = mutableMapOf<Long, Double>()  // 100 kHz cell -> ppm to add
    private var ppmDismissed = false
    private var afcLast = 0f
    private var afcStableSince = 0L

    /**
     * Collects the AFC correction of stations it holds steadily for 3 s. An error that scales with
     * the frequency (same ppm on stations far apart) comes from the stick's crystal, not from the
     * transmitters: then a correction is suggested.
     */
    private fun trackPpm(afc: Float, open: Boolean) {
        synchronized(calLock) {
            val a = _analog.value
            val now = System.currentTimeMillis()
            if (!a.afc || ppmDismissed || !open || a.demod == Demod.WFM || kotlin.math.abs(afc - afcLast) > 15f) {
                afcLast = afc
                afcStableSince = now
                return
            }
            if (now - afcStableSince < 3000) return
            ppmEstimates[a.freq / 100_000] = -afc / a.freq.toDouble() * 1e6
            afcStableSince = now
            val cells = ppmEstimates.keys
            if (ppmEstimates.size < 3 || (cells.max() - cells.min()) < 20) return  // stations >= 2 MHz apart
            val v = ppmEstimates.values.sorted()
            val median = v[v.size / 2]
            if (kotlin.math.abs(median) >= 1.0 && v.all { kotlin.math.abs(it - median) < 1.0 }) {
                _ppmSuggestion.value = PpmSuggestion(kotlin.math.round(median).toInt(), v.size)
            }
        }
    }

    // ------------------------------------------------------------------ automatic calibration

    private val calibrator = PpmCalibrator()
    private val _calibration = MutableStateFlow(CalState())
    val calibration: StateFlow<CalState> = _calibration
    private var wfmSeq = -1
    private var ppmChangedAt = 0L
    /** Description of the open stick; its correction is stored under it. */
    private var deviceKey: String? = null

    private var autoGain: AutoGain? = null
    private var autoGainWhere = ""
    private var autoGainTenth = 0
    private var autoGainCenter = 0L
    private var autoGainRate = 0
    private var autoGainDirect = false  // direct sampling was in the signal path at the last look
    private var autoGainStored: Int? = null  // what is stored for this stick under autoGainWhere
    private var autoGainFilter = 0     // tuner filter width (Hz, 0 = none or unknown) at the last look
    private var autoGainFilterTop = 0  // the widest since the last acquisition or rise: wider is new
    /** Restarts of the gain measurement because the tuner filter changed (for the tests). */
    internal var autoGainFilterRestarts = 0
        private set
    private val _autoGainProfile = MutableStateFlow("")
    /** Name of the gain profile in use (empty without the app's own control). */
    val autoGainProfile: StateFlow<String> = _autoGainProfile
    private val autoGainLock = Any()  // switchTo runs on the main thread, the poll loop does not
    private val _gainStick = MutableStateFlow(false)
    /** "Automatisch" runs the stick's own AGC now ([GainMode.STICK] for the running function). */
    val gainStick: StateFlow<Boolean> = _gainStick

    private val _inputLevel = MutableStateFlow<DoubleArray?>(null)
    /** Last input level [clipped share, RMS dBFS, samples] (developer view). */
    val inputLevel: StateFlow<DoubleArray?> = _inputLevel

    /**
     * Developer view: reads the input level when no gain control does (a fixed gain or the
     * stick's AGC); while the app's control runs it publishes what it measured itself.
     */
    fun pollInputLevel() {
        if (!Engine.loaded || autoGain != null) return
        val l = Engine.takeLevel()
        if (l.size >= 3 && l[2] > 0) _inputLevel.value = l
    }
    private var gainEffective: GainMode? = null  // what [applyGain] set up last for "Automatisch", null otherwise

    /** What "Automatisch" runs for the running function now: [GainMode.STICK] or [GainMode.APP] (the app on a tuner without AGC). */
    private fun wantedGainMode(): GainMode = GainMode.effective(_settings.value.gainMode, stickAgc())

    /** The stick's tuner has an AGC that "Stick" can switch on ([GainMode.stickAgc]). */
    private fun stickAgc(): Boolean = (_device.value as? DeviceState.Connected)?.let { GainMode.stickAgc(it.info) } ?: true

    private val _stickAgcMissing = MutableStateFlow(false)
    /** "Stick" would run now, but this tuner has no AGC: the app regulates instead. */
    val stickAgcMissing: StateFlow<Boolean> = _stickAgcMissing

    /** Where the found gain is stored: per mode, for DAB+ per channel (stations differ in strength). */
    private fun autoGainWhere(f: Function): String = when (f) {
        Function.DAB -> "DAB:" + _dab.value.channel
        // UKW and CW lie in different bands; WFM under its own key since its profile (1.18.23): the old value was found for the analog window
        Function.RADIO -> if (_analog.value.demod == Demod.WFM) "RADIO:UKW" else "RADIO:" + _analog.value.demod.name
        // signals that come and go: the gain is set for the bursts of the band, which differ from band to band
        else -> if (AutoGain.profileFor(f)?.bursts != null) f.name + ":" + Engine.centerFrequency() / GAIN_ACQUIRE_HZ else f.name
    }

    /** Time for the gain control (ms): monotonic, a clock set by the network or the user does not stop it. Tests replace it. */
    @Volatile internal var gainClock: () -> Long = { System.nanoTime() / 1_000_000 }

    /**
     * Direct sampling is in the signal path now: the switch is on and the stick is tuned below
     * [DIRECT_SAMPLING_BELOW_HZ] (the engine's rule in applyFrequency). There is no tuner gain then.
     */
    private fun directSamplingActive(): Boolean =
        _settings.value.directSampling && Engine.centerFrequency() < DIRECT_SAMPLING_BELOW_HZ

    /** The tuner steps the control may use: all of them (negative ones are real gains), never the value that means "tuner AGC". */
    private fun controlGains(): List<Int> = (_device.value as? DeviceState.Connected)?.gains.orEmpty().filter { it != Engine.GAIN_AUTO }

    /**
     * Sets the gain: a manual value as it is; "Automatisch" runs what "Gain-Regelung" chooses for the
     * function ([GainMode.effective]): the tuner's AGC, or the app's own control with the
     * function's profile ([AutoGain.profileFor]) from the gain last found for this stick there,
     * found anew ([AutoGain.acquire]). Direct sampling in the signal path (HF without tuner) and
     * playback have no gain: the tuner's AGC is left on.
     */
    private fun applyGain(): Unit = synchronized(autoGainLock) {
        if (!Engine.loaded) return
        val s = _settings.value
        val f = _function.value
        val profile = AutoGain.profileFor(f, _analog.value.demod)
        val gains = controlGains()
        autoGainDirect = directSamplingActive()
        if (s.gain != Engine.GAIN_AUTO || profile == null || gains.isEmpty() || _playback.value != null || autoGainDirect) {
            if (autoGain != null || _autoGainDb.value != null) { autoGain = null; _autoGainDb.value = null; _autoGainProfile.value = "" }
            gainEffective = null
            _gainStick.value = false
            _stickAgcMissing.value = false
            Engine.setGain(s.gain)
            return
        }
        val mode = wantedGainMode()
        if (mode == GainMode.STICK) {
            // the tuner's own AGC (LNA and mixer), as "Automatisch" was up to 1.15; the app's
            // control stops, what it stored stays for when it runs again
            if (gainEffective != GainMode.STICK) AppLog.i("Gain auto: Stick (Tuner-AGC) für ${f.name}" + if (f == Function.RADIO) " ${_analog.value.demod.name}" else "")
            if (autoGain != null || _autoGainDb.value != null) { autoGain = null; _autoGainDb.value = null; _autoGainProfile.value = "" }
            autoGainWhere = ""
            gainEffective = GainMode.STICK
            _gainStick.value = true
            _stickAgcMissing.value = false
            Engine.setGain(Engine.GAIN_AUTO)
            return
        }
        val missing = !stickAgc() && s.gainMode == GainMode.STICK
        if (missing && (gainEffective != GainMode.APP || !_stickAgcMissing.value)) AppLog.i("Gain auto: dieser Tuner hat keine eigene Regelung, die App regelt")
        _stickAgcMissing.value = missing
        gainEffective = GainMode.APP
        _gainStick.value = false
        val where = autoGainWhere(f)
        if (autoGain?.profile == profile && autoGainWhere == where) { Engine.setGain(autoGainTenth); return }
        val stored = deviceKey?.let { prefs.autoGainFor(it, where) }
        autoGain = AutoGain(profile).also { it.acquire(gainClock(), stored = stored != null) }
        autoGainWhere = where
        autoGainStored = stored
        autoGainTenth = AutoGain.nearest(gains, stored ?: profile.startTenthDb)
        Engine.setGain(autoGainTenth)
        Engine.takeLevel()  // drop what was measured with the old gain
        _autoGainDb.value = autoGainTenth / 10f
        _autoGainProfile.value = profile.name
        autoGainCenter = Engine.centerFrequency()
        autoGainRate = Engine.sampleRate()
        autoGainFilter = tunerFilterWidth()
        autoGainFilterTop = autoGainFilter
        AppLog.i("Gain auto ${profile.name} ($where): ${autoGainTenth / 10.0} dB (App)" + if (stored != null) " (gespeichert)" else "")
    }

    /**
     * The receiver's front end changed. Narrower: the level can only fall, the measurement starts
     * again. [widened]: the level may rise, one quick measurement that may only step down. The
     * memory of strong signals and the band's own gain are kept. The engine skips the samples from
     * before the change itself (restartLevel where the front end changes). Nothing happens without
     * the own control. The poll loop does this itself for the tuner filter width ([tickAutoGain]).
     */
    fun gainFrontEndChanged(widened: Boolean = false): Unit = synchronized(autoGainLock) {
        autoGain?.frontEndChanged(gainClock(), widened)
        if (Engine.loaded) Engine.takeLevel()
    }

    /** Width of the tuner filter the engine has set (Hz), 0 where it is unknown (rtl_tcp, direct sampling, other tuners). */
    private fun tunerFilterWidth(): Int = Engine.tunerFilter().let { if (it.getOrElse(0) { -1 } >= 0) it.getOrElse(1) { 0 } else 0 }

    /**
     * One step of the app's own gain control, from the poll loop. A retune by more than
     * [GAIN_ACQUIRE_HZ], another sample rate and every DAB+ channel (scanned or played) let the
     * control find the gain anew; smaller retunes only restart the measurement. The radio's scanner
     * keeps one gain for all its channels, so that their levels compare.
     */
    private fun tickAutoGain(): Unit = synchronized(autoGainLock) {
        if (Engine.loaded && directSamplingActive() != autoGainDirect) { applyGain(); return }  // tuned across 24 MHz with direct sampling on
        // "Automatisch" runs the other control for the running function now (another demodulator)
        if (Engine.loaded && gainEffective != null && wantedGainMode() != gainEffective) { applyGain(); return }
        val ag = autoGain ?: return
        val f = _function.value
        val now = gainClock()
        if (f == Function.RADIO && scanner.running) { Engine.takeLevel(); ag.restart(now); return }
        if (f == Function.DAB && dabScanHold) { dabScanLevel(ag, now); return }
        val dabScan = f == Function.DAB && _dab.value.scanning
        if (autoGainWhere(f) != autoGainWhere) { applyGain(); return }  // another DAB channel or demodulator
        val center = Engine.centerFrequency()
        val rate = Engine.sampleRate()
        val filter = tunerFilterWidth()
        if (center != autoGainCenter || rate != autoGainRate || filter != autoGainFilter) {
            // the engine skips the samples from before the change itself (flushSettling, restartLevel)
            val far = rate != autoGainRate || (center != autoGainCenter && (f == Function.DAB || kotlin.math.abs(center - autoGainCenter) > GAIN_ACQUIRE_HZ))
            if (filter != autoGainFilter) autoGainFilterRestarts++
            autoGainCenter = center
            autoGainRate = rate
            autoGainFilter = filter
            Engine.takeLevel()
            if (far) {
                autoGainFilterTop = filter
                ag.acquire(now)
            } else {
                // a small retune or another tuner filter width (function, shown band, NCO step):
                // measured anew, memory and band gain kept; wider than any width since the last
                // acquisition or rise: one quick check that may only step down. Back and forth
                // between known widths costs a restart, never a check or an acquisition.
                val widened = filter > autoGainFilterTop
                if (widened) autoGainFilterTop = filter
                ag.frontEndChanged(now, widened)
            }
            return
        }
        val lvl = Engine.takeLevel()
        if (lvl.size >= 3 && lvl[2] > 0) _inputLevel.value = lvl
        val g = ag.step(lvl, now, controlGains(), autoGainTenth)
        if (g != null) {
            AppLog.i("Gain auto ${ag.profile.name}: ${autoGainTenth / 10.0} -> ${g / 10.0} dB" + if (ag.acquiring) " (Einmessen)" else "")
            if (g > autoGainTenth) autoGainFilterTop = filter  // found at this width: a wider one is news again
            autoGainTenth = g
            Engine.setGain(g)
            Engine.takeLevel()
            _autoGainDb.value = g / 10f
        }
        storeAutoGain(ag, f, dabScan)
    }

    /**
     * Stores the gain found for this stick and [autoGainWhere], settled values only: nothing while
     * the control acquires, and the band's own gain rather than one held under it for a strong
     * signal (a handheld's 0 dB is not where the band belongs). DAB+: only while the channel the key
     * names is tuned; the scan's channels (and the last of them, still tuned after the scan until
     * the played one is tuned again) are not stored under it.
     */
    private fun storeAutoGain(ag: AutoGain, f: Function, dabScan: Boolean) {
        if (ag.acquiring || dabScan) return
        if (f == Function.DAB && Engine.centerFrequency() != dabChannelFreq(_dab.value.channel)) return
        val band = ag.bandTenth ?: return
        if (band == autoGainStored) return
        val key = deviceKey ?: return
        prefs.setAutoGainFor(key, autoGainWhere, band)
        autoGainStored = band
    }

    /** The DAB+ search's waits; tests replace it to run on the gain control's virtual clock. */
    @Volatile internal var dabScanSleep: suspend (Long) -> Unit = { delay(it) }

    /**
     * DAB+ search with the app's gain control: while the decoder looks for an ensemble the control
     * only collects readings ([dabScanLevel]) and changes nothing, so the decoder never sees a gain
     * change in the middle of its sync attempts.
     */
    @Volatile private var dabScanHold = false
    private var scanClip = 0.0   // collected while [dabScanHold]: clipped samples, power, samples
    private var scanPow = 0.0
    private var scanN = 0.0
    private var scanCount = 0    // readings collected for this channel

    /**
     * One channel of the DAB+ search; true if the decoder found an ensemble. The gain is set before
     * the channel is tuned and stays while the decoder decides ([dabScanDetect]): the channel's own
     * stored gain or [DAB_SCAN_START_TENTH], never what the channel before left (an empty channel
     * took it to the top in 1.17.1, and the next strong ensemble clipped). A channel whose readings
     * show overload (clipping or a level well over the window) gets an acquisition, also when it
     * synced (an ensemble that clips may still fail on its service list), then the decoder starts
     * again at the gain found and decides once more.
     */
    internal suspend fun dabScanChannel(name: String, freq: Long): Boolean {
        val network = _source.value.network
        val held = dabScanStartGain(name)
        Engine.dabTune(freq, true)
        var signal = dabScanDetect(dabScanDetectMs(network))
        if (held && dabScanReadings() && dabScanOverloaded() && dabScanAcquire(network)) {
            Engine.dabTune(freq, true)
            signal = dabScanDetect(dabScanDetectMs(network))
        }
        return signal == 1
    }

    /** Sets the search's gain for [channel] and holds the control; false without the app's own control (manual gain, tuner AGC). */
    private fun dabScanStartGain(channel: String): Boolean = synchronized(autoGainLock) {
        val ag = autoGain ?: return false
        val gains = controlGains()
        if (gains.isEmpty()) return false
        val stored = deviceKey?.let { prefs.autoGainFor(it, "DAB:$channel") }
        val g = AutoGain.nearest(gains, stored ?: DAB_SCAN_START_TENTH)
        dabScanHold = true
        if (g != autoGainTenth) {
            AppLog.i("Gain auto ${ag.profile.name}: ${autoGainTenth / 10.0} -> ${g / 10.0} dB (Suchlauf $channel)")
            autoGainTenth = g
            Engine.setGain(g)
            _autoGainDb.value = g / 10f
        }
        scanClip = 0.0; scanPow = 0.0; scanN = 0.0; scanCount = 0
        true
    }

    /** While the search holds the control: one reading collected, nothing decided (from the poll loop). */
    private fun dabScanLevel(ag: AutoGain, now: Long) {
        val l = Engine.takeLevel()
        if (l.size >= 3 && l[2] > 0) {
            scanClip += l[0] * l[2]
            scanPow += Math.pow(10.0, l[1] / 10) * l[2]
            scanN += l[2]
            scanCount++
        }
        // the search tunes: nothing to acquire for that afterwards
        autoGainCenter = Engine.centerFrequency()
        autoGainRate = Engine.sampleRate()
        autoGainFilter = tunerFilterWidth()
        ag.restart(now)
    }

    /**
     * The decoder may answer 0.1-0.3 s after the tune, before the poll loop has taken two level
     * readings (one every 150 ms): waits for [DAB_SCAN_MIN_READINGS] at most [DAB_SCAN_READINGS_MS];
     * true when there are enough to judge.
     */
    private suspend fun dabScanReadings(): Boolean {
        var t = 0L
        while (synchronized(autoGainLock) { scanCount } < DAB_SCAN_MIN_READINGS && t < DAB_SCAN_READINGS_MS) { dabScanSleep(50); t += 50 }
        return synchronized(autoGainLock) { scanCount } >= DAB_SCAN_MIN_READINGS
    }

    /** The readings of this channel so far show overload at the search's gain: clipping, or a level [DAB_SCAN_LOUD_DB] over the window. */
    private fun dabScanOverloaded(): Boolean = synchronized(autoGainLock) {
        if (scanN <= 0) return false
        val p = AutoGain.DAB
        scanClip / scanN > p.clipDown || 10 * Math.log10(scanPow / scanN + 1e-12) > p.highDbfs + DAB_SCAN_LOUD_DB
    }

    /** Lets the control acquire the gain of the tuned channel and waits for it (at most [dabScanAcquireMs]); true if the gain changed. */
    private suspend fun dabScanAcquire(network: Boolean): Boolean {
        val before = synchronized(autoGainLock) {
            val ag = autoGain ?: return false
            dabScanHold = false
            ag.acquire(gainClock())
            Engine.takeLevel()
            autoGainTenth
        }
        var t = 0L
        val max = dabScanAcquireMs(network)
        while (t < max && synchronized(autoGainLock) { autoGain?.acquiring == true }) { dabScanSleep(100); t += 100 }
        return synchronized(autoGainLock) {
            dabScanHold = true
            scanClip = 0.0; scanPow = 0.0; scanN = 0.0; scanCount = 0
            autoGain != null && autoGainTenth != before
        }
    }

    /**
     * Waits for the decoder's verdict on the tuned channel, measured from its (re)start: 1 sync, 0
     * no ensemble (welle.io gives up after five failed sync attempts, about 0.6 s of samples), -1
     * nothing within [maxMs].
     */
    private suspend fun dabScanDetect(maxMs: Long): Int {
        var t = 0L
        while (t < maxMs) {
            dabScanSleep(100); t += 100
            val o = parseDab() ?: continue
            if (o.optInt("sync") == 1) return 1
            val s = o.optInt("signal", -1)
            if (s == 0 || s == 1) return s
        }
        return -1
    }

    /** The search ends (or is cancelled): the control decides again. */
    private fun dabScanRelease() = synchronized(autoGainLock) { dabScanHold = false }

    /**
     * Longest wait for the decoder's verdict on one channel: about 0.6 s of samples for five sync
     * attempts, the retune and the engine's skip, and on rtl_tcp the network's backlog, with room.
     */
    internal fun dabScanDetectMs(network: Boolean): Long = if (network) 3_500 else 2_500

    /**
     * Longest wait for an acquisition in the search: each of its rounds takes the reading that is
     * dropped and the one that notices the change (a poll each), the measurement, and on rtl_tcp the
     * engine's blank after the change; plus a second.
     */
    internal fun dabScanAcquireMs(network: Boolean): Long =
        AutoGain.ACQUIRE_ROUNDS * (2 * 150 + AutoGain.DAB.acquireMs + if (network) NET_LEVEL_SKIP_MS else 0) + 1_000

    /** Switches the automatic calibration; switching forgets what was measured. */
    /** Spur filter status for the settings: [listed lines (found and marked), lines being removed now, comb spacing Hz]. */
    fun spurStatus(): Triple<Int, Int, Double> =
        if (Engine.loaded && _device.value is DeviceState.Connected) Triple(Engine.spurCount(), Engine.spursActive(), Engine.spurCombHz())
        else Triple(0, 0, 0.0)

    /**
     * An interference line the engine lists: [manual] marked by hand or [factory] from the factory
     * calibration (removed in every mode, never on the station's carrier), else
     * found automatically (only reported; removed only outside the decoder's spectrum of DAB+, AIS
     * and ACARS). [filtered]: removed from the signal right now and hidden in the waterfall.
     */
    data class SpurLine(val hz: Double, val widthHz: Double, val levelDb: Double, val manual: Boolean, val filtered: Boolean, val factory: Boolean = false)

    /** Lines the engine lists right now, for the marks on the spectrum. */
    fun spurLines(): List<SpurLine> = if (Engine.loaded) parseSpurLines(Engine.spurLines()) else emptyList()

    /** Result of marking a signal as interference by hand. */
    data class SpurMarkResult(val code: Int, val hz: Double, val widthHz: Double, val promDb: Double) {
        val ok get() = code == 0
    }

    /**
     * Marks the strongest narrow line around [hz] and removes it from now on (stored, also after a
     * restart). In analog mode the engine searches the receive channel by its real passband and
     * never takes the tuned station's carrier or centre (code 6, nothing stored); otherwise within
     * +-[searchHz]. The switch of the automatic search is not touched: the engine removes marked
     * lines whatever it says.
     */
    fun markSpur(hz: Long, searchHz: Int): SpurMarkResult {
        // a recording has no stick of its own: a line marked there would be stored for no stick
        val key = deviceKey
        if (!Engine.loaded || _device.value !is DeviceState.Connected || key == null) return SpurMarkResult(3, 0.0, 0.0, 0.0)
        val v = Engine.spurMark(hz.toDouble(), searchHz.toDouble())
        val r = SpurMarkResult(v[0].toInt(), v[1], v[2], v[3])
        if (r.ok) {
            prefs.setSpurManualFor(key, prefs.spurManualFor(key) + (r.hz to r.widthHz.toFloat()))
            AppLog.i("spur marked by hand: %.4f MHz, %.1f kHz, %.0f dB".format(java.util.Locale.ROOT, r.hz / 1e6, r.widthHz / 1e3, r.promDb))
        }
        return r
    }

    /** Lines marked by hand (frequency Hz, width Hz). */
    fun manualSpurs(): List<Pair<Double, Float>> = deviceKey?.let { prefs.spurManualFor(it) }.orEmpty()

    /** "Rückgängig" after marking: removes just the mark. */
    fun undoSpurMark(r: SpurMarkResult) = removeManualSpur(r.hz)

    /**
     * Interference lines removed in the receive channel of [freqHz] ([bandwidth] wide) right now:
     * the engine's own count of working notches, whatever the switch of the automatic search says
     * (in the demodulated channel only lines marked by hand are removed).
     */
    fun spursInChannel(freqHz: Long, bandwidth: Int): Int = spurStatus().second

    fun removeManualSpur(hz: Double) {
        deviceKey?.let { k -> prefs.setSpurManualFor(k, prefs.spurManualFor(k).filter { kotlin.math.abs(it.first - hz) > 1.0 }) }
        if (Engine.loaded) Engine.spurManualRemove(hz)
    }

    /**
     * After an open: the engine keeps the hand-marked lines of the stick before; it gets those of
     * this stick (none for a recording, which notched nothing that was not in it).
     */
    private fun syncManualSpurs() {
        val want = deviceKey?.let { prefs.spurManualFor(it) }.orEmpty()
        val have = Engine.spurManualList()
        for (i in 0 until have.size / 2) {
            val hz = have[2 * i]
            if (want.none { kotlin.math.abs(it.first - hz) <= 1.0 }) Engine.spurManualRemove(hz)
        }
        want.forEach { (hz, w) -> Engine.spurManualAdd(hz, w) }
    }

    // ------------------------------------------------------------ factory calibration (Werksabgleich)

    /** A line of the factory calibration: [moving] = it moves with the tuning, [hz] then relative to the stick centre. */
    data class FactoryLine(val hz: Double, val widthHz: Float, val levelDb: Float, val promDb: Float, val moving: Boolean)

    /**
     * The factory calibration of the stick in use: measured at [atMs] in [windows] steps with the
     * antenna input terminated. [antenna]: many wide signals were seen (an antenna was probably on),
     * [unstable]: lines seen from one stick centre only (not kept).
     */
    data class FactoryCal(val atMs: Long, val windows: Int, val floorDb: Float, val antenna: Boolean, val unstable: Int, val lines: List<FactoryLine>) {
        val fixed get() = lines.filter { !it.moving }
        val moving get() = lines.filter { it.moving }
        fun toJson(): String = JSONObject().apply {
            put("at", atMs); put("windows", windows); put("floor", floorDb.toDouble()); put("antenna", antenna); put("unstable", unstable)
            put("lines", org.json.JSONArray().apply {
                lines.forEach { l -> put(org.json.JSONArray().apply { put(l.hz); put(l.widthHz.toDouble()); put(l.levelDb.toDouble()); put(l.promDb.toDouble()); put(if (l.moving) 1 else 0) }) }
            })
        }.toString()

        companion object {
            /** Stored JSON back; null if missing or damaged (a damaged line is left out). */
            fun fromJson(s: String?): FactoryCal? = runCatching {
                val o = JSONObject(s ?: return null)
                val a = o.getJSONArray("lines")
                val lines = (0 until a.length()).mapNotNull { i ->
                    val l = a.optJSONArray(i) ?: return@mapNotNull null
                    val hz = l.optDouble(0)
                    if (!hz.isFinite()) null
                    else FactoryLine(hz, l.optDouble(1).toFloat(), l.optDouble(2).toFloat(), l.optDouble(3).toFloat(), l.optInt(4) == 1)
                }
                FactoryCal(o.getLong("at"), o.optInt("windows"), o.optDouble("floor").toFloat(), o.optBoolean("antenna"), o.optInt("unstable"), lines)
            }.getOrNull()

            /** The engine's result: [windows, wide windows, unstable, floor, antenna, then 7 values per line]. */
            fun fromEngine(v: DoubleArray, atMs: Long): FactoryCal? {
                if (v.size < 5) return null
                val lines = (0 until (v.size - 5) / 7).map { i -> v.copyOfRange(5 + 7 * i, 12 + 7 * i) }
                    .filter { it[0].isFinite() && (it[4] == 1.0 || it[0] > 0) }
                    .map { FactoryLine(it[0], it[1].toFloat(), it[2].toFloat(), it[3].toFloat(), it[4] == 1.0) }
                return FactoryCal(atMs, v[0].toInt(), v[3].toFloat(), v[4] != 0.0, v[2].toInt(), lines)
            }
        }
    }

    /** Progress of a running factory calibration: [progress] 0..1, [centerHz] where the stick is now; [error] why the last one stopped. */
    data class FactoryCalState(val running: Boolean = false, val progress: Float = 0f, val centerHz: Long = 0, val error: String? = null)

    private val _factoryCal = MutableStateFlow<FactoryCal?>(null)
    /** The factory calibration of the stick in use (null: none, or no stick). */
    val factoryCal: StateFlow<FactoryCal?> = _factoryCal
    private val _factoryCalState = MutableStateFlow(FactoryCalState())
    val factoryCalState: StateFlow<FactoryCalState> = _factoryCalState
    private val _factoryCalOn = MutableStateFlow(true)
    /** The switch "Werksabgleich verwenden". */
    val factoryCalOn: StateFlow<Boolean> = _factoryCalOn
    @Volatile private var factoryJob: Job? = null

    /** Why the factory calibration cannot start now, or null: it can. */
    fun factoryCalBlocked(): String? = when {
        _playback.value != null -> tr("Nicht während einer Wiedergabe.")
        _source.value.network -> tr("Nur mit einem Stick am Handy, nicht über rtl_tcp.")
        _device.value !is DeviceState.Connected || deviceKey == null -> tr("Kein Stick verbunden.")
        else -> null
    }

    /**
     * Starts the factory calibration: the running function stops, the stick steps across
     * [CAL_FROM_HZ]..[MAX_FREQ_HZ] at its highest gain (engine Mode::Cal, see spur_cal.h), the result
     * is stored for this stick and used at once. About five minutes; [cancelFactoryCal] stops it
     * (nothing stored). A function started meanwhile ends it first.
     */
    fun startFactoryCal() {
        if (factoryJob?.isActive == true || factoryCalBlocked() != null) return
        stop()
        val key = deviceKey ?: return
        val gains = (_device.value as? DeviceState.Connected)?.gains.orEmpty()
        _factoryCalState.value = FactoryCalState(running = true)
        AppLog.i("Werksabgleich gestartet")
        factoryJob = scope.launch(Dispatchers.IO) {
            var error: String? = null
            var done = false
            try {
                // the old table must not steer or notch what is measured now
                Engine.spurFactorySet(DoubleArray(0))
                Engine.setFactoryTable(DoubleArray(0), DoubleArray(0))
                gains.maxOrNull()?.let { Engine.setGain(it) }  // the weakest lines show; nothing on the input can overload
                Engine.setMode(NativeSdr.MODE_CAL)
                Engine.calStart()
                val step = Engine.calStep().toLong().coerceAtLeast(100_000L)
                val centres = generateSequence(CAL_FROM_HZ) { it + step }.takeWhile { it <= MAX_FREQ_HZ }.toList()
                for ((i, c) in centres.withIndex()) {
                    ensureActive()
                    if (!Engine.calTune(c)) { error = tr("Der Stick antwortet nicht mehr."); break }
                    val t0 = System.currentTimeMillis()
                    while (!Engine.calWindowDone() && System.currentTimeMillis() - t0 < CAL_WINDOW_MS) delay(5)
                    _factoryCalState.value = FactoryCalState(true, (i + 1f) / centres.size, c)
                }
                if (error == null) {
                    val r = FactoryCal.fromEngine(Engine.calFinish(), System.currentTimeMillis())
                    if (r == null || r.windows == 0) error = tr("Keine Messung erhalten.")
                    else {
                        prefs.setFactoryCalFor(key, r.toJson())
                        AppLog.i("Werksabgleich: ${r.windows} Schritte, ${r.fixed.size} feste, ${r.moving.size} mitlaufende Linien, ${r.unstable} einmalige${if (r.antenna) ", viele breite Signale (Antenne?)" else ""}")
                        done = true
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                AppLog.i("Werksabgleich abgebrochen")
                throw e
            } finally {
                withContext(NonCancellable) {
                    if (Engine.loaded) Engine.setMode(NativeSdr.MODE_IDLE)
                    if (_device.value is DeviceState.Connected) {
                        applySettings()  // gain and the rest as set
                        if (deviceKey == key) loadFactoryCal()
                    }
                    if (error != null) AppLog.w("Werksabgleich: $error")
                    _factoryCalState.value = FactoryCalState(running = false, progress = if (done) 1f else 0f, error = error)
                }
            }
        }
    }

    /** Stops a running factory calibration; nothing is stored. [wait]: returns once the stick is free. */
    fun cancelFactoryCal(wait: Boolean = false) {
        val j = factoryJob ?: return
        if (!j.isActive) return
        j.cancel()
        if (wait) kotlinx.coroutines.runBlocking { j.join() }
    }

    /** "Werksabgleich verwenden". */
    fun setFactoryCalOn(on: Boolean) {
        prefs.factoryCalOn = on
        _factoryCalOn.value = on
        applyFactoryCal()
    }

    /** Deletes the factory calibration of the stick in use. */
    fun deleteFactoryCal() {
        deviceKey?.let { prefs.setFactoryCalFor(it, null) }
        loadFactoryCal()
    }

    /** The stored calibration of the stick now open (none for a recording) into the engine. */
    private fun loadFactoryCal() {
        _factoryCalOn.value = prefs.factoryCalOn
        _factoryCal.value = deviceKey?.let { FactoryCal.fromJson(prefs.factoryCalFor(it)) }
        applyFactoryCal()
    }

    /**
     * Fixed lines to the notches (like marked ones: never on the station's carrier, not while a
     * signal stronger than the measured line sits there), fixed and moving ones to the placing of
     * the stick centre (the tuner filter keeps fixed lines out where it can). Empty while switched off.
     */
    private fun applyFactoryCal() {
        if (!Engine.loaded) return
        val c = _factoryCal.value?.takeIf { _factoryCalOn.value }
        val fixed = c?.fixed.orEmpty()
        Engine.spurFactorySet(fixed.flatMap { listOf(it.hz, it.widthHz.toDouble(), it.levelDb.toDouble()) }.toDoubleArray())
        Engine.setFactoryTable(
            fixed.flatMap { listOf(it.hz, it.promDb.toDouble()) }.toDoubleArray(),
            c?.moving.orEmpty().map { it.hz }.toDoubleArray(),
        )
    }

    /** Forgets all learned interference lines (they are found again within seconds if still there). */
    fun spurReset() {
        if (Engine.loaded && _device.value is DeviceState.Connected) Engine.spurReset()
    }

    fun setAutoCalibrate(on: Boolean) {
        synchronized(calLock) {
            prefs.autoCalibrate = on
            calibrator.reset()
            _calibration.update { it.copy(enabled = on) }
        }
    }

    private fun calibrationAllowed(settleMs: Long): Boolean =
        prefs.autoCalibrate && _playback.value == null && deviceKey != null &&
            System.currentTimeMillis() - ppmChangedAt > settleMs

    /**
     * A 2 s carrier estimate of the UKW station. Used only with clean RDS (a real broadcast
     * station on the raster); the estimate itself is NaN with weak signals or strong neighbours.
     */
    private fun calibrateFm(carrierHz: Float) {
        synchronized(calLock) {
            val rds = _rds.value
            if (carrierHz.isNaN() || !rds.synced || rds.pi < 0 || rds.quality < 0.8f) return
            if (!calibrationAllowed(5000)) return  // the estimate must lie fully after the last change
            val a = _analog.value
            if (calibrator.addFm(a.freq, carrierHz, rds.ps.trim().ifEmpty { formatMhz(a.freq) })) applyCalibration()
        }
    }

    /** welle.io's frequency correction while a DAB+ ensemble is in sync. */
    private fun calibrateDab(o: JSONObject) {
        synchronized(calLock) {
            if (o.optInt("sync") != 1 || o.optDouble("snr", 0.0) < 8.0 || !calibrationAllowed(3000)) return
            val ch = _dab.value.channel
            val hz = dabChannelFreq(ch) ?: return
            if (calibrator.addDab(hz, o.optInt("corr"), "DAB $ch")) applyCalibration()
        }
    }

    private fun applyCalibration() {
        synchronized(calLock) {
            val r = calibrator.result() ?: return
            val step = PpmCalibrator.step(r.deltaPpm)
            val names = r.stations.map { it.label }.distinct()
            val now = System.currentTimeMillis()
            if (step == 0) {
                if (_calibration.value.sources != names || _calibration.value.lastStep == null)
                    _calibration.update { it.copy(lastStep = 0, at = now, sources = names) }
                return
            }
            val ppm = (_settings.value.ppm + step).coerceIn(-200, 200)
            AppLog.i("Automatische Kalibrierung: ${_settings.value.ppm} -> $ppm ppm (Abweichung %.2f ppm, gemessen an ${names.joinToString()})".format(java.util.Locale.US, r.deltaPpm))
            updateSettings { it.copy(ppm = ppm) }
            _calibration.update { it.copy(lastStep = step, at = now, sources = names) }
        }
    }

    /**
     * Every stick has its own crystal error: the correction is stored per stick (by its
     * description, for rtl_tcp by server address). The first stick after the update to 1.4 takes
     * over the former app-wide value; a new stick starts at 0 and is calibrated again.
     */
    private fun selectDeviceCorrection() {
        synchronized(calLock) {
            calibrator.reset()
            ppmChangedAt = System.currentTimeMillis()
            val key = Engine.info().takeIf { it.isNotEmpty() && _playback.value == null }
            deviceKey = key
            if (key == null) return
            val v = prefs.correctionFor(key)
            if (v != _settings.value.ppm) {
                AppLog.i("Frequenzkorrektur für $key: $v ppm")
                _settings.update { it.copy(ppm = v) }
                prefs.ppm = v
            }
        }
    }

    /** Takes over the suggested correction (or forgets it for this session). */
    fun answerPpmSuggestion(accept: Boolean) {
        synchronized(calLock) {
            _ppmSuggestion.value?.let { s -> if (accept) updateSettings { it.copy(ppm = (it.ppm + s.deltaPpm).coerceIn(-200, 200)) } }
            _ppmSuggestion.value = null
            ppmEstimates.clear()
            if (!accept) ppmDismissed = true
        }
    }

    /** Noise reduction level (0-3); the engine applies it to all modes except WFM. */
    fun setNoiseReduction(level: Int) {
        prefs.noiseReduction = level
        _analog.update { it.copy(nr = level) }
        if (_function.value == Function.RADIO) Engine.setNoiseReduction(level)
    }

    /** Squelch level (WFM keeps its own value). */
    fun setSquelch(db: Float) {
        prefs.setSquelchFor(_analog.value.demod, db)
        _analog.update { it.copy(squelch = db) }
        if (_function.value == Function.RADIO && !scanner.running) Engine.setSquelch(db)
    }

    /** Sets frequency, mode, step and bandwidth at once (band plan entry, memory channel). */
    fun applyPreset(freq: Long, demod: Demod, step: Int, bw: Int) {
        // WFM memories from before 1.4 carry the fixed 180 kHz: they now use the automatic width
        val bandwidth = if (demod == Demod.WFM) demod.normalize(bw) else bw
        prefs.lastDemod = demod
        prefs.setBandwidthFor(demod, bandwidth)
        prefs.step = step
        _analog.update { it.copy(demod = demod, bandwidth = bandwidth, step = step, squelch = prefs.squelchFor(demod)) }
        if (_function.value == Function.RADIO) {
            Engine.setDemod(demod.id, bandwidth)
            Engine.setSquelch(_analog.value.squelch)
        }
        tuneOrStart(freq)
    }

    // ------------------------------------------------------------------ memories

    val memoryGroups: List<String>
        get() = (listOf(Memory.DEFAULT_GROUP) + _memories.value.map { it.group }).distinct()

    /** Stores the memory list in the preferences and publishes it. */
    private fun saveMemories(list: List<Memory>) {
        _memories.value = list.sortedWith(compareBy({ it.group }, { it.freq }))
        prefs.memories = _memories.value
    }

    /** Stores the current frequency (replaces an entry with the same frequency in the same group). */
    fun saveMemory(name: String, group: String, scan: Boolean = true, freq: Long = _analog.value.freq) {
        // [freq]: what the dialog showed when it opened (a running scan moves on meanwhile)
        val a = _analog.value
        val g = group.ifBlank { Memory.DEFAULT_GROUP }
        val m = Memory(System.currentTimeMillis(), name.ifBlank { formatMhz(freq) }, freq, a.demod, a.bandwidth, g, scan)
        saveMemories(_memories.value.filterNot { it.freq == freq && it.group == g } + m)
    }

    /**
     * Stores a quick-select entry of the user's own. [old]: the entry it replaces (edit), null =
     * new. The name is its key (favourites refer to it). Returns false for an empty name, one of a
     * built-in entry or one of another own entry (it would be lost without a word).
     */
    fun saveUserPreset(p: BandPreset, old: BandPreset? = null): Boolean {
        val name = p.nameDe.trim()
        if (name.isEmpty() || BAND_PRESETS.any { it.nameDe == name || it.name == name }) return false
        if (userPresetNameTaken(name, old)) return false
        val n = p.copy(nameDe = name, hintDe = p.hintDe.trim(), custom = true, hf = p.freq < 24_000_000)
        val list = _userPresets.value
        val at = list.indexOfFirst { it.nameDe == (old?.nameDe ?: name) }
        val rest = list.filter { it.nameDe != name && it.nameDe != old?.nameDe }
        val out = if (at >= 0) rest.toMutableList().apply { add(at.coerceAtMost(size), n) } else rest + n
        _userPresets.value = out
        prefs.userPresets = out
        if (old != null && old.nameDe != name) DigitalNav.renameFavorite(
            bandFavoriteKey(old), bandFavoriteKey(n),
        )
        if (n.decoder != null) DigitalNav.removeFavorite(bandFavoriteKey(n))  // a decoder entry is no analog band
        return true
    }

    /** Another of the user's entries in [list] has [name]; [old]: the entry being edited, its own name stays free. */
    fun userPresetNameTaken(name: String, old: BandPreset? = null, list: List<BandPreset> = _userPresets.value): Boolean =
        name.trim().let { n -> list.any { it.nameDe == n && it.nameDe != old?.nameDe } }

    /** Removes one of the user's quick-select entries (and its place in the navigation). */
    fun deleteUserPreset(p: BandPreset) {
        _userPresets.value = _userPresets.value.filter { it.nameDe != p.nameDe }
        prefs.userPresets = _userPresets.value
        DigitalNav.removeFavorite(bandFavoriteKey(p))
    }

    /** Moves one of the user's entries one place up (-1) or down (+1). */
    fun moveUserPreset(p: BandPreset, by: Int) {
        val l = _userPresets.value.toMutableList()
        val i = l.indexOfFirst { it.nameDe == p.nameDe }
        val j = i + by
        if (i < 0 || j !in l.indices) return
        l.add(j, l.removeAt(i))
        _userPresets.value = l
        prefs.userPresets = l
    }

    /** Replaces a stored channel (same id). */
    fun updateMemory(m: Memory) = saveMemories(_memories.value.map { if (it.id == m.id) m else it })

    /** Removes a stored channel. */
    fun deleteMemory(m: Memory) = saveMemories(_memories.value.filter { it.id != m.id })

    /** Tunes a stored channel with its mode and width. */
    fun tuneMemory(m: Memory) = applyPreset(m.freq, m.demod, _analog.value.step.takeIf { _analog.value.demod == m.demod } ?: m.demod.defaultStep, m.bandwidth)

    /** Memory channels as JSON for sharing (import: [importMemories]). */
    fun exportMemories(): String = memoriesToJson(_memories.value)

    /** Imports channels from JSON; returns how many were added. */
    fun importMemories(json: String): Int {
        // only what the receiver can tune; a filter width out of range gets the mode's default
        val incoming = memoriesFromJson(json).filter { it.freq in MIN_FREQ_HZ..MAX_FREQ_HZ }
            .map { m -> if (m.bandwidth < 0 || m.bandwidth > 400_000) m.copy(bandwidth = m.demod.defaultBandwidth) else m }
        val existing = _memories.value
        // ids above every existing one: currentTimeMillis() + i could meet ids of an earlier import
        val base = maxOf(System.currentTimeMillis(), (existing.maxOfOrNull { it.id } ?: 0L) + 1)
        val new = incoming.filter { m -> existing.none { it.freq == m.freq && it.group == m.group } }
            .distinctBy { it.freq to it.group }
            .mapIndexed { i, m -> m.copy(id = base + i) }
        saveMemories(existing + new)
        return new.size
    }

    /** Tunes to a band plan entry. */
    fun tuneBand(b: Band) = applyPreset(b.freq, b.demod, b.step, b.bandwidth)

    // ------------------------------------------------------------------ scanner

    private val scanHost = object : Scanner.Host {
        override fun onWindow(center: Long) {
            _analog.update { it.copy(center = center) }
            scanToneSignals(null)  // the stick moves on: the channel heard last is no longer demodulated
        }

        override fun onListen(ch: ScanChannel, center: Long) {
            val bw = if (ch.demod == Demod.WFM) ch.demod.normalize(ch.bandwidth) else ch.bandwidth
            _analog.update { it.copy(freq = ch.freq, demod = ch.demod, bandwidth = bw, center = center) }
            scanToneSignals(ch.freq)  // a channel the scan stops on is decoded too
            RadioService.refresh(app)
        }

        override fun onScanStopped() {
            // back to normal listening on the last frequency with the user's squelch
            val a = _analog.value
            if (_function.value == Function.RADIO) {
                Engine.setDemod(a.demod.id, a.bandwidth)
                Engine.setSquelch(a.squelch)
                val center = Engine.analogTune(a.freq)
                _analog.update { it.copy(center = center) }
                applyFocusInput(scanEnded = true)
                scanToneSignals(a.freq)  // the decoders of the scan go on, now for the radio's channel
                scanToneHz = null
            }
        }
    }

    /** Scans the given channels (memory scan or a frequency range). Starts the radio if needed. */
    fun startScan(channels: List<ScanChannel>) {
        if (channels.isEmpty()) return
        if (_function.value != Function.RADIO) {
            startRadio()
            if (_function.value != Function.RADIO) return
        }
        startScanWhole {
            // the scanner looks at the whole band: full input while it runs, also in Fokus
            if (Engine.sampleRate() < 1_000_000) {
                Engine.setAnalogNarrow(false, true)
                _analog.update { it.copy(sampleRate = Engine.sampleRate()) }
            }
            scanner.start(channels, prefs.scanAuto, prefs.scanThreshold, prefs.scanHangMs, scanHost)
        }
    }

    /** Stops the scanner; listening continues on the last channel. */
    fun stopScan() { scanner.stop(); syncTunerWhole() }

    /** Channels of a range scan. */
    /** Zoom of the radio spectrum (1 = whole stick band), set by the screen; the scan source "Spektrum" uses it. */
    @Volatile var spectrumZoom = 1f

    /**
     * Channels in the part of the spectrum that is visible around the tuned frequency, in the
     * current step, modulation and bandwidth. Limited to the usable 80 % of the stick band.
     */
    fun visibleChannels(): List<ScanChannel> {
        val a = _analog.value
        val span = (minOf(a.sampleRate / spectrumZoom, a.sampleRate * 0.8f)).toLong()
        val step = a.step.coerceAtLeast(1_000)
        val start = ((a.freq - span / 2) / step + 1) * step
        return rangeChannels(start, a.freq + span / 2, step, a.demod, a.bandwidth)
    }

    /** The channels of a band for the scanner: from its first channel (PMR446: 446.00625, not the band edge) in its step. */
    fun bandChannels(b: app.pocketspectra.data.Band): List<ScanChannel> = rangeChannels(b.firstChannel, b.end, b.step, b.demod, b.bandwidth)

    fun rangeChannels(start: Long, end: Long, step: Int, demod: Demod, bandwidth: Int): List<ScanChannel> {
        if (end <= start || step <= 0) return emptyList()
        // 8.33 kHz air band channels are 25 kHz / 3 apart: 8333 Hz steps drift by ~760 Hz over the band
        val exact = if (step == 8_333) 25_000.0 / 3 else step.toDouble()
        val n = ((end - start) / exact).toLong().coerceAtMost(20_000)
        return (0..n).map { ScanChannel(start + kotlin.math.round(it * exact).toLong(), demod, bandwidth) }
    }

    /** Memory channels marked for scanning, optionally only one group. */
    fun memoryChannels(group: String?): List<ScanChannel> = _memories.value
        .filter { it.scan && (group == null || it.group == group) }
        .map { ScanChannel(it.freq, it.demod, it.bandwidth, it.name) }

    // ------------------------------------------------------------------ DAB

    /** Current DAB state from the engine (JSON built in dab_rx.cpp). */
    private fun parseDab(): JSONObject? = runCatching { JSONObject(String(Engine.dabState(), Charsets.UTF_8)) }.getOrNull()

    private fun services(o: JSONObject): List<DabService> {
        val a = o.optJSONArray("services") ?: return emptyList()
        return (0 until a.length()).map {
            val s = a.getJSONObject(it)
            DabService(s.getInt("sid"), s.getString("label"), s.optInt("bitrate"), s.optBoolean("plus"))
        }
    }

    /**
     * Channel scan 5A-13F: tunes every channel, waits for sync and collects the programmes.
     * The result is merged into the stored station list.
     */
    fun dabScan() {
        if (!ensureDevice(Function.DAB)) { pendingDabScan = true; return }
        switchTo(Function.DAB)
        dabStateJob?.cancel()
        dabJob?.cancel()
        dabJob = scope.launch {
            // the gain control decides again when the search ends, also when it is cancelled
            coroutineContext[Job]?.invokeOnCompletion { dabScanRelease() }
            // the scan adds to the stored list: stations not heard this time are kept
            val found = mutableListOf<DabStation>()
            val before = _dab.value.stations
            /** Stored stations plus the ones just found, without duplicates, sorted by name. */
            fun merged(): List<DabStation> {
                val m = LinkedHashMap<String, DabStation>()
                before.forEach { m["${it.sid}"] = it }
                found.forEach { m["${it.sid}"] = it }
                return m.values.sortedBy { it.label.lowercase() }
            }
            _dab.update { it.copy(scanning = true, scanProgress = 0f, scanFound = 0, current = null, dls = "", slide = null) }
            DAB_CHANNELS.forEachIndexed { idx, (name, freq) ->
                _dab.update { it.copy(scanChannel = name, scanProgress = idx.toFloat() / DAB_CHANNELS.size) }
                if (!isActive || !dabScanChannel(name, freq)) return@forEachIndexed
                // signal present: wait until the service list is complete and stable
                var stable = 0
                var lastCount = -1
                var ensemble = ""
                var list = emptyList<DabService>()
                var t = 0
                while (t < 12000 && isActive) {
                    dabScanSleep(250); t += 250
                    val o = parseDab() ?: continue
                    list = services(o)
                    ensemble = o.optString("ensemble")
                    if (list.size == lastCount && list.isNotEmpty() && ensemble.isNotEmpty()) stable += 250 else stable = 0
                    lastCount = list.size
                    if (stable >= 2000) break
                }
                list.forEach { s ->
                    if (found.none { it.sid == s.sid }) found += DabStation(s.sid, s.label, ensemble, name, s.bitrate, s.plus)
                }
                val all = merged()
                prefs.dabStations = all   // saved after every channel, also when the scan is cancelled
                _dab.update { it.copy(scanFound = found.size, stations = all) }
            }
            val all = merged()
            prefs.dabStations = all
            _dab.update {
                it.copy(
                    stations = all, scanning = false, scanProgress = 1f,
                    status = when {
                        found.isEmpty() && all.isEmpty() -> tr("Keine DAB-Sender gefunden. Antenne prüfen.")
                        found.isEmpty() -> tr("Diesmal keine Sender gefunden, die gespeicherte Liste bleibt erhalten.")
                        else -> ""
                    },
                )
            }
            withContext(Dispatchers.Main) { stop() }
        }
    }

    /** Plays a stored DAB station: tunes its channel if needed, then starts the service. */
    fun dabPlay(st: DabStation) {
        if (!ensureDevice(Function.DAB)) { resumeDab = st; pendingDabScan = false; return }
        val freq = dabChannelFreq(st.channel) ?: return
        switchTo(Function.DAB)
        prefs.lastDabSid = st.sid
        dabJob?.cancel()
        dabJob = scope.launch {
            val sameChannel = _dab.value.channel == st.channel && _dab.value.services.isNotEmpty()
            _dab.update {
                it.copy(current = st, dls = "", slide = null, audioMode = "", status = tr("Verbinde mit {0} …", st.label))
            }
            if (!sameChannel) {
                _dab.update { it.copy(channel = st.channel, services = emptyList(), ensemble = "") }
                Engine.dabTune(freq, false)
            } else {
                Engine.dabStopAudio()
            }
            startDabStatePolling()
            var t = 0
            while (isActive && t < 15000) {
                val o = parseDab()
                if (o != null && services(o).any { it.sid == st.sid }) {
                    if (Engine.dabPlay(st.sid)) {
                        _dab.update { it.copy(status = "") }
                        return@launch
                    }
                }
                delay(200); t += 200
            }
            _dab.update { it.copy(status = tr("Sender nicht empfangbar. Antenne prüfen oder Suchlauf wiederholen.")) }
        }
    }

    /** While DAB plays: refreshes signal, text (DLS) and slideshow twice a second. */
    private fun startDabStatePolling() {
        if (dabStateJob?.isActive == true) return
        dabStateJob = scope.launch {
            while (isActive) {
                try {
                    val o = parseDab()
                    if (o != null) {
                        val slideId = o.optInt("slideId")
                        var slide = _dab.value.slide
                        if (slideId != lastSlideId) {
                            lastSlideId = slideId
                            val bytes = Engine.dabSlide()
                            slide = if (bytes.isEmpty()) null
                            else runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                        }
                        val dlsChanged = o.optString("dls") != _dab.value.dls
                        _dab.update {
                            it.copy(
                                ensemble = o.optString("ensemble"),
                                services = services(o),
                                dls = o.optString("dls"),
                                audioMode = o.optString("mode"),
                                snr = o.optDouble("snr", 0.0).toFloat(),
                                sync = o.optInt("sync") == 1,
                                signal = o.optInt("signal", -1),
                                slide = slide,
                            )
                        }
                        if (dlsChanged) RadioService.refresh(app)  // DAB text on the lock screen
                        calibrateDab(o)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    loopError("DAB-Status", e)  // one bad round must not end the loop
                }
                delay(500)
            }
        }
    }

    /** Clears the stored DAB station list. */
    fun removeDabStations() {
        prefs.dabStations = emptyList()
        prefs.dabFavorites = emptySet()
        _dab.update { it.copy(stations = emptyList(), favorites = emptySet()) }
    }

    /** Marks/unmarks a DAB station as favourite (shown at the top). */
    fun toggleDabFavorite(sid: Int) {
        val f = _dab.value.favorites.let { if (sid in it) it - sid else it + sid }
        prefs.dabFavorites = f
        _dab.update { it.copy(favorites = f) }
    }

    // ------------------------------------------------------------------ ISM / rtl_433

    /** Frequency for the 433 MHz decoder (433.92 / 868.3 / 315 / 915 MHz); restarts it if running. */
    fun setIsmFreq(hz: Long) {
        _ismFreq.value = hz
        prefs.ismFreq = hz
        if (_function.value == Function.ISM) startIsm()
    }

    /** Switches rtl_433 between device decoding and signal analysis (-A). */
    fun setIsmAnalyze(on: Boolean) {
        _ismAnalyze.value = on
        if (_function.value == Function.ISM) startIsm()
    }

    /** Starts rtl_433 on the raw sample FIFO. */
    fun startIsm() {
        if (!ensureDevice(Function.ISM)) return
        switchTo(Function.ISM)
        Engine.setHwFrequency(_ismFreq.value)
        rtl433.start(_ismFreq.value, _ismAnalyze.value)
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ ADS-B / dump1090

    /** Allows/forbids online lookups of photo, type and route for aircraft. */
    fun setAdsbOnline(on: Boolean) {
        prefs.adsbOnline = on
        aircraftDb.enabled = on
    }

    /** Starts dump1090 at 1090 MHz; the last known location is used for range and the map. */
    fun startAdsb() {
        if (!ensureDevice(Function.ADSB)) return
        switchTo(Function.ADSB)
        Engine.setHwFrequency(1_090_000_000L)
        adsb.start(lastLocation())
        RadioService.refresh(app)
    }

    /**
     * Phone position: last fix of any provider (works offline with GPS), otherwise the last
     * position stored in the settings (also set by hand). Null if never known.
     */
    @SuppressLint("MissingPermission")
    fun lastLocation(fromPhone: Boolean = false): Pair<Double, Double>? {
        // entered by hand (an antenna on the roof, a stick over rtl_tcp): kept until «Bestimmen»
        // asks for the phone's position again ([fromPhone])
        if (fromPhone) prefs.obsManual = false
        if (prefs.obsManual) {
            val lat = prefs.obsLat
            val lon = prefs.obsLon
            if (!lat.isNaN() && !lon.isNaN()) return lat to lon
        }
        val granted = app.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val fix = if (granted) {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.getProviders(true)
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
                ?.let { it.latitude to it.longitude }
        } else null
        if (fix != null) {
            prefs.obsLat = fix.first
            prefs.obsLon = fix.second
            return fix
        }
        val lat = prefs.obsLat
        val lon = prefs.obsLon
        return if (lat.isNaN() || lon.isNaN()) null else lat to lon
    }

    /** Location entered by hand (used when the phone has no position). */
    fun setManualLocation(lat: Double, lon: Double) {
        prefs.obsLat = lat
        prefs.obsLon = lon
        prefs.obsManual = true
    }

    // ------------------------------------------------------------------ Pager / multimon-ng

    /**
     * Tunes the analog receiver of a data function (pager, TETRA, Tetrapol, P25); the spectrum of
     * its screen reads the stick's centre and rate from [analog].
     */
    private fun tuneShown(hz: Long) {
        val center = Engine.analogTune(hz)
        _analog.update { it.copy(center = center, sampleRate = Engine.sampleRate()) }
    }

    /** Pager frequency; retunes at once if the pager decoder is running. */
    fun setPagerFreq(hz: Long) {
        _pagerFreq.value = hz
        prefs.pagerFreq = hz
        if (_function.value == Function.PAGER) {
            if (_pagerWide.value) { startPager(); return }  // other channels: start anew
            tuneShown(hz)
            pager.retune(hz)  // no restart of multimon-ng: it decodes whatever the tap delivers
            _pagerChannels.value = listOf(hz)
        }
    }

    /** Pager wideband on/off; a running pager starts anew in the chosen mode. */
    fun setPagerWide(on: Boolean) {
        _pagerWide.value = on
        prefs.pagerWide = on
        if (_function.value == Function.PAGER) startPager()
    }

    /** Lets the user hear the pager channel (normally muted, the data tones are loud). */
    fun setPagerListen(on: Boolean) {
        _pagerListen.value = on
        // the switch is in the pager header also while another function plays
        if (_function.value == Function.PAGER) Engine.setAudioMuted(!on)
        updateFocus()
    }

    /** NFM receiver with the discriminator tap into multimon-ng (POCSAG/FLEX). */
    fun startPager() {
        if (!ensureDevice(Function.PAGER)) return
        switchTo(Function.PAGER)
        Engine.setDemod(Demod.NFM.id, 12_500)
        Engine.setSquelch(-200f)  // data must never be squelched
        Engine.setAudioMuted(!_pagerListen.value)
        Engine.setAnalogNarrow(narrowInput(), true)
        tuneShown(_pagerFreq.value)
        val wide = if (_pagerWide.value) pagerWideChannels(_pagerFreq.value) else emptyList()
        if (wide.size > 1) {
            pager.retune(_pagerFreq.value)
            pager.startWide(wide)
            _pagerChannels.value = wide
        } else {
            pager.start(_pagerFreq.value)
            _pagerChannels.value = listOf(_pagerFreq.value)
        }
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ APRS and packet radio (multimon-ng AFSK1200, own G3RUH 9600)

    private val _aprsFreq = MutableStateFlow(144_800_000L)
    /** APRS frequency: 144.800 MHz in Europe, 144.390 MHz in North America. */
    val aprsFreq: StateFlow<Long> = _aprsFreq

    /** APRS frequency (144.800 / 144.390 MHz …); restarts the decoder if running. */
    fun setAprsFreq(hz: Long) {
        _aprsFreq.value = hz
        prefs.aprsFreq = hz
        if (_function.value == Function.APRS) startAprs()
    }

    private val _aprsBaud = MutableStateFlow(1200)
    /** Packet speed: 1200 Bd (AFSK, APRS on 2 m) or 9600 Bd (G3RUH FSK, 70 cm and satellites). */
    val aprsBaud: StateFlow<Int> = _aprsBaud

    /** Packet speed 1200 or 9600 Bd; restarts the decoder if running. */
    fun setAprsBaud(baud: Int) {
        _aprsBaud.value = baud
        prefs.aprsBaud = baud
        if (_function.value == Function.APRS) startAprs()
    }

    /**
     * NFM receiver; 1200 Bd: 12.5 kHz filter and the discriminator tap into multimon-ng in APRS
     * mode. 9600 Bd: 20 kHz filter (deviation 3 kHz + 4.8 kHz signal + 2 kHz offset on each
     * side) and the engine's own decoder.
     */
    fun startAprs() {
        if (!ensureDevice(Function.APRS)) return
        switchTo(Function.APRS)
        val baud = _aprsBaud.value
        Engine.setDemod(Demod.NFM.id, if (baud == 9600) 20_000 else 12_500)
        Engine.setSquelch(-200f)
        Engine.setAudioMuted(true)  // the data bursts are loud and unpleasant
        Engine.analogTune(_aprsFreq.value)
        aprs.start(lastLocation(), baud)?.let { Engine.setPcmTap(it) }
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ Radiosondes (own RS41 decoder)

    private val _sondeFreq = MutableStateFlow(403_000_000L)
    /** Frequency of the sonde (400-406 MHz, each launch site has its own). */
    val sondeFreq: StateFlow<Long> = _sondeFreq

    /** Radiosonde frequency; retunes if running (a running frequency search stops: the user chose). */
    fun setSondeFreq(hz: Long) {
        _sondeFreq.value = hz
        prefs.sondeFreq = hz
        if (_function.value == Function.SONDE) {
            sondeChannelChanged()
            if (sondeScanner.running) sondeScanner.stop()  // onScanStopped tunes to hz
            else tuneSonde()
        }
    }

    /** channel filter for the sonde type heard on the current channel */
    private val sondeFilter = SondeFilter()

    /** Another channel: the filter starts on the search width, an unnamed sonde is forgotten. */
    private fun sondeChannelChanged() {
        sondeFilter.reset()
        sonde.retuned()
    }

    /** NFM on [sondeFreq] with the filter of the type heard there, no squelch, audio muted (the data is loud and unpleasant). */
    private fun tuneSonde() {
        Engine.setDemod(Demod.NFM.id, sondeFilter.width)
        Engine.setSquelch(-200f)
        Engine.setAudioMuted(true)
        Engine.analogTune(_sondeFreq.value)
    }

    /**
     * NFM with the sonde decoders (RS41, DFM, M10, M20) on the discriminator; audio muted. The fine
     * tuning is always on: a sonde or a stick is often some kHz beside the frequency, and sondes
     * drift. With the sonde decoders on it follows the frames of the sonde only (AnalogRx::afcUpdate).
     */
    fun startSonde() {
        if (!ensureDevice(Function.SONDE)) return
        switchTo(Function.SONDE)
        Engine.setAfc(true)
        sondeChannelChanged()
        tuneSonde()
        // M10 and M20 are wider than the search filter: switch when their frame starts arrive
        sonde.onPoll = {
            sondeFilter.update(Engine.sondeSyncCounts())?.let {
                AppLog.i("Sonde: Kanalfilter $it Hz")
                if (_function.value == Function.SONDE) Engine.setDemod(Demod.NFM.id, it)
            }
        }
        sonde.start(lastLocation())
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ Radiosonde frequency search

    val sondeScanner by lazy { Scanner(scope) }

    /** raster frequency of the sonde the search found (0 = none) */
    @Volatile private var sondeFoundFreq = 0L

    private val sondeScanHost = object : Scanner.Host {
        override fun onWindow(center: Long) {}

        override fun onListen(ch: ScanChannel, center: Long) {
            sondeChannelChanged()
        }

        override fun onScanStopped() {
            // found: stays on that channel; stopped by the user: back to the frequency set before
            val found = sondeFoundFreq
            sondeFoundFreq = 0
            if (_function.value != Function.SONDE) return
            if (found != 0L) {
                AppLog.i("Sondensuche: Sonde auf $found Hz")
                _sondeFreq.value = found
                prefs.sondeFreq = found
                RadioService.refresh(app)
            } else sondeChannelChanged()  // back on the frequency set before
            tuneSonde()
        }
    }

    private val sondeActivity = SyncActivity(
        { Engine.sondeSyncs() }, SondeSearch.VERIFY_MS, SondeSearch.ACTIVE_MS, { Engine.afcHz() }, onFound = { sondeFoundFreq = it },
    ).apply {
        // a sonde just after launch may not decode within the 3.5 s check: three sweeps before a skip
        failsToSkip = 3
    }

    /**
     * Searches 400-406 MHz for a sonde (starts the sonde function if needed): the scanner looks at
     * every carrier above the noise for up to 3.5 s, the fine tuning pulling the receiver onto a
     * signal beside the raster. The first one with frame headers ends the search; the raster
     * frequency next to where the signal really sits becomes [sondeFreq] and the decoder goes on there. Carriers without headers
     * (sondes of other types, interference) are listed as not decoded. Channels of sondes already
     * in the list are left out, so a second search finds a second sonde.
     */
    fun startSondeScan() {
        if (_function.value != Function.SONDE) {
            startSonde()
            if (_function.value != Function.SONDE) return
        }
        sondeFoundFreq = 0
        sondeChannelChanged()
        val channels = SondeSearch.channels(sondeScanner.state.value.hits.filter { !it.unverified }.map { it.freq })
        AppLog.i("Sondensuche: ${countOf(channels.size, "Kanal", "Kanäle")}")
        startScanWhole { sondeScanner.start(channels, true, prefs.scanThreshold, 5000, sondeScanHost, sondeActivity) }
    }

    /** Ends the frequency search and returns to the frequency set before. */
    fun stopSondeScan() { sondeScanner.stop(); syncTunerWhole() }

    // ------------------------------------------------------------------ VDL2 (own decoder)

    private val _vdl2Freq = MutableStateFlow(136_975_000L)
    /** VDL2 channel: 136.975 MHz is the common signalling channel, others are used in Europe too. */
    val vdl2Freq: StateFlow<Long> = _vdl2Freq

    /** VDL2 channel; restarts the decoder if running. */
    fun setVdl2Freq(hz: Long) {
        _vdl2Freq.value = hz
        prefs.vdl2Freq = hz
        if (_function.value == Function.VDL2) startVdl2()
    }

    /** AM 25 kHz channel filter with the D8PSK decoder on the complex samples; no AFC, no audio. */
    fun startVdl2() {
        if (!ensureDevice(Function.VDL2)) return
        switchTo(Function.VDL2)
        Engine.setDemod(Demod.AM.id, 25_000)
        Engine.setSquelch(-200f)
        Engine.setAudioMuted(true)
        Engine.setAfc(false)
        Engine.analogTune(_vdl2Freq.value)
        vdl2.start(_vdl2Freq.value)
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ TETRA (own decoder, network display)

    private val _tetraFreq = MutableStateFlow(392_500_000L)
    /** Tuned TETRA carrier (25 kHz raster). */
    val tetraFreq: StateFlow<Long> = _tetraFreq
    private val _tetraSearching = MutableStateFlow(false)
    /** True while the carrier search steps through the band. */
    val tetraSearching: StateFlow<Boolean> = _tetraSearching
    private var tetraSearch: Job? = null

    /** TETRA carrier; restarts the decoder if running (and ends a search). */
    fun setTetraFreq(freq: Long) {
        val hz = freq.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
        tetraSearch?.cancel()
        tetraSearch = null
        _tetraSearching.value = false
        syncTunerWhole()
        _tetraFreq.value = hz
        prefs.tetraFreq = hz
        if (_function.value == Function.TETRA) startTetra()
    }

    /** AM 25 kHz channel filter with the pi/4-DQPSK decoder on the complex samples; no AFC, no audio. */
    fun startTetra() {
        if (!ensureDevice(Function.TETRA)) return
        if (_function.value != Function.TETRA) switchTo(Function.TETRA)
        Engine.setDemod(Demod.AM.id, 25_000)
        Engine.setSquelch(-200f)
        Engine.setAudioMuted(true)
        Engine.setAfc(false)
        tuneShown(_tetraFreq.value)
        tetra.start(_tetraFreq.value)
        RadioService.refresh(app)
    }

    /**
     * Steps from the tuned carrier upwards in 25 kHz steps to [toHz] and stays on the first carrier
     * whose SYNC decodes; the next round starts at [fromHz] (the band's start). A carrier with
     * bursts gets more time than an empty one.
     */
    fun searchTetra(toHz: Long, fromHz: Long = _tetraFreq.value) {
        if (_function.value != Function.TETRA) startTetra()
        if (_function.value != Function.TETRA) return
        tetraSearch?.cancel()
        _tetraSearching.value = true
        syncTunerWhole()
        tetraSearch = scope.launch {
            var f = _tetraFreq.value
            // round after round until a cell is found or the search is stopped
            while (isActive) {
                if (f > toHz) f = fromHz
                // each step on the main thread, where leaving TETRA cancels the search: a step
                // either runs before that or not at all (never retunes the next function)
                val stepped = withContext(Dispatchers.Main) {
                    if (!isActive || _function.value != Function.TETRA) return@withContext false
                    _tetraFreq.value = f
                    tuneShown(f)
                    tetra.start(f)
                    true
                }
                if (!stepped) return@launch
                var waited = 0
                while (waited < 2500) {
                    delay(250)
                    waited += 250
                    val st = tetra.stats.value
                    if (tetra.cell.value.valid) break
                    if (waited >= 750 && st.bursts == 0L) break  // nothing like TETRA here
                }
                if (tetra.cell.value.valid) break
                f = nextSearchHz(f, 25_000, fromHz, toHz)
            }
            withContext(Dispatchers.Main) {
                if (!isActive) return@withContext  // the canceller reset the state already
                prefs.tetraFreq = _tetraFreq.value
                _tetraSearching.value = false
                syncTunerWhole()
                tetraSearch = null
            }
        }
    }

    /**
     * The search's next frequency after [f]: one [step] up, past [toHz] back to [fromHz]. Started
     * at the band's end, a round so goes through the band instead of retuning the same carrier.
     */
    internal fun nextSearchHz(f: Long, step: Long, fromHz: Long, toHz: Long): Long = (f + step).let { if (it > toHz) fromHz else it }

    // ------------------------------------------------------------------ Tetrapol (own decoder, network display)

    private val _tetrapolFreq = MutableStateFlow(380_000_000L)
    /** Tuned Tetrapol carrier. */
    val tetrapolFreq: StateFlow<Long> = _tetrapolFreq
    private val _tetrapolRaster = MutableStateFlow(12_500)
    /** Channel raster for the steps and the search: 10 or 12.5 kHz (TETRAPOL PAS 0001-2 4.1). */
    val tetrapolRaster: StateFlow<Int> = _tetrapolRaster
    private val _tetrapolSearching = MutableStateFlow(false)
    /** True while the carrier search steps through the range. */
    val tetrapolSearching: StateFlow<Boolean> = _tetrapolSearching
    private var tetrapolSearch: Job? = null

    /** Tetrapol carrier; restarts the decoder if running (and ends a search). */
    fun setTetrapolFreq(hz: Long) {
        tetrapolSearch?.cancel()
        tetrapolSearch = null
        _tetrapolSearching.value = false
        syncTunerWhole()
        _tetrapolFreq.value = hz
        prefs.tetrapolFreq = hz
        if (_function.value == Function.TETRAPOL) startTetrapol()
    }

    fun setTetrapolRaster(hz: Int) {
        _tetrapolRaster.value = hz
        prefs.tetrapolRaster = hz
    }

    /** NFM 12.5 kHz channel filter with the GMSK decoder on the complex samples; no AFC, no audio. */
    fun startTetrapol() {
        if (!ensureDevice(Function.TETRAPOL)) return
        if (_function.value != Function.TETRAPOL) switchTo(Function.TETRAPOL)
        Engine.setDemod(Demod.NFM.id, 12_500)
        Engine.setSquelch(-200f)
        Engine.setAudioMuted(true)
        Engine.setAfc(false)
        tuneShown(_tetrapolFreq.value)
        tetrapol.start(_tetrapolFreq.value)
        RadioService.refresh(app)
    }

    /**
     * Steps from [fromHz] to [toHz] in the chosen raster and stays on the first carrier whose
     * D_SYSTEM_INFO is shown. A Tetrapol carrier (frame synchronisation found) gets up to 6 s for
     * its broadcast channel, which repeats every 2 s; anything else 0.5 s.
     */
    fun searchTetrapol(fromHz: Long, toHz: Long) {
        _tetrapolFreq.value = fromHz
        if (_function.value != Function.TETRAPOL) startTetrapol()
        if (_function.value != Function.TETRAPOL) return
        tetrapolSearch?.cancel()
        _tetrapolSearching.value = true
        syncTunerWhole()
        val step = _tetrapolRaster.value.toLong()
        tetrapolSearch = scope.launch {
            var f = fromHz
            // round after round until a carrier is found or the search is stopped
            while (isActive) {
                if (f > toHz) f = fromHz
                // each step on the main thread, where leaving Tetrapol cancels the search: a step
                // either runs before that or not at all (never retunes the next function)
                val stepped = withContext(Dispatchers.Main) {
                    if (!isActive || _function.value != Function.TETRAPOL) return@withContext false
                    _tetrapolFreq.value = f
                    tuneShown(f)
                    tetrapol.start(f)
                    true
                }
                if (!stepped) return@launch
                var waited = 0
                while (waited < 6000) {
                    delay(250)
                    waited += 250
                    if (tetrapol.cell.value.valid) break
                    if (waited >= 500 && !tetrapol.stats.value.locked) break  // no Tetrapol frames here
                }
                if (tetrapol.cell.value.valid) break
                f += step
            }
            withContext(Dispatchers.Main) {
                if (!isActive) return@withContext  // the canceller reset the state already
                prefs.tetrapolFreq = _tetrapolFreq.value
                _tetrapolSearching.value = false
                syncTunerWhole()
                tetrapolSearch = null
            }
        }
    }

    // ------------------------------------------------------------------ P25 (own decoder, network display)

    private val _p25Freq = MutableStateFlow(380_000_000L)
    /** Tuned P25 carrier. */
    val p25Freq: StateFlow<Long> = _p25Freq
    private val _p25Raster = MutableStateFlow(12_500)
    /** Raster for the steps and the search: 6.25 or 12.5 kHz. */
    val p25Raster: StateFlow<Int> = _p25Raster
    private val _p25Searching = MutableStateFlow(false)
    /** True while the carrier search steps through the range. */
    val p25Searching: StateFlow<Boolean> = _p25Searching
    private var p25Search: Job? = null

    /** P25 carrier; restarts the decoder if running (and ends a search). */
    fun setP25Freq(hz: Long) {
        p25Search?.cancel()
        p25Search = null
        _p25Searching.value = false
        syncTunerWhole()
        _p25Freq.value = hz
        prefs.p25Freq = hz
        if (_function.value == Function.P25) startP25()
    }

    fun setP25Raster(hz: Int) {
        _p25Raster.value = hz
        prefs.p25Raster = hz
    }

    /** NFM 12.5 kHz channel filter with the 4800 symbol/s decoder on the complex samples; no AFC, no audio. */
    fun startP25() {
        if (!ensureDevice(Function.P25)) return
        if (_function.value != Function.P25) switchTo(Function.P25)
        Engine.setDemod(Demod.NFM.id, 12_500)
        Engine.setSquelch(-200f)
        Engine.setAudioMuted(true)
        Engine.setAfc(false)
        tuneShown(_p25Freq.value)
        p25.start(_p25Freq.value)
        RadioService.refresh(app)
    }

    /**
     * Steps from [fromHz] to [toHz] in the chosen raster and stays on the first control channel whose
     * site broadcasts are shown. A P25 carrier (frame sync with a valid NID) gets up to 5 s, a carrier
     * that only carries voice or data is passed; anything else 0.4 s.
     */
    fun searchP25(fromHz: Long, toHz: Long) {
        _p25Freq.value = fromHz
        if (_function.value != Function.P25) startP25()
        if (_function.value != Function.P25) return
        p25Search?.cancel()
        _p25Searching.value = true
        syncTunerWhole()
        val step = _p25Raster.value.toLong()
        p25Search = scope.launch {
            var f = fromHz
            // round after round until a carrier is found or the search is stopped
            while (isActive) {
                if (f > toHz) f = fromHz
                // each step on the main thread, where leaving P25 cancels the search: a step
                // either runs before that or not at all (never retunes the next function)
                val stepped = withContext(Dispatchers.Main) {
                    if (!isActive || _function.value != Function.P25) return@withContext false
                    _p25Freq.value = f
                    tuneShown(f)
                    p25.start(f)
                    true
                }
                if (!stepped) return@launch
                var waited = 0
                while (waited < 5000) {
                    delay(200)
                    waited += 200
                    if (p25.site.value.valid) break
                    val st = p25.stats.value
                    if (waited >= 400 && st.syncs == 0L) break                  // no P25 frames here
                    if (waited >= 1600 && !st.controlChannel) break             // voice or data only
                }
                if (p25.site.value.valid) break
                f += step
            }
            withContext(Dispatchers.Main) {
                if (!isActive) return@withContext  // the canceller reset the state already
                prefs.p25Freq = _p25Freq.value
                _p25Searching.value = false
                syncTunerWhole()
                p25Search = null
            }
        }
    }

    // ------------------------------------------------------------------ MPT1327 (own decoder, control channel display)

    private val _mpt1327Freq = MutableStateFlow(170_000_000L)
    /** Tuned MPT1327 channel. */
    val mpt1327Freq: StateFlow<Long> = _mpt1327Freq

    /** MPT1327 channel; restarts the decoder if running. */
    fun setMpt1327Freq(hz: Long) {
        _mpt1327Freq.value = hz
        prefs.mpt1327Freq = hz
        if (_function.value == Function.MPT1327) startMpt1327()
    }

    /** NFM 12.5 kHz channel filter with the 1200 bit/s FFSK decoder on the complex samples; no AFC, no audio. */
    fun startMpt1327() {
        if (!ensureDevice(Function.MPT1327)) return
        if (_function.value != Function.MPT1327) switchTo(Function.MPT1327)
        Engine.setDemod(Demod.NFM.id, 12_500)
        Engine.setSquelch(-200f)
        Engine.setAudioMuted(true)
        Engine.setAfc(false)
        tuneShown(_mpt1327Freq.value)
        mpt1327.start()
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ DMR / dPMR / M17 (own decoders, mbelib, codec2), D-STAR / YSF (signalling only)

    /** Functions whose sound the user listens to; D-STAR and System Fusion are read without voice and stay silent. */
    fun playsAudio(f: Function) = f == Function.RADIO || f == Function.DAB || (f == Function.DIGIVOICE && _voiceMode.value.speech)

    /** Plays something now: the listening functions, and the data functions with "listen" on (they keep receiving when another app takes the sound). */
    private fun wantsFocus(f: Function) = playsAudio(f) ||
        (f == Function.PAGER && _pagerListen.value) || (f == Function.SSTV && _sstvListen.value) || (f == Function.FT8 && _ft8Listen.value) ||
        (f == Function.FAX && _faxListen.value) || (f == Function.RTTY && _rttyListen.value) || (f == Function.DCF77 && _dcf77Listen.value)

    private val _playsSound = MutableStateFlow(false)

    /**
     * Whether the running function plays sound now: the listening functions and the data
     * functions with "Mithören" on. Follows the function, the voice mode and the listen switches;
     * the audio focus follows it, and so should anything else that depends on sound being played
     * (e.g. a foreground service type for media playback).
     */
    val playsSound: StateFlow<Boolean> = _playsSound

    /** Takes or lets go of the audio focus for what plays now: function start, voice mode, listen switches. */
    private fun updateFocus() {
        val f = _function.value
        _playsSound.value = f != Function.IDLE && wantsFocus(f)
        if (f == Function.IDLE) return
        if (wantsFocus(f)) requestFocus() else abandonFocus()
    }

    private val _voiceFreq = MutableStateFlow(438_000_000L)
    val voiceFreq: StateFlow<Long> = _voiceFreq
    private val _voiceMode = MutableStateFlow(VoiceMode.DMR)
    val voiceMode: StateFlow<VoiceMode> = _voiceMode

    private val _voiceCenter = MutableStateFlow(0L)
    /** Stick centre and sample rate while DMR/dPMR runs (for the spectrum). */
    val voiceCenter: StateFlow<Long> = _voiceCenter
    private val _voiceRate = MutableStateFlow(NativeSdr.RATE_ANALOG)
    val voiceRate: StateFlow<Int> = _voiceRate

    /** DMR/dPMR frequency; retunes if running (a running channel scan stops: the user chose). */
    fun setVoiceFreq(hz: Long) {
        _voiceFreq.value = hz
        prefs.voiceFreq = hz
        voice.freq = hz
        if (_function.value == Function.DIGIVOICE) {
            if (voiceScanner.running) voiceScanner.stop()  // onScanStopped tunes to hz
            else tuneVoice()
        }
    }

    /** Switches between DMR, dPMR, NXDN48, NXDN96, D-STAR, System Fusion and M17. */
    fun setVoiceMode(m: VoiceMode) {
        _voiceMode.value = m
        prefs.voiceMode = m.name
        voiceScanner.releaseSkipped()  // a channel without DMR sync may well carry dPMR or M17
        if (_function.value == Function.DIGIVOICE) {
            voiceScanner.stop()
            startDigitalVoice()
            updateFocus()  // D-STAR/YSF are silent, DMR/dPMR/M17 speak: switchTo did not run
        }
    }

    private val _voiceSquelch = MutableStateFlow(-100f)
    /** DMR/dPMR squelch threshold in dB (-100 = off): mutes the speech of weak signals */
    val voiceSquelch: StateFlow<Float> = _voiceSquelch

    private fun voiceSquelchNative() = _voiceSquelch.value.let { if (it <= -99f) -200f else it }

    /** Sets the DMR/dPMR squelch; applies at once on a fixed channel (the channel scan mutes by itself). */
    fun setVoiceSquelch(db: Float) {
        _voiceSquelch.value = db
        prefs.voiceSquelch = db
        if (_function.value == Function.DIGIVOICE && !voiceScanner.running) Engine.setSquelch(voiceSquelchNative())
    }

    private val _voiceBw = MutableStateFlow(0)
    /** DMR/dPMR channel filter chosen by the user, 0 = automatic */
    val voiceBw: StateFlow<Int> = _voiceBw

    /**
     * Channel filter: the user's choice, or automatically DMR 12.5 kHz, dPMR 8 kHz, NXDN48 8 kHz, NXDN96
     * 12.5 kHz, D-STAR 8 kHz, M17 10 kHz, System Fusion 12.5 kHz (best in the host tests: narrower cuts the signal, above all one
     * that is off its frequency; wider lets in noise and neighbours).
     */
    fun voiceFilter() = _voiceBw.value.takeIf { it > 0 } ?: _voiceMode.value.filter

    /** The channel filter "Auto" picks for [m]. */
    fun autoFilter(m: VoiceMode) = m.filter

    /** Sets the DMR/dPMR channel filter (0 = automatic); applies at once on a fixed channel. */
    fun setVoiceBw(hz: Int) {
        _voiceBw.value = hz
        prefs.voiceBw = hz
        if (_function.value == Function.DIGIVOICE && !voiceScanner.running) Engine.setDemod(Demod.NFM.id, voiceFilter())
    }

    /**
     * Listens on the fixed channel [voiceFreq]. Only one narrow channel is needed, so the stick
     * runs at 240 kS/s instead of 1.92 MS/s: 1/8 of the USB data and far less computing; the
     * spectrum then shows 240 kHz around the channel.
     */
    private fun tuneVoice() {
        Engine.setDemod(Demod.NFM.id, voiceFilter())
        Engine.setAnalogNarrow(true, true)
        _voiceCenter.value = Engine.analogTune(_voiceFreq.value)
        _voiceRate.value = Engine.sampleRate()
    }

    /** NFM (channel filter by mode) with the decoder on the discriminator; speech via mbelib (DMR/dPMR/NXDN) or codec2 (M17), D-STAR/YSF silent. */
    fun startDigitalVoice() {
        if (!ensureDevice(Function.DIGIVOICE)) return
        switchTo(Function.DIGIVOICE)
        val m = _voiceMode.value
        Engine.setSquelch(voiceSquelchNative())
        Engine.setAudioMuted(false)
        voice.freq = _voiceFreq.value
        tuneVoice()
        voice.start(m)
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ DMR / dPMR channel scan

    /** A band for the channel scan; [raster] = channel spacing. */
    data class VoiceBand(val name: String, val from: Long, val to: Long, val raster: Int)

    /** Bands for the current mode, plus "around the frequency" (±500 kHz). */
    fun voiceBands(): List<VoiceBand> {
        val f = _voiceFreq.value
        val around = VoiceBand("± 500 kHz", f - 500_000, f + 500_000, _voiceMode.value.raster)
        val amateur = listOf(
            VoiceBand("70 cm", 438_000_000, 439_500_000, 12_500),
            VoiceBand("2 m", 145_587_500, 145_787_500, 12_500),
        )
        return when (_voiceMode.value) {
            VoiceMode.DMR -> amateur + VoiceBand("PMR446", Pmr446.FIRST_12K5, Pmr446.LAST_12K5, Pmr446.RASTER_12K5) + around
            VoiceMode.DPMR -> listOf(VoiceBand("PMR446", Pmr446.FIRST_6K25, Pmr446.LAST_6K25, Pmr446.RASTER_6K25), around)
            // NXDN is mostly professional (business bands, too wide to search at once): the amateur
            // repeater segments, where NXDN repeaters share the DMR channels; NXDN48 on the 6.25 kHz
            // raster, which finds the 12.5 kHz channels as well
            VoiceMode.NXDN48 -> amateur.map { it.copy(raster = 6_250) } + around
            VoiceMode.NXDN96 -> amateur + around
            // D-STAR, System Fusion and M17 are amateur systems: the repeater segments already offered
            // for DMR (repeaters of all of them share them), no band of their own was researched
            VoiceMode.DSTAR, VoiceMode.YSF, VoiceMode.M17 -> amateur + around
        }
    }

    /** The own range of the search for the current mode: the one the user stored for it, else 1 MHz from the frequency. */
    fun voiceRange(): VoiceRange =
        VoiceRange.decode(prefs.voiceRange(_voiceMode.value.name)) ?: VoiceRange.default(_voiceMode.value, _voiceFreq.value)

    /** Stores [r] as the own range of the current mode (only a range that can be searched). */
    fun setVoiceRange(r: VoiceRange) {
        if (VoiceRange.check(r.from, r.to, r.raster) == null) prefs.setVoiceRange(_voiceMode.value.name, r.encode())
    }

    /** The own range as a band for [startVoiceScan]. */
    fun voiceRangeBand(r: VoiceRange) = VoiceBand(tr("Eigener Bereich"), r.from, r.to, r.raster)

    val voiceScanner by lazy { Scanner(scope) }

    private val voiceScanHost = object : Scanner.Host {
        override fun onWindow(center: Long) {
            _voiceCenter.value = center
        }

        override fun onListen(ch: ScanChannel, center: Long) {
            _voiceFreq.value = ch.freq
            voice.freq = ch.freq
            _voiceCenter.value = center
            RadioService.refresh(app)
        }

        override fun onScanStopped() {
            // stays on the last channel (or the one the user tapped) with the narrow input
            if (_function.value == Function.DIGIVOICE) {
                prefs.voiceFreq = _voiceFreq.value
                Engine.setAudioMuted(false)
                Engine.setSquelch(voiceSquelchNative())
                tuneVoice()
            }
        }
    }

    /**
     * A channel counts when sync words of the chosen mode arrive: within 0.8 s to stop, within
     * 1 s to stay. D-STAR gets 1.1 s to stop: joined in the middle of a transmission, its sync
     * comes every 0.42 s and counts from the second one. M17 counts frames that passed their checks, 25 per second.
     */
    private val voiceActivity = object : Scanner.Activity {
        private var lastCount = 0L
        private var lastSeen = 0L

        override suspend fun verify(): Boolean {
            val start = Engine.voiceSyncs()
            repeat(if (_voiceMode.value == VoiceMode.DSTAR) 55 else 40) {
                kotlinx.coroutines.delay(20)
                if (Engine.voiceSyncs() > start) {
                    lastCount = Engine.voiceSyncs()
                    lastSeen = System.currentTimeMillis()
                    return true
                }
            }
            return false
        }

        override fun active(): Boolean {
            val c = Engine.voiceSyncs()
            val now = System.currentTimeMillis()
            if (c != lastCount) {
                lastCount = c
                lastSeen = now
            }
            return now - lastSeen < 1000
        }
    }

    /**
     * Channel scan over [band]: the stick returns to the full 1.92 MHz, the scanner looks at all
     * channels of a window in the spectrum and stops on channels that carry sync words of the chosen mode.
     * It listens until the channel has been quiet for 2 s, then goes on.
     */
    fun startVoiceScan(band: VoiceBand) {
        if (_function.value != Function.DIGIVOICE) {
            startDigitalVoice()
            if (_function.value != Function.DIGIVOICE) return
        }
        val channels = VoiceRange.channels(band.from, band.to, band.raster).map { ScanChannel(it, Demod.NFM, voiceFilter()) }
        Engine.setAnalogNarrow(false, true)
        _voiceRate.value = Engine.sampleRate()
        AppLog.i("Kanalsuche ${_voiceMode.value.label} ${band.name}: ${countOf(channels.size, "Kanal", "Kanäle")}")
        startScanWhole { voiceScanner.start(channels, true, prefs.scanThreshold, 2000, voiceScanHost, voiceActivity) }
    }

    /** Ends the channel scan and stays on the channel heard last. */
    fun stopVoiceScan() { voiceScanner.stop(); syncTunerWhole() }

    // ------------------------------------------------------------------ SSTV (Robot36 decoder)

    /** SSTV frequency and mode (NFM on VHF/UHF e.g. ISS, USB on shortwave). */
    fun setSstv(freq: Long, demod: Demod) {
        _sstvFreq.value = freq
        _sstvDemod.value = demod
        prefs.sstvFreq = freq
        prefs.sstvDemod = demod
        if (_function.value == Function.SSTV) applySstvTuning()
    }

    /** Whether the SSTV audio is audible while decoding. */
    fun setSstvListen(on: Boolean) {
        _sstvListen.value = on
        if (_function.value == Function.SSTV) Engine.setAudioMuted(!on)
        updateFocus()
    }

    /** Applies SSTV frequency and demodulator to the running receiver. */
    private fun applySstvTuning() {
        val d = _sstvDemod.value
        Engine.setDemod(d.id, if (d == Demod.NFM) 12_500 else 3_000)
        Engine.setSquelch(-200f)  // the picture must not be cut by the squelch
        val center = Engine.analogTune(_sstvFreq.value)
        _analog.update { it.copy(center = center, sampleRate = Engine.sampleRate()) }
        RadioService.refresh(app)
    }

    /** Starts the SSTV decoder on the audio tap of the analog receiver. */
    fun startSstv() {
        if (!ensureDevice(Function.SSTV)) return
        switchTo(Function.SSTV)
        Engine.setAudioMuted(!_sstvListen.value)
        applySstvTuning()
        sstv.start()
    }

    // ------------------------------------------------------------------ FT8 / FT4 (ft8_lib decoder)

    /** Dial frequency and mode; a running reception goes on with them (another mode starts with a new slot). */
    fun setFt8(freq: Long, mode: Ft8Mode) {
        val modeChanged = mode != _ft8Mode.value
        _ft8Freq.value = freq
        _ft8Mode.value = mode
        prefs.ft8Freq = freq
        prefs.ft8Ft4 = mode == Ft8Mode.FT4
        if (_function.value != Function.FT8) return
        if (modeChanged) ft8.start(mode, ft8.home)
        applyFt8Tuning()
    }

    /** Whether the band is audible while decoding (off by default: 15 s of whistling at a time). */
    fun setFt8Listen(on: Boolean) {
        _ft8Listen.value = on
        if (_function.value == Function.FT8) Engine.setAudioMuted(!on)
        updateFocus()
    }

    /**
     * USB, wide enough for the whole FT8 window: the filter passes 100 to 3500 Hz. Below 24 MHz
     * the engine switches the stick to direct sampling by itself when the setting is on.
     */
    private fun applyFt8Tuning() {
        Engine.setDemod(Demod.USB.id, FT8_BANDWIDTH)
        Engine.setSquelch(-200f)  // the decoder needs the noise too
        val center = Engine.analogTune(_ft8Freq.value)
        _analog.update { it.copy(center = center, sampleRate = Engine.sampleRate()) }
        RadioService.refresh(app)
    }

    /** USB receiver on the dial frequency, its audio collected per time slot and decoded. */
    fun startFt8() {
        if (!ensureDevice(Function.FT8)) return
        switchTo(Function.FT8)
        Engine.setAudioMuted(!_ft8Listen.value)
        applyFt8Tuning()
        ft8.start(_ft8Mode.value, lastLocation())
    }

    // ------------------------------------------------------------------ HF radiofax (own decoder)

    /** Fax station: [freq] is the assigned frequency as in the schedules. */
    fun setFax(freq: Long) {
        _faxFreq.value = freq
        prefs.faxFreq = freq
        fax.label = faxLabel(freq)
        if (_function.value == Function.FAX) applyFaxTuning()
    }

    /** Whether the fax audio is audible while decoding (off by default: hours of whistling). */
    fun setFaxListen(on: Boolean) {
        _faxListen.value = on
        if (_function.value == Function.FAX) Engine.setAudioMuted(!on)
        updateFocus()
    }

    /** Slant correction for the fax pictures; it belongs to the stick's clock and is kept. */
    fun setFaxSlant(ppm: Float) {
        fax.setSlant(ppm)
        prefs.faxSlant = fax.slant.value
    }

    private fun faxLabel(freq: Long) = "Fax " + (FaxStations.nameOf(freq)?.let { "$it " } ?: "") + formatFreq(freq)

    /** USB, 3 kHz (100–3100 Hz: the subcarrier 1500–2300 Hz with room for a tuning error), no squelch. */
    private fun applyFaxTuning() {
        Engine.setDemod(Demod.USB.id, 3_000)
        Engine.setSquelch(-200f)
        val center = Engine.analogTune(FaxStations.dialHz(_faxFreq.value))
        _analog.update { it.copy(center = center, sampleRate = Engine.sampleRate()) }
        RadioService.refresh(app)
    }

    /** Starts the fax decoder on the audio tap of the analog receiver. */
    fun startFax() {
        if (!ensureDevice(Function.FAX)) return
        switchTo(Function.FAX)
        Engine.setAudioMuted(!_faxListen.value)
        applyFaxTuning()
        fax.label = faxLabel(_faxFreq.value)
        fax.start()
    }

    // ------------------------------------------------------------------ RTTY (own decoder)

    /** Frequency (centre of the two tones), baud rate, shift and decoder options. */
    fun setRtty(settings: RttySettings) {
        // ±100 Hz / ±1 kHz buttons and the tuning display: never below or above what the stick tunes
        val s = settings.copy(freq = settings.freq.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ))
        val retune = s.freq != _rtty.value.freq
        _rtty.value = s
        prefs.rtty = s
        if (_function.value != Function.RTTY) return
        rtty.configure(s, retune)
        if (retune) applyRttyTuning()
    }

    /** Whether the RTTY audio is audible while decoding (off by default). */
    fun setRttyListen(on: Boolean) {
        _rttyListen.value = on
        if (_function.value == Function.RTTY) Engine.setAudioMuted(!on)
        updateFocus()
    }

    /** USB 1 kHz below the centre frequency, 100-1900 Hz, no squelch. */
    private fun applyRttyTuning() {
        Engine.setDemod(Demod.USB.id, RttyStations.BANDWIDTH)
        Engine.setSquelch(-200f)
        val center = Engine.analogTune(RttyStations.dialHz(_rtty.value.freq))
        _analog.update { it.copy(center = center, sampleRate = Engine.sampleRate()) }
        RadioService.refresh(app)
    }

    /** Starts the RTTY decoder on the audio tap of the analog receiver. */
    fun startRtty() {
        if (!ensureDevice(Function.RTTY)) return
        switchTo(Function.RTTY)
        Engine.setAudioMuted(!_rttyListen.value)
        applyRttyTuning()
        rtty.start(_rtty.value)
    }

    // ------------------------------------------------------------------ DCF77 time signal (own decoder)

    /** Whether the keyed carrier (a 700 Hz tone) is audible while decoding (off by default). */
    fun setDcf77Listen(on: Boolean) {
        _dcf77Listen.value = on
        if (_function.value == Function.DCF77) Engine.setAudioMuted(!on)
        updateFocus()
    }

    /**
     * Receives DCF77 on 77.5 kHz: CW puts the carrier at the 700 Hz BFO, the raw audio tap keeps its
     * amplitude. One channel is enough, so the stick runs at 240 kS/s. No squelch, no AFC (the
     * decoder finds the carrier within ±250 Hz itself).
     */
    fun startDcf77() {
        if (!ensureDevice(Function.DCF77)) return
        switchTo(Function.DCF77)
        Engine.setAudioMuted(!_dcf77Listen.value)
        Engine.setDemod(Demod.CW.id, 500)
        Engine.setSquelch(-200f)
        Engine.setAfc(false)
        Engine.setAnalogNarrow(true, true)
        val center = Engine.analogTune(DCF77_HZ)
        _analog.update { it.copy(center = center, sampleRate = Engine.sampleRate()) }
        dcf77.start()
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ weather satellites (APT)

    /** Satellite pass being received: downlink frequency, name, direction (for the image orientation), end time. */
    data class WxTarget(val freq: Long, val name: String, val northbound: Boolean, val until: Long?)

    var wxTarget: WxTarget? = null
        private set
    private var wxStopJob: Job? = null

    /**
     * Receives a NOAA APT pass: NFM 40 kHz (wide enough for the Doppler shift), audio tap to the
     * decoder. With [until] the reception stops by itself after the pass and the picture is saved.
     */
    fun startWx(freq: Long, name: String, northbound: Boolean, until: Long?) {
        if (passOver(until)) return
        wxTarget = WxTarget(freq, name, northbound, until)
        if (!ensureDevice(Function.WXSAT)) return
        switchTo(Function.WXSAT)
        Engine.setAudioMuted(true)  // the APT tone is not pleasant to listen to
        Engine.setDemod(Demod.NFM.id, 40_000)
        Engine.setSquelch(-200f)
        val center = Engine.analogTune(freq)
        _analog.update { it.copy(center = center, sampleRate = Engine.sampleRate()) }
        apt.start(name, northbound)
        wxStopJob?.cancel()
        if (until != null) {
            wxStopJob = scope.launch {
                delay((until - System.currentTimeMillis()).coerceAtLeast(0))
                withContext(Dispatchers.Main) { if (_function.value == Function.WXSAT) stop() }
            }
        }
        RadioService.refresh(app)
    }

    /** A pass that has already ended is not started (it would stop again at once, right behind the service start). */
    private fun passOver(until: Long?): Boolean =
        (until != null && until <= System.currentTimeMillis()).also { if (it) AppLog.i("Überflug schon vorbei: nicht gestartet") }

    /** Receives a Meteor LRPT pass (stops by itself after [until] and decodes the picture). */
    fun startLrpt(freq: Long, name: String, until: Long?) {
        if (passOver(until)) return
        wxTarget = WxTarget(freq, name, false, until)
        if (!ensureDevice(Function.LRPT)) return
        switchTo(Function.LRPT)
        Engine.setHwFrequency(freq)
        lrpt.start(name, prefs.lrptRate, prefs.lrptOqpsk)
        wxStopJob?.cancel()
        if (until != null) {
            wxStopJob = scope.launch {
                delay((until - System.currentTimeMillis()).coerceAtLeast(0))
                withContext(Dispatchers.Main) { if (_function.value == Function.LRPT) stop() }
            }
        }
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ AIS (ships)

    /** Both AIS channels at once (engine mode AIS, 288 kS/s around 161.95 MHz). */
    fun startAis() {
        if (!ensureDevice(Function.AIS)) return
        switchTo(Function.AIS)
        Engine.setHwFrequency(AIS_CENTER_HZ)
        ais.start(lastLocation())
        RadioService.refresh(app)
    }

    // ------------------------------------------------------------------ ACARS

    /** The four European ACARS channels at once (engine mode ACARS, 960 kS/s). */
    fun startAcars() {
        if (!ensureDevice(Function.ACARS)) return
        switchTo(Function.ACARS)
        Engine.acarsSetChannels(ACARS_CENTER_EU, ACARS_CHANNELS_EU)
        Engine.setHwFrequency(ACARS_CENTER_EU)
        acars.start()
        RadioService.refresh(app)
    }

    private const val AIS_CENTER_HZ = 161_950_000L  // channels A/B at +25/+75 kHz (see ais_rx.h)
    private const val FT8_BANDWIDTH = 3_400             // USB filter 100-3500 Hz around the FT8 window (200-3000 Hz)
    private const val TONE_RESTART_MS = 300L       // a frequency kept this long gets the tone decoders anew
    private const val STALL_MS = 3000             // no samples for this long = stick hangs
    private const val CAL_FROM_HZ = 24_400_000L   // first centre of the factory calibration (the tuner's lower end, half a band in)
    private const val CAL_WINDOW_MS = 2000L       // longest wait for one step of it
    /** Below this centre the engine samples directly when the switch is on (engine.cpp, applyFrequency). */
    private const val DIRECT_SAMPLING_BELOW_HZ = 24_000_000L
    /**
     * A retune by more than this finds the gain anew: more than twice the widest sample band, so
     * the steps of a search or of tuning within a band only restart the measurement.
     */
    private const val GAIN_ACQUIRE_HZ = 5_000_000L
    /** DAB+ search: overload is judged on at least this many level readings of the channel, waited for at most [DAB_SCAN_READINGS_MS]. */
    private const val DAB_SCAN_MIN_READINGS = 2
    private const val DAB_SCAN_READINGS_MS = 500L

    /** DAB+ search: a channel whose level lies this far over the window is overloaded at the search's gain. */
    private const val DAB_SCAN_LOUD_DB = 6.0

    /**
     * DAB+ search: the gain a channel without a stored gain is searched with (0.1 dB; 40.2 dB on an
     * R820T). Higher than the profile's start (30 dB): weak ensembles need it against the 8-bit
     * quantisation and the tuner's own noise, which is lowest with the LNA near its top; strong
     * ensembles overload there and get an acquisition ([dabScanOverloaded]).
     */
    internal const val DAB_SCAN_START_TENTH = 400
    /** The engine measures no level this long after a change on rtl_tcp (kNetLevelSkipMs in engine.h). */
    private const val NET_LEVEL_SKIP_MS = 400L
    private const val RECONNECT_TIMEOUT_MS = 90_000L
    private const val NET_CONNECT_TIMEOUT_MS = 12_000L  // first connection to an rtl_tcp server
    private const val NET_TIMEOUT_MS = 3000             // per connection attempt
    private const val NET_PARK_MS = 30_000L             // idle time before the connection is closed
    private const val PENDING_MS = 120_000L             // a start waiting for the stick is forgotten after this
    private val BACKOFF_MS = longArrayOf(200, 400, 700, 1000, 1500, 2000)
    /** A stick failing again within this time after a reconnect is reset right away. */
    private const val USB_REPEAT_MS = 60_000L
    internal const val MAX_USB_RESETS = 3

    /**
     * Whether this attempt of a reconnect resets the USB stick (#97): never on the first connection,
     * else after a failed plain reopen ([attempt] 2 on) or at once ([resetFirst], the stick failed
     * again soon after the last reconnect); at most [MAX_USB_RESETS] times per reconnect.
     */
    internal fun usbResetDue(initial: Boolean, resetFirst: Boolean, attempt: Int, resets: Int): Boolean =
        !initial && (resetFirst || attempt >= 2) && resets < MAX_USB_RESETS
}

/**
 * One round of a background poll loop: an exception is logged (at most every 10 s, see
 * [Radio.loopError]) and the loop goes on, instead of ending silently with the function still
 * shown as running.
 */
internal inline fun pollRound(what: String, block: () -> Unit) {
    try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Radio.loopError(what, e)
    }
}
