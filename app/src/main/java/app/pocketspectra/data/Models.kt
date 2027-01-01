// SPDX-License-Identifier: GPL-2.0-or-later
// Basic data types of the app: demodulators, band presets, memory channels, DAB channels, formatting.
package app.pocketspectra.data

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

/** Demodulation modes with their selectable filter widths (Hz) and the default tuning step. */
enum class Demod(
    val id: Int,           // must match the native enum
    val label: String,
    private val descriptionDe: String,
    val bandwidths: List<Int>,
    val defaultBandwidth: Int,
    val defaultStep: Int,
) {
    WFM(0, "WFM", N("UKW-Rundfunk (Breitband-FM, Stereo)"), listOf(0, 200_000, 150_000, 110_000, 80_000), 0, 100_000),
    NFM(1, "NFM", N("Funkgeräte, Amateur-, See- und Betriebsfunk; 40 kHz für Wettersatelliten"), listOf(6_250, 10_000, 12_500, 25_000, 40_000), 12_500, 12_500),
    AM(2, "AM", N("Flugfunk, Lang-, Mittel- und Kurzwelle"), listOf(3_000, 5_000, 8_000, 10_000, 15_000), 8_000, 5_000),
    SAM(6, "AM-Sync", N("Synchron-AM: Kurzwelle mit Fading, weniger Verzerrung"), listOf(3_000, 5_000, 8_000, 10_000), 8_000, 5_000),
    USB(3, "USB", N("Oberes Seitenband: Amateurfunk über 10 MHz, Flugfunk/Wetter auf KW"), listOf(1_800, 2_400, 2_700, 3_000), 2_700, 100),
    LSB(4, "LSB", N("Unteres Seitenband: Amateurfunk unter 10 MHz"), listOf(1_800, 2_400, 2_700, 3_000), 2_700, 100),
    CW(5, "CW", N("Morsetelegrafie (700-Hz-Ton)"), listOf(100, 250, 500, 1_000), 500, 50),
    DSB(7, "DSB", N("Doppelseitenband ohne Träger"), listOf(3_000, 5_000, 8_000), 5_000, 100);

    val description: String get() = tr(descriptionDe)

    /** A stored width this mode no longer offers (e.g. the fixed 180 kHz of WFM before 1.4) becomes the default. */
    fun normalize(bw: Int): Int = if (bw in bandwidths) bw else defaultBandwidth

    companion object {
        /** Mode for the native id; unknown ids fall back to WFM. */
        fun byId(id: Int) = entries.firstOrNull { it.id == id } ?: WFM
    }
}

/** A quick-select band of the radio screen (e.g. UKW, Flugfunk, PMR). */
data class BandPreset(
    val nameDe: String,
    val hintDe: String,
    val freq: Long,
    val demod: Demod,
    val step: Int,
    val bandwidth: Int = demod.defaultBandwidth,
    val custom: Boolean = false, // made by the user (Extras → Schnellwahl): name and hint as typed
    val decoder: String? = null, // a digital decoder's id (PAGER, VOICE …): the entry tunes that decoder, not Analog
) {
    val name: String get() = if (custom) nameDe else tr(nameDe)
    val hint: String get() = if (custom) hintDe else localDecimal(tr(hintDe))
    /** Needs a HF-capable stick (V4 or direct sampling): below 24 MHz, as for the band plan. CB at 27 MHz does not. */
    val hf: Boolean get() = freq < HF_BELOW_HZ
}

/** Below this the R820T/R828D tuners need direct sampling or a V4's upconverter (see [Band.hf]). */
const val HF_BELOW_HZ = 24_000_000L

