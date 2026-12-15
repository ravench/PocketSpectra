// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.data

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr

import androidx.compose.ui.graphics.Color

/** Kinds of radio services, each with its own colour in the band strip. */
enum class BandCategory(private val labelDe: String, val color: Color) {
    BROADCAST(N("Rundfunk"), Color(0xFF4F8EF7)),
    AMATEUR(N("Amateurfunk"), Color(0xFF3FBF7F)),
    AIR(N("Flugfunk"), Color(0xFF38C6D9)),
    MARINE(N("Seefunk"), Color(0xFF2A9D8F)),
    CITIZEN(N("Jedermannfunk"), Color(0xFFF2A541)),
    UTILITY(N("Betriebs-/Behördenfunk"), Color(0xFF9AA7B4)),
    SATELLITE(N("Satelliten"), Color(0xFFB57EDC)),
    DIGITAL(N("Digital / Sensoren"), Color(0xFFE06C75)),
    TIME(N("Zeit & Wetter"), Color(0xFFD9C35A)),
    ;

    val label: String get() = tr(labelDe)
}

/**
 * One band or channel range. [freq] is a sensible frequency to jump to (default: band start).
 * [note] says what can be heard there and whether it needs a HF-capable stick.
 */
data class Band(
    val nameDe: String,
    val start: Long,
    val end: Long,
    val category: BandCategory,
    val demod: Demod,
    val step: Int,
    val bandwidth: Int = demod.defaultBandwidth,
    val freq: Long = start,
    val noteDe: String = "",
) {
    val name: String get() = tr(nameDe)
    val note: String get() = if (noteDe.isEmpty()) "" else tr(noteDe)
    val hf: Boolean get() = start < 24_000_000
    val width: Long get() = end - start
    /** True if [hz] lies in this band. */
    operator fun contains(hz: Long) = hz in start..end
}

// unit helpers for the table below
private const val k = 1_000L
private const val M = 1_000_000L

