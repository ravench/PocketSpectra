// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.data

import app.pocketspectra.i18n.tr

import app.pocketspectra.sdr.Function
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One file in the recordings folder: audio (WAV) or raw samples (cu8). The metadata of a raw
 * recording is in its name, so the file stays usable with other programs:
 *   PS_<FUNCTION>_<centre Hz>_<sample rate>_<tuned Hz>_<yyyyMMdd-HHmmss>.cu8
 */
data class Recording(val file: File) {
    val isRaw: Boolean get() = file.name.endsWith(".cu8")
    private val parts: List<String> get() = file.nameWithoutExtension.split('_')
    /** Function the raw recording was made with (null for WAV or foreign files). */
    val function: Function? get() = if (isRaw) runCatching { Function.valueOf(parts[1]) }.getOrNull() else null
    val centerHz: Long get() = parts.getOrNull(2)?.toLongOrNull() ?: 0
    val sampleRate: Int get() = parts.getOrNull(3)?.toIntOrNull() ?: 0
    val tunedHz: Long get() = parts.getOrNull(4)?.toLongOrNull() ?: centerHz
    val sizeBytes: Long get() = file.length()

    /** Length in seconds: raw = 2 bytes per sample, WAV = 16-bit stereo after the 44-byte header. */
    val seconds: Long get() = when {
        isRaw && sampleRate > 0 -> sizeBytes / 2 / sampleRate
        !isRaw -> wavRate()?.let { (sizeBytes - 44) / 4 / it } ?: 0
        else -> 0
    }

    private fun wavRate(): Int? = runCatching {
        file.inputStream().use { s ->
            val h = ByteArray(28)
            if (s.read(h) < 28) return null
            (h[24].toInt() and 0xff) or ((h[25].toInt() and 0xff) shl 8) or ((h[26].toInt() and 0xff) shl 16)
        }
    }.getOrNull()?.takeIf { it > 0 }

    /** Readable title: "Radio · 100,4 MHz" for raw recordings, the station name for WAV files. */
    val title: String get() = if (isRaw) "${functionName(function)} · ${formatFreq(tunedHz)}"
        else file.nameWithoutExtension.removePrefix("PS_").substringBeforeLast('_').replace('-', ' ')

    /** Can be played back as sample source (functions that work with a fixed recorded band). */
    val playable: Boolean get() = function in PLAYABLE && sampleRate > 0 && centerHz > 0

    companion object {
        val PLAYABLE = setOf(Function.RADIO, Function.ISM, Function.ADSB, Function.PAGER, Function.AIS, Function.ACARS, Function.APRS, Function.SATTLM, Function.SONDE, Function.VDL2, Function.DIGIVOICE, Function.LORA)
    }
}

/**
 * What the list shows of a recording, read once: size, date and length each ask the file system,
 * and the length of a WAV file is in its header. [RecordingStore.listInfo] reads them off the main thread.
 */
data class RecordingInfo(val rec: Recording, val sizeBytes: Long, val seconds: Long, val modified: Long) {
    val file: File get() = rec.file
}

/** The recordings folder in the app's private storage (shared via FileProvider). */
object RecordingStore {
    /** Folder of all recordings (created if missing); shared via the FileProvider path "recordings". */
    fun dir(filesDir: File): File = File(filesDir, "recordings").apply { mkdirs() }

    /** All recordings, newest first. */
    fun list(filesDir: File): List<Recording> =
        dir(filesDir).listFiles { f -> f.name.endsWith(".wav") || f.name.endsWith(".cu8") }
            ?.sortedByDescending { it.lastModified() }?.map { Recording(it) } ?: emptyList()

    /** [list] with what each row shows; reads every file's size, date and (WAV) header: not for the main thread. */
    fun listInfo(filesDir: File): List<RecordingInfo> =
        list(filesDir).map { RecordingInfo(it, it.sizeBytes, it.seconds, it.file.lastModified()) }

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    /** New file for a raw recording with its metadata in the name. */
    fun rawFile(filesDir: File, f: Function, centerHz: Long, rate: Int, tunedHz: Long): File =
        File(dir(filesDir), "PS_${f.name}_${centerHz}_${rate}_${tunedHz}_${stamp()}.cu8")

    /** New WAV file; [label] (station name) is reduced to safe characters (letters and digits of any script). */
    fun audioFile(filesDir: File, label: String): File {
        val safe = safeLabel(label).ifEmpty { tr("Audio") }
        return File(dir(filesDir), "PS_${safe}_${stamp()}.wav")
    }
}

/** Short name of a function for recording titles. */
private fun functionName(f: Function?): String = when (f) {
    Function.RADIO -> tr("Radio")
    Function.DAB -> "DAB+"
    Function.ISM -> "433 MHz"
    Function.ADSB -> "ADS-B"
    Function.PAGER -> tr("Pager")
    Function.SSTV -> "SSTV"
    Function.FAX -> tr("Wetterfax")
    Function.RTTY -> "RTTY"
    Function.PSK -> "PSK31"
    Function.OLIVIA -> "Olivia"
    Function.HELL -> "Hellschreiber"
    Function.MFSK -> "MFSK"
    Function.DOMINO -> "DominoEX"
    Function.MT63 -> "MT63"
    Function.NAVTEX -> "NAVTEX"
    Function.LORA -> "LoRa"
    Function.DCF77 -> "DCF77"
    Function.WXSAT -> tr("Wettersatellit")
    Function.LRPT -> tr("Meteor")
    Function.AIS -> "AIS"
    Function.ACARS -> "ACARS"
    Function.APRS -> "APRS"
    Function.SATTLM -> tr("Sat-Telemetrie")
    Function.SONDE -> tr("Radiosonde")
    Function.VDL2 -> "VDL2"
    Function.DIGIVOICE -> tr("Digitale Sprache")
    Function.FT8 -> "FT8 / FT4 / WSPR / JS8 / Q65 / MSK144 / FST4"
    else -> tr("Rohsignal")
}

/** A station name for a file name: letters and digits of any script ("España", "中央人民广播电台"), no separators. */
internal fun safeLabel(label: String): String = label.replace(Regex("[^\\p{L}\\p{N}.,+-]+"), "-").trim('-').take(40)