val BAND_PRESETS = listOf(
    BandPreset(N("UKW-Radio"), "87,5–108 MHz", 100_000_000, Demod.WFM, 100_000),
    BandPreset(N("Flugfunk"), "118–137 MHz", 121_500_000, Demod.AM, 8_333),
    BandPreset("PMR446", N("Kanal 1"), 446_006_250, Demod.NFM, 12_500),
    BandPreset(N("Freenet"), "149 MHz", 149_025_000, Demod.NFM, 12_500),
    BandPreset(N("2-m-Band"), N("Amateurfunk"), 145_500_000, Demod.NFM, 12_500),
    BandPreset(N("70-cm-Band"), N("Amateurfunk"), 438_000_000, Demod.NFM, 12_500),
    BandPreset(N("Seefunk"), N("Kanal 16"), 156_800_000, Demod.NFM, 25_000, 25_000),
    BandPreset("ISS", "145,800 MHz", 145_800_000, Demod.NFM, 5_000, 25_000),
    BandPreset(N("CB-Funk"), N("Kanal 9"), 27_065_000, Demod.NFM, 10_000, 10_000),
    BandPreset(N("Langwelle"), "153–279 kHz", 153_000, Demod.AM, 9_000),
    BandPreset(N("Mittelwelle"), "531–1602 kHz", 999_000, Demod.AM, 9_000),
    BandPreset(N("Kurzwelle 49 m"), "5,9–6,2 MHz", 6_070_000, Demod.SAM, 5_000),
    BandPreset(N("Kurzwelle 31 m"), "9,4–9,9 MHz", 9_420_000, Demod.SAM, 5_000),
    BandPreset(N("40-m-Band"), N("Amateurfunk SSB"), 7_100_000, Demod.LSB, 100),
    BandPreset(N("20-m-Band"), N("Amateurfunk SSB"), 14_200_000, Demod.USB, 100),
)

/** A stored channel. */
data class Memory(
    val id: Long,
    val name: String,
    val freq: Long,
    val demod: Demod,
    val bandwidth: Int,
    val group: String = DEFAULT_GROUP,
    val scan: Boolean = true,   // included in the memory scan
) {
    companion object {
        const val DEFAULT_GROUP = "Allgemein"
        /** Group of channels saved from the scanner; stored in German like DEFAULT_GROUP. */
        const val SCAN_GROUP = "Scanner-Funde"

        /** The built-in group names are stored in German and shown in the app language. */
        fun groupLabel(g: String): String = when (g) {
            // bare tr(): the key collector (tools/i18n/keys.py) skips qualified calls
            DEFAULT_GROUP -> tr("Allgemein")
            SCAN_GROUP -> tr("Scanner-Funde")
            else -> g
        }

        /** The stored name for what the group field shows: a built-in group typed in the app language is that group. */
        fun groupOfLabel(label: String): String = label.trim().let { l ->
            listOf(DEFAULT_GROUP, SCAN_GROUP).firstOrNull { groupLabel(it).equals(l, ignoreCase = true) } ?: label
        }
    }
}

/** A stored DAB+ station: service ID, name and the channel (ensemble) it is on. */
data class DabStation(
    val sid: Int,
    val label: String,
    val ensemble: String,
    val channel: String,
    val bitrate: Int = 0,
    val plus: Boolean = true,
)

/** DAB Band III channels 5A-13F with their centre frequencies. */
val DAB_CHANNELS: List<Pair<String, Long>> = listOf(
    "5A" to 174928000, "5B" to 176640000, "5C" to 178352000, "5D" to 180064000,
    "6A" to 181936000, "6B" to 183648000, "6C" to 185360000, "6D" to 187072000,
    "7A" to 188928000, "7B" to 190640000, "7C" to 192352000, "7D" to 194064000,
    "8A" to 195936000, "8B" to 197648000, "8C" to 199360000, "8D" to 201072000,
    "9A" to 202928000, "9B" to 204640000, "9C" to 206352000, "9D" to 208064000,
    "10A" to 209936000, "10B" to 211648000, "10C" to 213360000, "10D" to 215072000,
    "11A" to 216928000, "11B" to 218640000, "11C" to 220352000, "11D" to 222064000,
    "12A" to 223936000, "12B" to 225648000, "12C" to 227360000, "12D" to 229072000,
    "13A" to 230784000, "13B" to 232496000, "13C" to 234208000, "13D" to 235776000,
    "13E" to 237488000, "13F" to 239200000,
).map { it.first to it.second.toLong() }

/** Centre frequency (Hz) of a DAB channel such as "12C", null if unknown. */
fun dabChannelFreq(name: String): Long? = DAB_CHANNELS.firstOrNull { it.first == name }?.second

/** Frequencies the 433 MHz decoder can use. */
data class IsmBand(private val labelDe: String, val freq: Long) {
    val label: String get() = localDecimal(labelDe)
}

