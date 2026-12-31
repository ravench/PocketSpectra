// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.countOf
import app.pocketspectra.data.formatMhz
import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount

/**
 * A range of the user's own for the DMR/dPMR/M17/D-STAR/YSF channel search: channels from [from]
 * every [raster] Hz up to [to] (included when it lies on the raster). The start sets the grid, so
 * a raster with an offset (446.10625 MHz in 12.5 kHz steps) is entered as its first channel.
 * [raster] = [FREE] («Frei»): no channels, the search takes its candidates from the peaks of the
 * spectrum anywhere in the range ([Scanner.startFree]).
 */
data class VoiceRange(val from: Long, val to: Long, val raster: Int) {
    /** For the preferences: "from,to,raster". */
    fun encode() = "$from,$to,$raster"

    /** «Frei»: searched without a raster. */
    val free: Boolean get() = raster == FREE

    companion object {
        /** The rasters offered (dPMR 6.25, DMR/M17/D-STAR/YSF 12.5, wide 25 kHz). */
        val RASTERS = listOf(6_250, 12_500, 25_000)
        /** The fourth choice beside [RASTERS], «Frei»: no raster, signals are found where they are. */
        const val FREE = 0
        /** Lowest frequency: the same as the frequency keypad of the screen (the tuner's range; no direct sampling here). */
        const val MIN_HZ = 24_000_000L
        const val MAX_HZ = MAX_FREQ_HZ
        /**
         * Longest estimated pass without hits ([passMs]) a range may take, in ms. The pass time
         * follows the width of the range (stick windows), not the number of channels in it. 35 s
         * keeps every range the earlier limit of 2000 channels allowed searchable on both
         * connections (50 MHz in 25 kHz steps: 54 windows, 32.4 s over rtl_tcp). «Frei» has no
         * channels at all and is held to the same limit.
         */
        const val MAX_PASS_MS = 35_000L
        /** Estimated time per stick window: retune, then two fresh spectra at 25 per second (rtl_tcp: buffered samples are skipped first). */
        const val WINDOW_MS = 150L
        const val WINDOW_NET_MS = 600L
        /**
         * «Frei»: per window the retune and the first samples before the dwell of the searches'
         * spectrum starts (with a USB stick; rtl_tcp: [WINDOW_NET_MS]). An estimate, to be measured on a device.
         */
        const val FREE_SETTLE_MS = 50

        /**
         * Reads what [encode] wrote; null if it is not a usable range. Checked as over USB (the
         * faster connection): a range stored there stays stored over rtl_tcp, where the screen
         * says why it is too wide. [mode]: the mode it was stored for («Frei» dwells by mode).
         */
        fun decode(s: String?, mode: VoiceMode = VoiceMode.DMR): VoiceRange? {
            val p = s?.split(',')?.mapNotNull { it.trim().toLongOrNull() } ?: return null
            if (p.size != 3) return null
            return VoiceRange(p[0], p[1], p[2].toInt()).takeIf { check(it.from, it.to, it.raster, mode = mode) == null }
        }

        /** The default for [mode] before the user has entered one: 1 MHz from [freq] upwards in the mode's raster. */
        fun default(mode: VoiceMode, freq: Long): VoiceRange {
            val from = freq.coerceIn(MIN_HZ, MAX_HZ - 1_000_000)
            return VoiceRange(from, from + 1_000_000, mode.raster)
        }

        /** Number of channels from [from] to [to] in [raster]. */
        fun count(from: Long, to: Long, raster: Int): Long = if (to < from || raster <= 0) 0 else (to - from) / raster + 1

        /** The channel frequencies of the range. */
        fun channels(from: Long, to: Long, raster: Int): List<Long> =
            if (raster <= 0 || to < from) emptyList() else (0 until count(from, to, raster)).map { from + it * raster }

        /**
         * Why the range cannot be searched (one sentence for the screen), null if it can; [network]:
         * over rtl_tcp (slower windows, see [passProblem]); [mode]: whose dwell «Frei» uses.
         */
        fun check(from: Long?, to: Long?, raster: Int, network: Boolean = false, mode: VoiceMode = VoiceMode.DMR): String? = when {
            from == null || to == null -> tr("In MHz eingeben, z. B. 430,000.")
            from < MIN_HZ || to > MAX_HZ ->
                tr("Stick-Bereich: {0} bis {1}.", formatMhz(MIN_HZ, 0).removeSuffix(" MHz"), formatMhz(MAX_HZ, 0))
            from >= to -> tr("Ende muss über dem Anfang liegen.")
            raster !in RASTERS && raster != FREE -> tr("Raster wählen.")
            else -> passProblem(VoiceRange(from, to, raster), network, mode)
        }

        /**
         * Why one pass over [r] without hits is too long on this connection ([network]: rtl_tcp),
         * null if it takes at most [MAX_PASS_MS]. [mode] counts for «Frei» only ([passMs]).
         */
        fun passProblem(r: VoiceRange, network: Boolean, mode: VoiceMode = VoiceMode.DMR): String? {
            val ms = passMs(r, network, mode)
            if (ms <= MAX_PASS_MS) return null
            return tr("Ein Durchlauf ohne Funde dauert ca. {0} s, höchstens {1} s: Bereich kleiner.", seconds(ms), MAX_PASS_MS / 1000)
        }

        /**
         * Stick windows one pass over the range needs (as the search groups the channels; «Frei»:
         * gap-free windows over the range). Counted on the raster without building the channels:
         * cheap for any range the fields accept.
         */
        fun windows(r: VoiceRange): Int =
            if (r.free) planSearchWindows(r.from, r.to, NativeSdr.RATE_ANALOG).size
            else countScanWindows(count(r.from, r.to, r.raster).toInt(), { r.from + it.toLong() * r.raster }, NativeSdr.RATE_ANALOG)

        /** Rough time of one pass in which no channel is busy, in ms ([mode]: «Frei» looks longer at bursty bands, see [SearchProfile.dwellMs]). */
        fun passMs(r: VoiceRange, network: Boolean, mode: VoiceMode = VoiceMode.DMR): Long =
            if (r.free) freeProfile(mode).passMs(r.from, r.to, NativeSdr.RATE_ANALOG, if (network) WINDOW_NET_MS.toInt() else FREE_SETTLE_MS)
            else windows(r) * if (network) WINDOW_NET_MS else WINDOW_MS

        /** [ms] in seconds with one decimal, as the screen shows them ("0,3"). */
        private fun seconds(ms: Long) = String.format(app.pocketspectra.i18n.I18n.locale, "%.1f", ms / 1000.0)

        /** "121 Kanäle · 2 Stick-Fenster · Durchlauf ohne Funde ca. 0,3 s"; «Frei»: "Frei · 2 Stick-Fenster · …" */
        fun summary(r: VoiceRange, network: Boolean, mode: VoiceMode = VoiceMode.DMR): String {
            val s = seconds(passMs(r, network, mode))
            val w = windows(r)
            if (r.free) return trCount(w, N("Frei · {0} Stick-Fenster · Durchlauf ohne Funde ca. {1} s||Einzahl"), N("Frei · {0} Stick-Fenster · Durchlauf ohne Funde ca. {1} s"), w, s)
            val n = count(r.from, r.to, r.raster).toInt()
            return trCount(w, N("{0} · {1} Stick-Fenster · Durchlauf ohne Funde ca. {2} s||Einzahl"), N("{0} · {1} Stick-Fenster · Durchlauf ohne Funde ca. {2} s"), countOf(n, tr("Kanal"), tr("Kanäle")), w, s)
        }

        /**
         * What «Frei» looks for in [mode]: the mode's width limits ([SearchProfile]). dPMR is about
         * 4 kHz wide, the others 5 to 10 kHz in 12.5 kHz channels. NXDN runs as the choice «NXDN»,
         * which detects the rate ([VoiceChoice.NXDN]): both rates' signals are looked for, NXDN 4800
         * as narrow as dPMR (about 4 kHz) and NXDN 9600 as wide as M17, with dPMR's raster and
         * dwell. Its raster names no signal ([freeCandidates] lists each at its measured centre), it
         * only sets how far past the ends of the range a centre may lie.
         */
        fun freeProfile(mode: VoiceMode): SearchProfile = when (mode) {
            VoiceMode.DMR -> SearchProfile.DMR
            VoiceMode.DPMR -> SearchProfile.DPMR
            VoiceMode.NXDN48, VoiceMode.NXDN96 -> FREE_NXDN
            VoiceMode.DSTAR -> SearchProfile.DSTAR
            VoiceMode.YSF -> SearchProfile.YSF
            VoiceMode.M17 -> SearchProfile.M17
            VoiceMode.P25 -> SearchProfile.P25
            VoiceMode.TETRA -> FREE_TETRA
        }

        /** «Frei» for the choice NXDN: NXDN48's lower limit (dPMR's), NXDN96's upper one (M17's). */
        private val FREE_NXDN = SearchProfile.DPMR.copy(maxWidthHz = SearchProfile.M17.maxWidthHz)

        /** «Frei» for TETRA: a Direct Mode radio sends in one of four timeslots, so it dwells like DMR. */
        private val FREE_TETRA = SearchProfile.TETRA.copy(burstyDwell = true)
    }
}
