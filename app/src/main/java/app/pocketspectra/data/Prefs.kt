// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.data

import android.content.Context
import android.content.SharedPreferences
import app.pocketspectra.i18n.tr
import org.json.JSONArray
import org.json.JSONObject

/** Small persistence layer on top of SharedPreferences. */
class Prefs(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("pocketspectra", Context.MODE_PRIVATE)

    /** The DAB+ station played last when that was the last sound, null after the radio (start button of the widget). */
    var lastDabSid: Int?
        get() = p.getInt("lastDabSid", 0).takeIf { it != 0 }
        set(v) = p.edit().putInt("lastDabSid", v ?: 0).apply()
    /** The sensor widget's last values (JSON, see WidgetLists.remember); only stored while there is one. */
    var widgetSensors: String
        get() = p.getString("widgetSensors", "").orEmpty()
        set(v) = p.edit().putString("widgetSensors", v).apply()
    var lastFreq: Long
        get() = p.getLong("lastFreq", 100_000_000)
        set(v) = p.edit().putLong("lastFreq", v).apply()
    var lastDemod: Demod
        get() = Demod.byId(p.getInt("lastDemod", 0))
        set(v) = p.edit().putInt("lastDemod", v.id).apply()
    /** Tuning step; the 8330 Hz that older versions stored for 8.33 kHz is read as 8333 (on the air band grid). */
    var step: Int
        get() = p.getInt("step", 100_000).let { if (it == 8_330) 8_333 else it }
        set(v) = p.edit().putInt("step", v).apply()
    var afc: Boolean
        get() = p.getBoolean("afc", false)
        set(v) = p.edit().putBoolean("afc", v).apply()
    var freedv: Boolean
        get() = p.getBoolean("freedv", false)
        set(v) = p.edit().putBoolean("freedv", v).apply()
    var cwDecode: Boolean
        get() = p.getBoolean("cwDecode", false)
        set(v) = p.edit().putBoolean("cwDecode", v).apply()
    var noiseReduction: Int
        get() = p.getInt("noiseReduction", 0)
        set(v) = p.edit().putInt("noiseReduction", v).apply()
    var squelch: Float
        get() = p.getFloat("squelch", -100f)
        set(v) = p.edit().putFloat("squelch", v).apply()
    /** UKW (WFM) has its own squelch: its stations are far stronger than radio traffic */
    var squelchWfm: Float
        get() = p.getFloat("squelchWfm", -100f)
        set(v) = p.edit().putFloat("squelchWfm", v).apply()
    fun squelchFor(d: Demod) = if (d == Demod.WFM) squelchWfm else squelch
    fun setSquelchFor(d: Demod, db: Float) { if (d == Demod.WFM) squelchWfm = db else squelch = db }
    /** NFM squelch type: 0 noise, 1 CTCSS, 2 DCS; selected tone index and DCS code (negative = inverted) */
    /** DMR/dPMR channel filter in Hz, 0 = automatic (DMR 12.5 kHz, dPMR 8 kHz) */
    /** DMR/dPMR squelch in dB, -100 = off */
    var voiceSquelch: Float
        get() = p.getFloat("voiceSquelch", -100f)
        set(v) = p.edit().putFloat("voiceSquelch", v).apply()
    var voiceBw: Int
        get() = p.getInt("voiceBw", 0)
        set(v) = p.edit().putInt("voiceBw", v).apply()
    var toneMode: Int
        get() = p.getInt("toneMode", 0)
        set(v) = p.edit().putInt("toneMode", v).apply()
    var toneCtcss: Int
        get() = p.getInt("toneCtcss", 8)
        set(v) = p.edit().putInt("toneCtcss", v).apply()
    var toneDcs: Int
        get() = p.getInt("toneDcs", 23)
        set(v) = p.edit().putInt("toneDcs", v).apply()
    /** Tone signalling decoders of the radio (NFM); empty = off. */
    var toneSystems: Set<app.pocketspectra.sdr.ToneSystem>
        get() = app.pocketspectra.sdr.parseToneSystems(p.getString("toneSystems", ""))
        set(v) = p.edit().putString("toneSystems", app.pocketspectra.sdr.joinToneSystems(v)).apply()
    /** Selcall address or DTMF code that opens the radio's speaker (NFM); empty = off. */
    var toneCall: String
        get() = app.pocketspectra.sdr.normalizeToneCall(p.getString("toneCall", "") ?: "")
        set(v) = p.edit().putString("toneCall", v).apply()
    var gain: Int  // tenth dB, -1 = auto
        get() = p.getInt("gain", -1)
        set(v) = p.edit().putInt("gain", v).apply()
    /** What gain "Automatisch" runs: per function, always the stick's AGC, always the app's control. */
    var gainMode: app.pocketspectra.sdr.GainMode
        get() = app.pocketspectra.sdr.GainMode.parse(p.getString("gain_mode", null))
        set(v) = p.edit().putString("gain_mode", v.name).apply()
    var ppm: Int
        get() = p.getInt("ppm", 0)
        set(v) = p.edit().putInt("ppm", v).apply()

    /** Frequency correction per stick (key: its description), null if never stored for it. */
    fun ppmFor(device: String): Int? = ppmKey(device).let { k -> if (p.contains(k)) p.getInt(k, 0) else null }
    /** Stores the correction of one stick. */
    fun setPpmFor(device: String, v: Int) = p.edit().putInt(ppmKey(device), v).apply()
    private fun ppmKey(device: String) = "ppm_" + device.hashCode().toUInt().toString(16)

    /** Gain (0.1 dB) the app's own gain control found for one stick and mode ([where]: e.g. "ADSB", "DAB:5C"). */
    fun autoGainFor(device: String, where: String): Int? = autoGainKey(device, where).let { k -> if (p.contains(k)) p.getInt(k, 0) else null }
    fun setAutoGainFor(device: String, where: String, tenthDb: Int) = p.edit().putInt(autoGainKey(device, where), tenthDb).apply()
    private fun autoGainKey(device: String, where: String) = "autoGain_" + device.hashCode().toUInt().toString(16) + "_" + where

    /** Set once the former app-wide correction was handed to the first stick (1.4). */
    var ppmMigrated: Boolean
        get() = p.getBoolean("ppm_migrated", false)
        set(v) = p.edit().putBoolean("ppm_migrated", v).apply()

    /**
     * Correction for the stick [device]. The first stick seen after the update to 1.4 takes over
     * the former app-wide value (migration); any further new stick starts at 0. The result is
     * stored for the stick.
     */
    fun correctionFor(device: String): Int {
        val v = ppmFor(device) ?: (if (ppmMigrated) 0 else ppm).also { setPpmFor(device, it) }
        ppmMigrated = true
        return v
    }

    /** Automatic calibration from UKW (RDS) and DAB+ stations. */
    var autoCalibrate: Boolean
        get() = p.getBoolean("auto_cal", true)
        set(v) = p.edit().putBoolean("auto_cal", v).apply()
    /** Tuner filter as narrow as the running function needs (off: as wide as the sample rate). */
    var tunerFilter: Boolean
        get() = p.getBoolean("tunerFilter", true)
        set(v) = p.edit().putBoolean("tunerFilter", v).apply()
    /** Spectrum button "Fokus": only the tuned signal, at the narrowest input and tuner filter (off: whole band). */
    var focus: Boolean
        get() = p.getBoolean("focus", false)
        set(v) = p.edit().putBoolean("focus", v).apply()
    /**
     * Automatic search for interference lines of the stick (crystal harmonics, lines moving with the
     * tuning): found lines are marked and skipped by the scanner, removed only outside the decoder's
     * spectrum of DAB+/AIS/ACARS. Lines marked by hand are removed whatever this says. On by default.
     */
    var spurFilter: Boolean
        get() = p.getBoolean("spurFilter", true)
        set(v) = p.edit().putBoolean("spurFilter", v).apply()
    /**
     * Interference lines marked by hand on one stick (rtl_tcp: one server), (frequency Hz, width Hz):
     * a line of one stick or charger does not exist on another. The app-wide list of 1.13/1.14
     * goes to the first stick that opens.
     */
    fun spurManualFor(device: String): List<Pair<Double, Float>> {
        val k = spurKey(device)
        if (!p.contains(k) && p.contains("spurManual")) {
            val old = parseSpurs(p.getString("spurManual", ""))
            p.edit().putString(k, joinSpurs(old)).remove("spurManual").apply()
            return old
        }
        return parseSpurs(p.getString(k, ""))
    }
    fun setSpurManualFor(device: String, v: List<Pair<Double, Float>>) = p.edit().putString(spurKey(device), joinSpurs(v)).apply()
    private fun spurKey(device: String) = "spurManual_" + device.hashCode().toUInt().toString(16)
    private fun parseSpurs(s: String?) = (s ?: "").split(';').mapNotNull { e ->
        val f = e.split(':'); if (f.size != 2) null else f[0].toDoubleOrNull()?.let { hz -> f[1].toFloatOrNull()?.let { hz to it } }
    }
    private fun joinSpurs(v: List<Pair<Double, Float>>) = v.joinToString(";") { "${it.first}:${it.second}" }
    /**
     * Result of the factory calibration ("Werksabgleich") of one stick, as the app wrote it (JSON,
     * see Radio.FactoryCal), or null: none made. Per stick like the marked lines.
     */
    fun factoryCalFor(device: String): String? = p.getString(factoryKey(device), null)
    fun setFactoryCalFor(device: String, json: String?) =
        p.edit().apply { if (json == null) remove(factoryKey(device)) else putString(factoryKey(device), json) }.apply()
    private fun factoryKey(device: String) = "factoryCal_" + device.hashCode().toUInt().toString(16)
    /** Use the factory calibration (notches on its lines, the stick centre placed by it). On by default. */
    var factoryCalOn: Boolean
        get() = p.getBoolean("factoryCalOn", true)
        set(v) = p.edit().putBoolean("factoryCalOn", v).apply()
    var biasTee: Boolean
        get() = p.getBoolean("biasTee", false)
        set(v) = p.edit().putBoolean("biasTee", v).apply()
    var directSampling: Boolean
        get() = p.getBoolean("directSampling", false)
        set(v) = p.edit().putBoolean("directSampling", v).apply()
    /** Where the stick is: false = phone's USB port, true = rtl_tcp server in the network. */
    var networkSource: Boolean
        get() = p.getBoolean("networkSource", false)
        set(v) = p.edit().putBoolean("networkSource", v).apply()
    var netHost: String
        get() = p.getString("netHost", "") ?: ""
        set(v) = p.edit().putString("netHost", v).apply()
    var netPort: Int
        get() = p.getInt("netPort", 1234)
        set(v) = p.edit().putInt("netPort", v).apply()
    var stereo: Boolean
        get() = p.getBoolean("stereo", true)
        set(v) = p.edit().putBoolean("stereo", v).apply()
    var deemphasis75: Boolean
        get() = p.getBoolean("deemph75", false)
        set(v) = p.edit().putBoolean("deemph75", v).apply()
    var ismFreq: Long
        get() = p.getLong("ismFreq", 433_920_000)
        set(v) = p.edit().putLong("ismFreq", v).apply()
    var voiceFreq: Long
        get() = p.getLong("voiceFreq", 438_000_000)
        set(v) = p.edit().putLong("voiceFreq", v).apply()
    /** Digitale Sprache: a VoiceChoice name, or a former VoiceMode name kept as stored (NXDN48, NXDN96); new installs Auto. */
    var voiceMode: String
        get() = p.getString("voiceMode", "AUTO") ?: "AUTO"
        set(v) = p.edit().putString("voiceMode", v).apply()
    /** The own range of the channel search per voice mode ([mode] = VoiceMode name), "from,to,raster"; null = none entered yet. */
    fun voiceRange(mode: String): String? = p.getString("voiceRange_$mode", null)
    fun setVoiceRange(mode: String, v: String) = p.edit().putString("voiceRange_$mode", v).apply()
    var vdl2Freq: Long
        get() = p.getLong("vdl2Freq", 136_975_000)
        set(v) = p.edit().putLong("vdl2Freq", v).apply()
    var tetraFreq: Long
        get() = p.getLong("tetraFreq", 392_500_000)
        set(v) = p.edit().putLong("tetraFreq", v).apply()
    var tetrapolFreq: Long
        get() = p.getLong("tetrapolFreq", 380_000_000)
        set(v) = p.edit().putLong("tetrapolFreq", v).apply()
    var tetrapolRaster: Int
        get() = p.getInt("tetrapolRaster", 12_500)
        set(v) = p.edit().putInt("tetrapolRaster", v).apply()
    /** Tetrapol: the former search, step by step, instead of the spectrum search. */
    var tetrapolStepSearch: Boolean
        get() = p.getBoolean("tetrapolStepSearch", false)
        set(v) = p.edit().putBoolean("tetrapolStepSearch", v).apply()
    var tetraStepSearch: Boolean
        get() = p.getBoolean("tetraStepSearch", false)
        set(v) = p.edit().putBoolean("tetraStepSearch", v).apply()
    var p25StepSearch: Boolean
        get() = p.getBoolean("p25StepSearch", false)
        set(v) = p.edit().putBoolean("p25StepSearch", v).apply()
    var p25Freq: Long
        get() = p.getLong("p25Freq", 380_000_000)
        set(v) = p.edit().putLong("p25Freq", v).apply()
    var mpt1327Freq: Long
        get() = p.getLong("mpt1327Freq", 170_000_000)
        set(v) = p.edit().putLong("mpt1327Freq", v).apply()
    var dvbtFreq: Long
        get() = p.getLong("dvbtFreq", 474_000_000)
        set(v) = p.edit().putLong("dvbtFreq", v).apply()
    var dvbtWidth: Int
        get() = p.getInt("dvbtWidth", 8_000_000)
        set(v) = p.edit().putInt("dvbtWidth", v).apply()
    var dvbt2Freq: Long
        get() = p.getLong("dvbt2Freq", 474_000_000)
        set(v) = p.edit().putLong("dvbt2Freq", v).apply()
    var dvbt2Width: Int
        get() = p.getInt("dvbt2Width", 8_000_000)
        set(v) = p.edit().putInt("dvbt2Width", v).apply()
    var dvbsFreq: Long
        get() = p.getLong("dvbsFreq", 10_491_500_000)
        set(v) = p.edit().putLong("dvbsFreq", v).apply()
    var dvbsLo: Long
        get() = p.getLong("dvbsLo", 9_750_000_000)
        set(v) = p.edit().putLong("dvbsLo", v).apply()
    var dvbsRate: Int
        get() = p.getInt("dvbsRate", 0)
        set(v) = p.edit().putInt("dvbsRate", v).apply()
    var dvbsRange: Int
        get() = p.getInt("dvbsRange", 250_000)
        set(v) = p.edit().putInt("dvbsRange", v).apply()
    var tvFreq: Long
        get() = p.getLong("tvFreq", 1_280_000_000)
        set(v) = p.edit().putLong("tvFreq", v).apply()
    var tvFm: Boolean
        get() = p.getBoolean("tvFm", true)
        set(v) = p.edit().putBoolean("tvFm", v).apply()
    var tvDeemphasis: Boolean
        get() = p.getBoolean("tvDeemphasis", true)
        set(v) = p.edit().putBoolean("tvDeemphasis", v).apply()
    var hdlc4800Freq: Long
        get() = p.getLong("hdlc4800Freq", 424_000_000)
        set(v) = p.edit().putLong("hdlc4800Freq", v).apply()
    var p25Raster: Int
        get() = p.getInt("p25Raster", 12_500)
        set(v) = p.edit().putInt("p25Raster", v).apply()
    var sondeFreq: Long
        get() = p.getLong("sondeFreq", 403_000_000)
        set(v) = p.edit().putLong("sondeFreq", v).apply()
    var aprsFreq: Long
        get() = p.getLong("aprsFreq", 144_800_000)
        set(v) = p.edit().putLong("aprsFreq", v).apply()
    var satTlm: app.pocketspectra.sdr.SatTlmSettings
        get() = app.pocketspectra.sdr.SatTlmSettings(
            p.getLong("satTlmFreq", 145_935_000), p.getInt("satTlmBaud", 1200).takeIf { it in app.pocketspectra.sdr.SatTlmSettings.BAUDS } ?: 1200,
        )
        set(v) = p.edit().putLong("satTlmFreq", v.freq).putInt("satTlmBaud", v.baud).apply()
    var aprsBaud: Int
        get() = p.getInt("aprsBaud", 1200).takeIf { it in setOf(300, 9600) } ?: 1200
        set(v) = p.edit().putInt("aprsBaud", v).apply()
    /** Pager wideband: decode the known channels near the tuned one at once. */
    var pagerWide: Boolean
        get() = p.getBoolean("pagerWide", false)
        set(v) = p.edit().putBoolean("pagerWide", v).apply()

    var pagerFreq: Long
        get() = p.getLong("pagerFreq", 439_987_500)
        set(v) = p.edit().putLong("pagerFreq", v).apply()
    /** Theme: style and brightness (names of ui.ThemeStyle / ui.ThemeMode) */
    var themeStyle: String
        get() = p.getString("themeStyle", "STANDARD") ?: "STANDARD"
        set(v) = p.edit().putString("themeStyle", v).apply()
    var themeMode: String
        get() = p.getString("themeMode", "DARK") ?: "DARK"
        set(v) = p.edit().putString("themeMode", v).apply()
    /**
     * Main view: "analog", "digital", "extras" or "fav:<decoder>" (1.18.5). Before: the int
     * "mainTab" (Analog, Digital, DAB+, ADS-B, Extras; 1.18.0) or "lastTab" (Voice, DAB+, ADS-B,
     * 433 MHz, Digital, Extras).
     */
    var mainView: String
        get() = p.getString("mainView", null) ?: when (formerMainTab()) { 0 -> "analog"; 1, 2, 3 -> "digital"; else -> "extras" }
        set(v) = p.edit().putString("mainView", v).apply()
    /** The tab of 1.18.0 ("mainTab"), or the one "lastTab" of older versions becomes. */
    private fun formerMainTab(): Int =
        if (p.contains("mainTab")) p.getInt("mainTab", 0) else intArrayOf(0, 2, 3, 1, 1, 4).getOrElse(p.getInt("lastTab", 0)) { 0 }
    /** Decoder chosen in Digital ("DAB", "ADSB", "ISM" … as ui.DIGITAL_MODES names them). */
    var digitalMode: String
        get() = p.getString("digitalMode", null) ?: when (formerMainTab()) { 2 -> "DAB"; 3 -> "ADSB"; else -> "ISM" }
        set(v) = p.edit().putString("digitalMode", v).apply()
    /** Developer mode: a panel with the receiver's technical values above every screen. */
    var devMode: Boolean
        get() = p.getBoolean("devMode", false)
        set(v) = p.edit().putBoolean("devMode", v).apply()
    /** Spectrum height in dp per screen (ui.SpectrumSizer), 0 = closed, null = not set. */
    fun spectrumHeight(key: String): Int? = if (p.contains("spectrumH_$key")) p.getInt("spectrumH_$key", 0) else null
    fun setSpectrumHeight(key: String, dp: Int) = p.edit().putInt("spectrumH_$key", dp).apply()
    /** Decoders shown as their own entry in the navigation, in order (at most three). */
    var digitalFavorites: List<String>
        get() = p.getString("digitalFavorites", "").orEmpty().split(',').filter { it.isNotBlank() }
        set(v) = p.edit().putString("digitalFavorites", v.joinToString(",")).apply()
    /**
     * The former tab numbers, for tests and old callers: 0 Analog, 1 Digital, 2 Digital with
     * DAB+, 3 Digital with ADS-B, 4 Extras.
     */
    var lastTab: Int
        get() = when (mainView) { "analog" -> 0; "extras" -> 4; else -> 1 }
        set(v) {
            when (v) {
                0 -> mainView = "analog"
                2 -> { mainView = "digital"; digitalMode = "DAB" }
                3 -> { mainView = "digital"; digitalMode = "ADSB" }
                1 -> mainView = "digital"
                else -> mainView = "extras"
            }
        }

    /** Filter width last used with each demodulator. */
    fun bandwidthFor(d: Demod): Int = d.normalize(p.getInt("bw_${d.name}", d.defaultBandwidth))
    /** Remembers the filter width chosen for a mode. */
    fun setBandwidthFor(d: Demod, bw: Int) = p.edit().putInt("bw_${d.name}", bw).apply()

    /** Stored channels (memory list with groups). An entry that cannot be read is left out, the others stay. */
    /** The user's own quick-select entries (Extras → Schnellwahl), in their order. */
    /** Programs of the auto recorder (JSON, see AutoRecorder.plansToJson). */
    /** Linux: keep the computer from sleeping (also with the lid closed) while a program is planned or runs. */
    var recKeepAwake: Boolean
        get() = p.getBoolean("recKeepAwake", false)
        set(v) = p.edit().putBoolean("recKeepAwake", v).apply()
    var recPlans: String
        get() = p.getString("recPlans", "[]") ?: "[]"
        set(v) = p.edit().putString("recPlans", v).apply()
    var userPresets: List<BandPreset>
        get() = runCatching { presetsFromJson(p.getString("userPresets", "[]")!!) }.getOrDefault(emptyList())
        set(v) = p.edit().putString("userPresets", presetsToJson(v)).apply()

    var memories: List<Memory>
        get() = runCatching { memoriesFromJson(p.getString("memories", "[]")!!, skipBad = true) }.getOrDefault(emptyList())
        set(v) = p.edit().putString("memories", memoriesToJson(v)).apply()

    var sstvFreq: Long
        get() = p.getLong("sstvFreq", 145_800_000)
        set(v) = p.edit().putLong("sstvFreq", v).apply()
    var sstvDemod: Demod
        get() = Demod.byId(p.getInt("sstvDemod", Demod.NFM.id))
        set(v) = p.edit().putInt("sstvDemod", v.id).apply()

    var ft8Freq: Long
        get() = p.getLong("ft8Freq", 14_074_000)
        set(v) = p.edit().putLong("ft8Freq", v).apply()
    /** Name of the Ft8Mode; before WSPR there was only a switch for FT4. */
    var ft8Mode: String
        get() = p.getString("ft8Mode", null) ?: if (p.getBoolean("ft8Ft4", false)) "FT4" else "FT8"
        set(v) = p.edit().putString("ft8Mode", v).apply()
    /** Q65: slot length and submode, "30A". */
    var q65: String
        get() = p.getString("q65", null) ?: "30A"
        set(v) = p.edit().putString("q65", v).apply()
    /** Seconds of a time slot of FST4 and of FST4W ([mode]: name of the Ft8Mode); 0: never set. */
    fun ft8Period(mode: String): Int = p.getInt("ft8Period$mode", 0)
    fun setFt8Period(mode: String, s: Int) = p.edit().putInt("ft8Period$mode", s).apply()
    var faxFreq: Long
        get() = p.getLong("faxFreq", 7_880_000)
        set(v) = p.edit().putLong("faxFreq", v).apply()
    var faxSlant: Float
        get() = p.getFloat("faxSlant", 0f)
        set(v) = p.edit().putFloat("faxSlant", v).apply()
    /** RTTY frequency and decoder options (baud rate kept in hundredths: 45.45 exactly). */
    var rtty: app.pocketspectra.sdr.RttySettings
        get() = app.pocketspectra.sdr.RttySettings().let { d ->
            app.pocketspectra.sdr.RttySettings(
                p.getLong("rttyFreq", d.freq), p.getInt("rttyBaud100", Math.round(d.baud * 100).toInt()) / 100.0, p.getInt("rttyShift", d.shift),
                p.getInt("rttyPolarity", d.polarity), p.getBoolean("rttyUsos", d.unshiftOnSpace),
            )
        }
        set(v) = p.edit().putLong("rttyFreq", v.freq).putInt("rttyBaud100", Math.round(v.baud * 100).toInt()).putInt("rttyShift", v.shift)
            .putInt("rttyPolarity", v.polarity).putBoolean("rttyUsos", v.unshiftOnSpace).apply()
    /** PSK31 frequency and baud rate (in hundredths). */
    var psk: app.pocketspectra.sdr.PskSettings
        get() = app.pocketspectra.sdr.PskSettings().let { d ->
            app.pocketspectra.sdr.PskSettings(p.getLong("pskFreq", d.freq), p.getInt("pskBaud100", Math.round(d.baud * 100).toInt()) / 100.0)
        }
        set(v) = p.edit().putLong("pskFreq", v.freq).putInt("pskBaud100", Math.round(v.baud * 100).toInt()).apply()
    /** Olivia frequency, kind ("8/250") and whether it is Contestia. */
    var olivia: app.pocketspectra.sdr.OliviaSettings
        get() = app.pocketspectra.sdr.OliviaSettings().let { d ->
            app.pocketspectra.sdr.OliviaSettings(p.getLong("oliviaFreq", d.freq), app.pocketspectra.sdr.OliviaBands.kindOf(p.getString("oliviaKind", null)), p.getBoolean("oliviaContestia", false))
        }
        set(v) = p.edit().putLong("oliviaFreq", v.freq).putString("oliviaKind", v.kind.label).putBoolean("oliviaContestia", v.contestia).apply()
    /** Hellschreiber frequency, mode, polarity and squelch. */
    var hell: app.pocketspectra.sdr.HellSettings
        get() = app.pocketspectra.sdr.HellSettings().let { d ->
            app.pocketspectra.sdr.HellSettings(
                p.getLong("hellFreq", d.freq),
                app.pocketspectra.rtty.HellDecoder.Mode.values().firstOrNull { it.name == p.getString("hellMode", null) } ?: d.mode,
                p.getBoolean("hellInverted", d.inverted),
                p.getBoolean("hellSquelch", d.squelch),
            )
        }
        set(v) = p.edit().putLong("hellFreq", v.freq).putString("hellMode", v.mode.name).putBoolean("hellInverted", v.inverted).putBoolean("hellSquelch", v.squelch).apply()
    /** MFSK frequency and kind (0: several at once). */
    var mfsk: app.pocketspectra.sdr.MfskSettings
        get() = app.pocketspectra.sdr.MfskSettings().let { d ->
            app.pocketspectra.sdr.MfskSettings(p.getLong("mfskFreq", d.freq), app.pocketspectra.sdr.MfskBands.kindOf(p.getInt("mfskKind", d.kind)))
        }
        set(v) = p.edit().putLong("mfskFreq", v.freq).putInt("mfskKind", v.kind).apply()

    /** DominoEX or Thor: frequency, kind and speed. */
    var domino: app.pocketspectra.sdr.DominoSettings
        get() = app.pocketspectra.sdr.DominoSettings().let { d ->
            app.pocketspectra.sdr.DominoSettings(p.getLong("dominoFreq", d.freq), app.pocketspectra.sdr.DominoBands.modeOf(p.getString("dominoMode", null)))
        }
        set(v) = p.edit().putLong("dominoFreq", v.freq).putString("dominoMode", v.mode.name).apply()

    /** MT63 frequency, bandwidth and interleave. */
    var mt63: app.pocketspectra.sdr.Mt63Settings
        get() = app.pocketspectra.sdr.Mt63Settings().let { d ->
            app.pocketspectra.sdr.Mt63Settings(p.getLong("mt63Freq", d.freq), p.getInt("mt63Bandwidth", d.bandwidth), p.getBoolean("mt63Long", d.longInterleave))
        }
        set(v) = p.edit().putLong("mt63Freq", v.freq).putInt("mt63Bandwidth", v.bandwidth).putBoolean("mt63Long", v.longInterleave).apply()
    var navtexFreq: Long
        get() = p.getLong("navtexFreq", app.pocketspectra.sdr.NavtexFreqs.INTERNATIONAL)
        set(v) = p.edit().putLong("navtexFreq", v).apply()
    /** LoRa: band, own setting and the channels with their keys (JSON). */
    var loraConfig: app.pocketspectra.mesh.LoraConfig
        get() = runCatching { app.pocketspectra.mesh.LoraConfig.fromJson(p.getString("loraConfig", "")!!) }.getOrDefault(app.pocketspectra.mesh.LoraConfig())
        set(v) = p.edit().putString("loraConfig", v.toJson()).apply()

    /** Last known position (degrees), kept for offline use; NaN = unknown. */
    /** The observer position was entered by hand: the phone's fix does not replace it. */
    var obsManual: Boolean
        get() = p.getBoolean("obsManual", false)
        set(v) = p.edit().putBoolean("obsManual", v).apply()
    var obsLat: Double
        get() = p.getString("obsLat", null)?.toDoubleOrNull() ?: Double.NaN
        set(v) = p.edit().putString("obsLat", v.toString()).apply()
    var obsLon: Double
        get() = p.getString("obsLon", null)?.toDoubleOrNull() ?: Double.NaN
        set(v) = p.edit().putString("obsLon", v.toString()).apply()
    var satShowInactive: Boolean
        get() = p.getBoolean("satShowInactive", false)
        set(v) = p.edit().putBoolean("satShowInactive", v).apply()
    var lrptRate: Int  // 72000 or 80000 symbols/s
        get() = p.getInt("lrptRate", 72000)
        set(v) = p.edit().putInt("lrptRate", v).apply()
    var lrptOqpsk: Boolean
        get() = p.getBoolean("lrptOqpsk", false)
        set(v) = p.edit().putBoolean("lrptOqpsk", v).apply()
    var satMinEl: Int
        get() = p.getInt("satMinEl", 10)
        set(v) = p.edit().putInt("satMinEl", v).apply()
    /** Satellites in the pass list (catalogue numbers); null: never chosen, the app's own active ones. */
    var satChosen: Set<Int>?
        get() = p.getString("satChosen", null)?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.toSet()
        set(v) = p.edit().putString("satChosen", v?.sorted()?.joinToString(",")).apply()
    /** The screen also turns upside down (180°) when the phone is held that way. */
    var rotate180: Boolean
        get() = p.getBoolean("rotate180", false)
        set(v) = p.edit().putBoolean("rotate180", v).apply()
    /** Read the spots of the DX cluster (DX Summit); off on a new installation. */
    var dxOnline: Boolean
        get() = p.getBoolean("dxOnline", false)
        set(v) = p.edit().putBoolean("dxOnline", v).apply()
    /** Band plan layers shown on the spectrum (names of [BandLayer]); null = the defaults. */
    var bandLayers: Set<String>?
        get() = p.getString("bandLayers", null)?.split(',')?.filter { it.isNotBlank() }?.toSet()
        set(v) = p.edit().putString("bandLayers", v?.sorted()?.joinToString(",")).apply()
    /** Follow the Doppler shift during a satellite pass. */
    var satDoppler: Boolean
        get() = p.getBoolean("satDoppler", true)
        set(v) = p.edit().putBoolean("satDoppler", v).apply()
    /** The decoder the user chose for a downlink ("catalogue:frequency"), null: the one it is meant for. */
    fun satDecoder(catalog: Int, freqHz: Long): String? = p.getString("satDecoder.$catalog.$freqHz", null)
    fun setSatDecoder(catalog: Int, freqHz: Long, decoder: String?) =
        p.edit().apply { if (decoder == null) remove("satDecoder.$catalog.$freqHz") else putString("satDecoder.$catalog.$freqHz", decoder) }.apply()

    /** Look up type, route and photo online (adsbdb.com; photos from the address its answer names): off until the user turns it on. */
    var adsbOnline: Boolean
        get() = p.getBoolean("adsbOnline", false)
        set(v) = p.edit().putBoolean("adsbOnline", v).apply()
    /** True once the user has answered (hint on the flights screen or the switch): the hint is shown until then. */
    val adsbOnlineChosen: Boolean get() = p.contains("adsbOnline")
    /** Own map tile server ("https://…/{z}/{x}/{y}.png"); empty = tile.openstreetmap.org. */
    var tileServer: String
        get() = p.getString("tileServer", "") ?: ""
        set(v) = p.edit().putString("tileServer", v).apply()
    var adsbView: Int  // 0 = map, 1 = radar + list
        get() = p.getInt("adsbView", 0)
        set(v) = p.edit().putInt("adsbView", v).apply()

    var scanThreshold: Float
        get() = p.getFloat("scanThreshold", 10f)
        set(v) = p.edit().putFloat("scanThreshold", v).apply()
    /** Scanner threshold follows the noise and false alarms are checked by the signal detector. */
    var scanAuto: Boolean
        get() = p.getBoolean("scanAuto", true)
        set(v) = p.edit().putBoolean("scanAuto", v).apply()
    var scanHangMs: Int
        get() = p.getInt("scanHang", 2500)
        set(v) = p.edit().putInt("scanHang", v).apply()

    /** Language code of the app (I18n.LANGUAGES), null until chosen: then English. */
    var language: String?
        get() = p.getString("language", null)
        set(v) = p.edit().putString("language", v).apply()

    var onboardingDone: Boolean
        get() = p.getBoolean("onboardingDone", false)
        set(v) = p.edit().putBoolean("onboardingDone", v).apply()

    var dabFavorites: Set<Int>
        get() = p.getStringSet("dabFavs", emptySet())!!.mapNotNull { it.toIntOrNull() }.toSet()
        set(v) = p.edit().putStringSet("dabFavs", v.map { it.toString() }.toSet()).apply()

    var dabStations: List<DabStation>
        get() = runCatching {
            val a = JSONArray(p.getString("dabStations", "[]"))
            (0 until a.length()).mapNotNull {
                runCatching {
                    val o = a.getJSONObject(it)
                    DabStation(
                        o.getInt("sid"), o.getString("label"), o.optString("ensemble"),
                        o.getString("channel"), o.optInt("bitrate"), o.optBoolean("plus", true),
                    )
                }.getOrNull()
            }
        }.getOrDefault(emptyList())
        set(v) {
            val a = JSONArray()
            v.forEach {
                a.put(
                    JSONObject().put("sid", it.sid).put("label", it.label).put("ensemble", it.ensemble)
                        .put("channel", it.channel).put("bitrate", it.bitrate).put("plus", it.plus),
                )
            }
            p.edit().putString("dabStations", a.toString()).apply()
        }
}