val ISM_BANDS = listOf(
    IsmBand("433,92 MHz", 433_920_000),
    IsmBand("868,3 MHz", 868_300_000),
    IsmBand("315 MHz", 315_000_000),
    IsmBand("915 MHz", 915_000_000),
)

/** Formats a frequency in Hz as "100,300 MHz" style text (German decimal comma). */
fun formatMhz(hz: Long, decimals: Int = 3): String {
    val s = String.format(app.pocketspectra.i18n.I18n.locale, "%.${decimals}f", hz / 1e6)
    return "$s MHz"
}

/**
 * kHz below 30 MHz (as usual on long/medium/short wave), MHz above. As many decimals as the
 * frequency needs down to 10 Hz, so a 6.25 kHz channel ("446,00625 MHz") and the 10 Hz steps
 * of the CW bands are not shown rounded.
 */
fun formatFreq(hz: Long): String = if (hz < 30_000_000) {
    String.format(app.pocketspectra.i18n.I18n.locale, "%.${freqDecimals(hz)}f kHz", hz / 1e3)
} else {
    formatMhz(hz, 3 + freqDecimals(hz))
}

/** Decimals below 1 kHz that [hz] needs: none on a whole kHz, one on a whole 100 Hz, else two. */
private fun freqDecimals(hz: Long): Int = if (hz % 1000 == 0L) 0 else if (hz % 100 == 0L) 1 else 2

/** "12,5 kHz" / "1,5 MHz" style text for filter widths. */
/** Channel width in Hz for spectrum marker and scanner; the automatic WFM width (0) counts as 200 kHz. */
fun channelWidth(bw: Int): Int = if (bw <= 0) 200_000 else bw

/** Width label; 0 is the automatic WFM width. */
fun formatBandwidth(hz: Int): String = when {
    hz <= 0 -> tr("Auto")
    hz >= 1000 && hz % 1000 == 0 -> "${hz / 1000} kHz"
    // "12,5 kHz", "8,33 kHz": no zeros at the end
    hz >= 1000 -> String.format(app.pocketspectra.i18n.I18n.locale, "%.2f kHz", hz / 1000.0).replace(Regex("[.,]?0+(?= kHz)"), "")
    else -> "$hz Hz"
}

/**
 * A number written in the code with a decimal comma ("87,5–108 MHz", "45,45") shown with the
 * decimal mark of the app language ("87.5–108 MHz" in English and Chinese).
 */
fun localDecimal(s: String): String {
    val sep = java.text.DecimalFormatSymbols.getInstance(app.pocketspectra.i18n.I18n.locale).decimalSeparator
    return if (sep == ',') s else Regex("(?<=\\d),(?=\\d)").replace(s, sep.toString())
}

/**
 * Number with the right noun form: countOf(1, "Signal", "Signale") = "1 Signal", else "n Signale".
 * Chinese puts a measure word between the two («3 条消息»), which a bare noun cannot carry: the
 * nouns counted most have their own count texts below.
 */
fun countOf(n: Number, one: String, many: String): String {
    val w = if (app.pocketspectra.i18n.isOne(n)) one else many
    // the nouns are translated capitalised (as headings); after a number only German keeps that
    return "$n ${if (app.pocketspectra.i18n.I18n.lang == "de") w else w.replaceFirstChar { it.lowercaseChar() }}"
}

// Counts with a text of their own per noun, so that Chinese can add the measure word.
fun countMessages(n: Number) = trCount(n, N("{0} Nachricht"), N("{0} Nachrichten"), n)
fun countAircraft(n: Number) = trCount(n, N("{0} Flugzeug"), N("{0} Flugzeuge"), n)
fun countStations(n: Number) = trCount(n, N("{0} Station"), N("{0} Stationen"), n)
fun countPackets(n: Number) = trCount(n, N("{0} Paket"), N("{0} Pakete"), n)
fun countShips(n: Number) = trCount(n, N("{0} Schiff"), N("{0} Schiffe"), n)
fun countSondes(n: Number) = trCount(n, N("{0} Sonde"), N("{0} Sonden"), n)
fun countChannels(n: Number) = trCount(n, N("{0} Kanal"), N("{0} Kanäle"), n)
fun countCarriers(n: Number) = trCount(n, N("{0} Träger||Einzahl"), N("{0} Träger"), n)