/** German / IARU Region 1 band plan (simplified, for orientation). */
val BAND_PLAN: List<Band> = listOf(
    // ---- long / medium wave
    Band(N("Zeitzeichen DCF77"), 77_400, 77_600, BandCategory.TIME, Demod.CW, 10, 250, 77_500, N("Funkuhr-Sender Mainflingen (Sekundentakt)")),
    Band(N("2200-m-Band"), 135_700, 137_800, BandCategory.AMATEUR, Demod.CW, 10, 250, noteDe = N("Amateurfunk Langwelle")),
    Band(N("Langwelle"), 148_500, 283_500, BandCategory.BROADCAST, Demod.AM, 9_000, 8_000, 153_000, N("AM-Rundfunk (9-kHz-Raster)")),
    Band(N("630-m-Band"), 472_000, 479_000, BandCategory.AMATEUR, Demod.CW, 10, 500),
    Band("NAVTEX", 516_500, 518_500, BandCategory.MARINE, Demod.USB, 10, 500, 517_000, N("Seewetter/Navigationswarnungen (FSK)")),
    Band(N("Mittelwelle"), 526_500, 1_606_500, BandCategory.BROADCAST, Demod.AM, 9_000, 8_000, 531_000, N("AM-Rundfunk, abends Fernempfang")),
    Band(N("160-m-Band"), 1_810 * k, 2_000 * k, BandCategory.AMATEUR, Demod.LSB, 100, 2_700, 1_840 * k),
    // ---- short wave broadcast (meter bands)
    Band(N("KW 120 m"), 2_300 * k, 2_495 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("KW 90 m"), 3_200 * k, 3_400 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("80-m-Band"), 3_500 * k, 3_800 * k, BandCategory.AMATEUR, Demod.LSB, 100, 2_700, 3_650 * k, N("abends lebhaft")),
    Band(N("KW 75 m"), 3_900 * k, 4_000 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("VOLMET Shannon"), 3_412 * k, 3_414 * k, BandCategory.TIME, Demod.USB, 100, 2_700, 3_413 * k, N("Flugwetter (Sprache)")),
    Band(N("KW 60 m"), 4_750 * k, 5_060 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("60-m-Band"), 5_351_500, 5_366_500, BandCategory.AMATEUR, Demod.USB, 100, 2_700),
    Band(N("VOLMET Shannon"), 5_504 * k, 5_506 * k, BandCategory.TIME, Demod.USB, 100, 2_700, 5_505 * k, N("Flugwetter (Sprache)")),
    Band(N("KW 49 m"), 5_900 * k, 6_200 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000, 5_900 * k, N("beliebtestes KW-Rundfunkband")),
    Band(N("40-m-Band"), 7_000 * k, 7_200 * k, BandCategory.AMATEUR, Demod.LSB, 100, 2_700, 7_100 * k),
    Band(N("KW 41 m"), 7_200 * k, 7_450 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("VOLMET Shannon"), 8_956 * k, 8_958 * k, BandCategory.TIME, Demod.USB, 100, 2_700, 8_957 * k, N("Flugwetter (Sprache)")),
    Band(N("KW 31 m"), 9_400 * k, 9_900 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("30-m-Band"), 10_100 * k, 10_150 * k, BandCategory.AMATEUR, Demod.CW, 10, 500),
    Band(N("KW 25 m"), 11_600 * k, 12_100 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("VOLMET Shannon"), 13_263 * k, 13_265 * k, BandCategory.TIME, Demod.USB, 100, 2_700, 13_264 * k, N("Flugwetter (Sprache)")),
    Band(N("KW 22 m"), 13_570 * k, 13_870 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("20-m-Band"), 14_000 * k, 14_350 * k, BandCategory.AMATEUR, Demod.USB, 100, 2_700, 14_200 * k, N("weltweite Verbindungen")),
    Band(N("KW 19 m"), 15_100 * k, 15_800 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("KW 16 m"), 17_480 * k, 17_900 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("17-m-Band"), 18_068 * k, 18_168 * k, BandCategory.AMATEUR, Demod.USB, 100, 2_700),
    Band(N("KW 15 m"), 18_900 * k, 19_020 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("15-m-Band"), 21_000 * k, 21_450 * k, BandCategory.AMATEUR, Demod.USB, 100, 2_700, 21_200 * k),
    Band(N("KW 13 m"), 21_450 * k, 21_850 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("12-m-Band"), 24_890 * k, 24_990 * k, BandCategory.AMATEUR, Demod.USB, 100, 2_700),
    Band(N("KW 11 m"), 25_670 * k, 26_100 * k, BandCategory.BROADCAST, Demod.SAM, 5_000, 8_000),
    Band(N("CB-Funk"), 26_565 * k, 27_405 * k, BandCategory.CITIZEN, Demod.NFM, 10_000, 12_500, 27_065 * k, N("80 Kanäle, FM/AM; Kanal 9 Notruf")),
    Band(N("10-m-Band"), 28_000 * k, 29_700 * k, BandCategory.AMATEUR, Demod.USB, 100, 2_700, 28_500 * k, N("oberhalb 29,5 MHz FM")),
    // ---- VHF
    Band(N("6-m-Band"), 50 * M, 52 * M, BandCategory.AMATEUR, Demod.USB, 100, 2_700, 50_150 * k),
    Band(N("4-m-Band"), 70_150 * k, 70_200 * k, BandCategory.AMATEUR, Demod.NFM, 12_500),
    Band(N("UKW-Rundfunk"), 87_500 * k, 108 * M, BandCategory.BROADCAST, Demod.WFM, 100_000, 180_000, 100 * M, N("Stereo, RDS")),
    Band(N("Flugnavigation"), 108 * M, 117_975 * k, BandCategory.AIR, Demod.AM, 50_000, 8_000, 113 * M, N("VOR/ILS-Funkfeuer (Morsekennung)")),
    Band(N("Flugfunk"), 118 * M, 136_975 * k, BandCategory.AIR, Demod.AM, 8_333, 8_000, 121_500 * k, N("Sprechfunk, 121,5 MHz Notfrequenz")),
    Band(N("Wettersatelliten"), 137 * M, 138 * M, BandCategory.SATELLITE, Demod.NFM, 5_000, 25_000, 137_900 * k, N("Meteor-M LRPT 137,1/137,9 MHz")),
    Band(N("2-m-Band"), 144 * M, 146 * M, BandCategory.AMATEUR, Demod.NFM, 12_500, 12_500, 145_500 * k, N("Relais 145,6–145,8; SSB unter 144,4")),
    Band("ISS", 145_799 * k, 145_801 * k, BandCategory.SATELLITE, Demod.NFM, 5_000, 25_000, 145_800 * k, N("Raumstation: Sprechfunk/SSTV")),
    Band(N("Betriebsfunk 2 m"), 146 * M, 174 * M, BandCategory.UTILITY, Demod.NFM, 12_500, 12_500, 150 * M, N("Taxi, Firmen, Bahn (teils digital)")),
    Band(N("Freenet"), 149_025 * k, 149_118_750, BandCategory.CITIZEN, Demod.NFM, 12_500, 12_500, 149_025 * k, N("6 Kanäle, anmeldefrei")),
    Band(N("Seefunk"), 156 * M, 162_025 * k, BandCategory.MARINE, Demod.NFM, 25_000, 25_000, 156_800 * k, N("Kanal 16 = 156,800 MHz (Anruf/Notruf)")),
    Band(N("DAB+ Band III"), 174 * M, 240 * M, BandCategory.DIGITAL, Demod.WFM, 100_000, 180_000, 178_352 * k, N("Digitalradio (Tab DAB+)")),
    Band(N("Militär-Flugfunk"), 225 * M, 400 * M, BandCategory.AIR, Demod.AM, 25_000, 8_000, 243 * M, N("243,0 MHz Notfrequenz")),
    Band(N("BOS digital (TETRA)"), 380 * M, 395 * M, BandCategory.UTILITY, Demod.NFM, 25_000, 25_000, 385 * M, N("Gespräche nicht hörbar; Netzanzeige (Digital → TETRA)")),
    // ---- UHF
    Band(N("70-cm-Band"), 430 * M, 440 * M, BandCategory.AMATEUR, Demod.NFM, 12_500, 12_500, 438 * M, N("Relais 438,6–439,4")),
    Band(N("Amateursatelliten"), 435 * M, 438 * M, BandCategory.SATELLITE, Demod.NFM, 5_000, 12_500, 436 * M),
    Band("LPD 433", 433_050 * k, 434_790 * k, BandCategory.CITIZEN, Demod.NFM, 25_000, 12_500, 433_075 * k, N("69 Kanäle, Handfunkgeräte")),
    Band("ISM 433", 433_850 * k, 434_000 * k, BandCategory.DIGITAL, Demod.NFM, 25_000, 25_000, 433_920 * k, N("Wettersensoren, Fernbedienungen (Digital → Sensoren)")),
    Band(N("DAPNET Funkruf"), 439_975 * k, 440 * M, BandCategory.DIGITAL, Demod.NFM, 12_500, 12_500, 439_987_500, N("POCSAG (Digital → Pager)")),
    Band(N("Betriebsfunk 70 cm"), 440 * M, 470 * M, BandCategory.UTILITY, Demod.NFM, 12_500, 12_500, 450 * M),
    Band("PMR446", 446 * M, 446_200 * k, BandCategory.CITIZEN, Demod.NFM, 12_500, 12_500, 446_006_250, N("16 Kanäle, Handfunkgeräte")),
    Band("DVB-T2", 470 * M, 694 * M, BandCategory.DIGITAL, Demod.WFM, 8_000_000, 180_000, 474 * M, N("Digitalfernsehen (nicht hörbar)")),
    Band("SRD 868", 868 * M, 870 * M, BandCategory.DIGITAL, Demod.NFM, 25_000, 25_000, 868_300 * k, N("Sensoren, Smart Home, LoRa")),
    Band("ADS-B", 1_089 * M, 1_091 * M, BandCategory.DIGITAL, Demod.AM, 100_000, 15_000, 1_090 * M, N("Flugzeug-Transponder (Tab ADS-B)")),
    Band(N("23-cm-Band"), 1_240 * M, 1_300 * M, BandCategory.AMATEUR, Demod.NFM, 12_500, 12_500, 1_296 * M),
    Band(N("Inmarsat"), 1_525 * M, 1_559 * M, BandCategory.SATELLITE, Demod.USB, 1_000, 3_000, 1_545 * M, N("Satellitenkommunikation, braucht Patchantenne + LNA")),
)

/** The most specific (narrowest) band that contains [hz], if any. */
fun bandAt(hz: Long): Band? = BAND_PLAN.filter { hz in it }.minByOrNull { it.width }

/** Bands overlapping a frequency window, widest first (so narrow ones are drawn on top). */
fun bandsIn(start: Long, end: Long): List<Band> =
    BAND_PLAN.filter { it.end >= start && it.start <= end }.sortedByDescending { it.width }