/** A tile server address the app can use: https (Android blocks plain http) and the three placeholders. */
fun validTileServer(s: String): Boolean =
    s.startsWith("https://") && s.length > 8 && s.none { it.isWhitespace() } && listOf("{z}", "{x}", "{y}").all { it in s }

/** Address of one map tile on the server [template]. */
fun tileUrl(template: String, z: Int, x: Int, y: Int): String =
    template.replace("{z}", z.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())

/** Credit for the OpenStreetMap data, for a map that draws it itself (the Linux map; Android shows osmdroid's overlay). */
fun osmCredit(): String = tr("© OpenStreetMap-Mitwirkende")

/** Label of the Linux map while it draws the built-in base map (no internet). */
fun offlineMapLabel(): String = tr("Offline-Grundkarte")

/** Linux: what a second window says before it ends (one window per settings folder). */
fun alreadyRunningText(): String = tr("Pocket Spectra läuft bereits. Bitte das offene Fenster verwenden.")

/** The user's quick-select entries as JSON (storage format). */
fun presetsToJson(list: List<BandPreset>): String {
    val a = JSONArray()
    list.forEach {
        a.put(
            JSONObject().put("name", it.nameDe).put("hint", it.hintDe).put("freq", it.freq).put("demod", it.demod.id)
                .put("step", it.step).put("bw", it.bandwidth).apply { it.decoder?.let { d -> put("decoder", d) } },
        )
    }
    return a.toString()
}

/** Reads the user's quick-select entries; a malformed entry is left out. */
fun presetsFromJson(json: String): List<BandPreset> {
    val a = JSONArray(json)
    return (0 until a.length()).mapNotNull {
        runCatching {
            val o = a.getJSONObject(it)
            val d = Demod.byId(o.optInt("demod", 1))
            BandPreset(
                o.getString("name"), o.optString("hint", ""), o.getLong("freq"), d,
                o.optInt("step", 12_500).coerceAtLeast(1), o.optInt("bw", d.defaultBandwidth),
                custom = true,
                decoder = o.optString("decoder", "").ifEmpty { null },
            )
        }.getOrNull()
    }.distinctBy { it.nameDe }
}

/** Memory channels as JSON (export file and storage format). */
fun memoriesToJson(list: List<Memory>): String {
    val a = JSONArray()
    list.forEach {
        a.put(
            JSONObject().put("id", it.id).put("name", it.name).put("freq", it.freq).put("demod", it.demod.id)
                .put("bw", it.bandwidth).put("group", it.group).put("scan", it.scan),
        )
    }
    return a.toString(1)
}

/**
 * Reads memory channels from JSON (throws on malformed input; missing fields get defaults).
 * With [skipBad] a malformed entry is left out instead; text that is no JSON list still throws.
 */
fun memoriesFromJson(json: String, skipBad: Boolean = false): List<Memory> {
    val a = JSONArray(json)
    return (0 until a.length()).mapNotNull {
        try {
            val o = a.getJSONObject(it)
            val d = Demod.byId(o.optInt("demod", 1))
            Memory(
                o.optLong("id", System.nanoTime() + it), o.optString("name", ""), o.getLong("freq"), d,
                o.optInt("bw", d.defaultBandwidth), o.optString("group", Memory.DEFAULT_GROUP).ifBlank { Memory.DEFAULT_GROUP },
                o.optBoolean("scan", true),
            )
        } catch (e: Exception) {
            if (skipBad) null else throw e
        }
    }
}
