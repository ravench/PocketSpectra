// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.desktop

import app.pocketspectra.PocketSpectraApp
import app.pocketspectra.data.Demod
import app.pocketspectra.data.Recording
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Engine
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.GainMode
import app.pocketspectra.sdr.Radio
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.util.Locale
import kotlin.system.exitProcess

/**
 * Command line and headless mode of the Linux edition: the same Radio, engine and decoders as the
 * window, without a window. Decoded results go to stdout (one line each, text or JSON), status and
 * log lines to stderr. Without --secs it runs until Ctrl+C or SIGTERM (headless service).
 */
object Cli {
    const val USAGE = """Pocket Spectra – Kommandozeile

  pocketspectra                     Fenster (wie bisher)
  pocketspectra functions           Funktionen auflisten
  pocketspectra run <funktion> [Optionen]
  pocketspectra autorec <schritte> [--server <h[:p]>] [--name <n>]
                                    Auto-Recorder: Schritte nacheinander, am Ende ein HTML-Bericht
  pocketspectra help

Schritte für autorec: funktion[@frequenz]:minuten, mit Komma getrennt
  z. B. adsb:10,pager@466.075M:10,radio@100.6M:5

Optionen für run:
  --freq <f>        Frequenz: 147.325M, 433.92M, 1090M, 145800k oder Hz
  --demod <d>       nur radio: WFM, NFM, AM, USB, LSB, CW …
  --service <name>  nur dab: Sender nach dem Suchlauf abspielen
  --secs <n>        nach n Sekunden beenden (ohne: bis Strg+C / SIGTERM)
  --server <h[:p]>  rtl_tcp-Server statt USB-Stick (Port 1234, wenn keiner angegeben)
  --file <f.cu8> --center <f> --rate <n> [--tuned <f>]
                    Rohaufnahme statt Stick (radio, ism, adsb, pager, ais, acars,
                    aprs, sonde, vdl2, digivoice)
  --json            eine JSON-Zeile je Ergebnis
  --status <n>      Statuszeile (Pegel, Gain, SNR, Überläufe) alle n s auf stderr, 0 = aus (10)
  --mute            ohne Ton (radio, dab, digivoice)
  --gain <g>        auto oder fester Wert in dB (z. B. 38.6; der Tuner nimmt die nächste Stufe)
  --gain-control <c> bei auto: app (eigene Regelung) oder stick (Tuner-AGC)
  --shared-settings die Einstellungen des Fensters verwenden (sonst eigenes Profil „cli“)

Beispiele:
  pocketspectra run pager --freq 147.325M --secs 60
  pocketspectra run adsb --json
  pocketspectra run radio --freq 100.6M --demod WFM --mute --secs 20
  pocketspectra run ism --server 10.42.24.31
  pocketspectra run pager --file rec.cu8 --center 147325000 --rate 960000
"""

    internal class Opts(val fn: Function, val map: Map<String, String>, val flags: Set<String>)

    /**
     * The options of run, read and checked before anything is applied: a wrong option ends the
     * run before --gain, --gain-control or --server change a stored setting.
     */
    internal class Checked(
        val freq: Long?, val secs: Long?, val gain: Int?, val gainMode: GainMode?,
        val server: Pair<String, Int>?, val file: String?, val center: Long, val rate: Int, val tuned: Long,
        val demod: Demod?,
    )

    /** A wrong command or option: main() prints it and ends with code 2, after the restoring finally. */
    internal class CliError(msg: String) : Exception(msg)

    /** Functions start() can run from the stick. */
    private val LIVE = setOf(
        Function.RADIO, Function.DAB, Function.ISM, Function.ADSB, Function.PAGER, Function.APRS, Function.SONDE,
        Function.VDL2, Function.TETRA, Function.TETRAPOL, Function.P25, Function.DIGIVOICE, Function.AIS,
        Function.ACARS, Function.FT8, Function.SSTV, Function.FAX, Function.RTTY,
    )

    private val VALUE_OPTS = setOf("freq", "demod", "service", "secs", "server", "file", "center", "rate", "tuned", "status", "gain", "gain-control")
    private val FLAG_OPTS = setOf("json", "mute", "shared-settings")

    /** Entry from main(): true when the arguments were a command (the window is not opened). */
    fun handles(args: Array<String>): Boolean = args.isNotEmpty()

    fun main(args: Array<String>) {
        try { command(args) } catch (e: CliError) {
            System.err.println(e.message)
            System.err.println("pocketspectra help zeigt die Optionen.")
            exitProcess(2)
        }
    }

    private fun command(args: Array<String>) {
        when (args[0]) {
            "help", "--help", "-h" -> { print(USAGE); exitProcess(0) }
            "functions" -> { Function.entries.filter { it != Function.IDLE }.forEach { println(it.name.lowercase()) }; exitProcess(0) }
            "run" -> {}
            "autorec" -> { autorec(args.drop(1)); return }
            else -> fail("Unbekannter Befehl: ${args[0]}")
        }
        val o = parse(args.drop(1))
        val c = check(o)
        System.setProperty("java.awt.headless", "true")
        if ("shared-settings" !in o.flags) useCliProfile()
        val ctx = androidx.compose.ui.platform.DesktopContext.app
        PocketSpectraApp.start(ctx)
        val restoreSource = Radio.source.value
        val restoreGain = Radio.settings.value.let { it.gain to it.gainMode }
        val code = try { run(o, c) } finally {
            Radio.stop()
            // --gain and --gain-control hold for this run only
            if ("gain" in o.map || "gain-control" in o.map) Radio.updateSettings { it.copy(gain = restoreGain.first, gainMode = restoreGain.second) }
            // --server holds for this run only: the stored connection stays as it was
            if ("server" in o.map) Radio.setSource(restoreSource.network, restoreSource.host, restoreSource.port)
        }
        Thread.sleep(300)
        exitProcess(code)
    }

    private fun fail(msg: String): Nothing = throw CliError(msg)

    /** "adsb:10,pager@466.075M:10" → steps. */
    internal fun parseSteps(spec: String): List<app.pocketspectra.sdr.RecStep> = spec.split(',').filter { it.isNotBlank() }.map { part ->
        val min = part.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..1440 } ?: fail("Minuten fehlen: $part")
        val head = part.substringBeforeLast(':')
        val name = head.substringBefore('@')
        val fn = Function.entries.firstOrNull { it.name.equals(name, true) && it in app.pocketspectra.sdr.AutoRecorder.STEP_FUNCTIONS && it != Function.WXSAT }
            ?: fail("Unbekannte Funktion: $name")
        val freq = if ('@' in head) parseFreq(head.substringAfter('@')) ?: fail("Frequenz nicht lesbar: $head") else app.pocketspectra.sdr.AutoRecorder.defaultFreq(fn)
        app.pocketspectra.sdr.RecStep(fn, if (app.pocketspectra.sdr.AutoRecorder.tunable(fn)) freq else null, if (fn == Function.RADIO) Demod.WFM else null, min)
    }

    /** Runs a program of steps with the auto recorder and prints the report's path. */
    private fun autorec(a: List<String>) {
        val spec = a.firstOrNull { !it.startsWith("--") } ?: fail("Schritte fehlen")
        val steps = parseSteps(spec)
        val server = a.indexOf("--server").takeIf { it >= 0 }?.let { a.getOrNull(it + 1) ?: fail("Wert fehlt für --server") }
        val name = a.indexOf("--name").takeIf { it >= 0 }?.let { a.getOrNull(it + 1) } ?: "CLI"
        System.setProperty("java.awt.headless", "true")
        useCliProfile()
        PocketSpectraApp.start(androidx.compose.ui.platform.DesktopContext.app)
        app.pocketspectra.sdr.AutoRecorder.load()
        val restoreSource = Radio.source.value
        server?.let { s -> Radio.setSource(true, s.substringBefore(':'), s.substringAfter(':', "").toIntOrNull() ?: 1234) }
        try {
            Engine.setAudioMuted(true)
            val rec = app.pocketspectra.sdr.AutoRecorder
            Runtime.getRuntime().addShutdownHook(Thread { rec.stop(); Thread.sleep(3000) })
            rec.start(app.pocketspectra.sdr.RecPlan(System.currentTimeMillis(), name, steps))
            var last = ""
            while (rec.live.value != null) {
                Thread.sleep(1000)
                rec.live.value?.let { l ->
                    val t = "schritt ${l.step + 1}/${steps.size} ${rec.stepLabel(steps[l.step])} resultate=${l.results}"
                    if (t != last) { System.err.println(t); last = t }
                }
            }
            println(rec.lastReport.value?.file?.absolutePath ?: "kein Bericht")
        } finally {
            if (server != null) Radio.setSource(restoreSource.network, restoreSource.host, restoreSource.port)
        }
        Thread.sleep(300)
        exitProcess(0)
    }

    internal fun parse(a: List<String>): Opts {
        val fnName = a.firstOrNull() ?: fail("Funktion fehlt (pocketspectra functions)")
        val fn = Function.entries.firstOrNull { it.name.equals(fnName, true) && it != Function.IDLE } ?: fail("Unbekannte Funktion: $fnName")
        val map = HashMap<String, String>()
        val flags = HashSet<String>()
        var i = 1
        while (i < a.size) {
            val k = a[i].removePrefix("--")
            when {
                !a[i].startsWith("--") -> fail("Unerwartet: ${a[i]}")
                k in FLAG_OPTS -> flags += k
                k in VALUE_OPTS -> { map[k] = a.getOrNull(i + 1) ?: fail("Wert fehlt für --$k"); i++ }
                else -> fail("Unbekannte Option: --$k")
            }
            i++
        }
        return Opts(fn, map, flags)
    }

    /** Own settings profile, so a test run never changes the window's settings; first run copies them. */
    private fun useCliProfile() {
        val base = File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: (System.getProperty("user.home") + "/.local/share"), "pocketspectra")
        val cli = File(base, "cli")
        if (!cli.exists()) {
            cli.mkdirs()
            base.listFiles { f -> f.isFile && f.name.endsWith(".properties") }?.forEach { it.copyTo(File(cli, it.name)) }
        }
        System.setProperty("pocketspectra.data", cli.absolutePath)
    }

    /** "147.325M", "145800k", "1.09G", "100.6" (MHz below 100 000) or Hz. */
    fun parseFreq(s: String): Long? {
        val t = s.trim().lowercase(Locale.ROOT).removeSuffix("hz")
        val (num, mul) = when (t.lastOrNull()) {
            'g' -> t.dropLast(1) to 1e9
            'm' -> t.dropLast(1) to 1e6
            'k' -> t.dropLast(1) to 1e3
            else -> t to 1.0
        }
        val v = num.toDoubleOrNull() ?: return null
        val hz = if (mul == 1.0 && v < 100_000) v * 1e6 else v * mul
        return Math.round(hz).takeIf { it > 0 }
    }

    /** Reads and checks every option of run without applying any; fails on the first wrong one. */
    internal fun check(o: Opts): Checked {
        val freq = o.map["freq"]?.let { parseFreq(it) ?: fail("Frequenz nicht lesbar: $it") }
        val secs = o.map["secs"]?.let { it.toLongOrNull() ?: fail("--secs: Zahl erwartet") }
        val gain = o.map["gain"]?.let { g ->
            if (g.equals("auto", true)) Engine.GAIN_AUTO
            else Math.round((g.toDoubleOrNull() ?: fail("--gain: auto oder dB")) * 10).toInt()
        }
        val gainMode = o.map["gain-control"]?.let { c -> GainMode.entries.firstOrNull { it.name.equals(c, true) } ?: fail("--gain-control: app oder stick") }
        val server = o.map["server"]?.let { s ->
            val host = if (s.startsWith("[")) s.substringBefore("]") + "]" else s.substringBefore(':')
            val port = (if (s.startsWith("[")) s.substringAfter("]").removePrefix(":") else s.substringAfter(':', "")).toIntOrNull() ?: 1234
            host to port
        }
        val file = o.map["file"]
        var center = 0L
        var rate = 0
        var tuned = 0L
        if (file != null) {
            center = o.map["center"]?.let { parseFreq(it) } ?: fail("--file braucht --center")
            rate = o.map["rate"]?.toIntOrNull() ?: fail("--file braucht --rate")
            tuned = o.map["tuned"]?.let { parseFreq(it) } ?: freq ?: center
            if (o.fn !in Recording.PLAYABLE) fail("${o.fn.name.lowercase()} lässt sich nicht aus einer Aufnahme abspielen")
        } else if (o.fn !in LIVE) fail("${o.fn.name.lowercase()} gibt es in der Kommandozeile noch nicht")
        val demod = if (file == null && o.fn == Function.RADIO) o.map["demod"]?.let { d -> Demod.entries.firstOrNull { it.name.equals(d, true) } ?: fail("Unbekannte Demodulation: $d") } else null
        return Checked(freq, secs, gain, gainMode, server, file, center, rate, tuned, demod)
    }

    private fun run(o: Opts, c: Checked): Int {
        val freq = c.freq
        val secs = c.secs
        val statusEvery = (o.map["status"]?.toLongOrNull() ?: 10L) * 1000
        val json = "json" in o.flags
        Engine.setAudioMuted("mute" in o.flags)
        c.gain?.let { v -> Radio.updateSettings { it.copy(gain = v) } }
        c.gainMode?.let { m -> Radio.updateSettings { it.copy(gainMode = m) } }
        c.server?.let { (host, port) -> Radio.setSource(true, host, port) }

        // results stored from earlier runs (pager messages, frames …) are not news of this run
        val out = Output(json).apply { baseline(o.fn) }
        val file = c.file
        if (file != null) {
            val center = c.center
            val rate = c.rate
            val tuned = c.tuned
            val dir = Files.createTempDirectory("pocketspectra-cli").toFile().apply { deleteOnExit() }
            val link = File(dir, "cli_${o.fn.name}_${center}_${rate}_$tuned.cu8")
            Files.createSymbolicLink(link.toPath(), File(file).absoluteFile.toPath())
            link.deleteOnExit()
            Radio.playRecording(Recording(link))
        } else {
            start(o, freq, c.demod)
        }

        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        Runtime.getRuntime().addShutdownHook(Thread { done.set(true); Radio.stop(); Thread.sleep(300) })
        val t0 = System.currentTimeMillis()
        var lastStatus = t0
        var sawPlayback = false
        var halfway = false
        var dabPlayed = false
        while (!done.get()) {
            Thread.sleep(200)
            out.poll(o.fn)
            val now = System.currentTimeMillis()
            val dev = Radio.device.value
            if (dev is DeviceState.Error && file == null && o.map["server"] == null && dev.message.isNotBlank() && now - t0 > 15_000 && Radio.function.value == Function.IDLE) {
                System.err.println("Fehler: ${dev.message}")
                return 1
            }
            if (file != null) {
                // playback loops at the end of the file: one pass, then stop
                val p = Radio.playbackProgress.value
                if (p > 0.5f) halfway = true
                if (halfway && p < 0.2f) break
                if (Radio.playback.value != null) sawPlayback = true
                else if (sawPlayback || now - t0 > 10_000) break
                if (dev is DeviceState.Error) { System.err.println("Fehler: ${dev.message}"); return 1 }
            }
            if (o.fn == Function.DAB && !dabPlayed && o.map["service"] != null && !Radio.dab.value.scanning && now - t0 > 3000) {
                val want = o.map["service"]!!
                val st = Radio.dab.value.stations.firstOrNull { it.label.trim().equals(want.trim(), true) }
                    ?: Radio.dab.value.stations.firstOrNull { it.label.contains(want, true) }
                if (st != null) { Radio.dabPlay(st); dabPlayed = true }
                else if (Radio.dab.value.stations.isNotEmpty()) { System.err.println("DAB: kein Sender „$want“"); return 1 }
            }
            if (statusEvery > 0 && now - lastStatus >= statusEvery) { lastStatus = now; status() }
            if (secs != null && now - t0 >= secs * 1000) break
        }
        out.poll(o.fn)
        return 0
    }

    private fun start(o: Opts, freq: Long?, demod: Demod?) {
        val f = freq
        when (o.fn) {
            Function.RADIO -> {
                demod?.let { Radio.setDemod(it) }
                if (f != null) Radio.tuneOrStart(f) else Radio.startRadio()
            }
            Function.DAB -> Radio.dabScan()
            Function.ISM -> { f?.let { Radio.setIsmFreq(it) }; Radio.startIsm() }
            Function.ADSB -> Radio.startAdsb()
            Function.PAGER -> { f?.let { Radio.setPagerFreq(it) }; Radio.startPager() }
            Function.APRS -> { f?.let { Radio.setAprsFreq(it) }; Radio.startAprs() }
            Function.SONDE -> { f?.let { Radio.setSondeFreq(it) }; Radio.startSonde() }
            Function.VDL2 -> { f?.let { Radio.setVdl2Freq(it) }; Radio.startVdl2() }
            Function.TETRA -> { f?.let { Radio.setTetraFreq(it) }; Radio.startTetra() }
            Function.TETRAPOL -> { f?.let { Radio.setTetrapolFreq(it) }; Radio.startTetrapol() }
            Function.P25 -> { f?.let { Radio.setP25Freq(it) }; Radio.startP25() }
            Function.MPT1327 -> { f?.let { Radio.setMpt1327Freq(it) }; Radio.startMpt1327() }
            Function.DIGIVOICE -> { f?.let { Radio.setVoiceFreq(it) }; Radio.startDigitalVoice() }
            Function.AIS -> Radio.startAis()
            Function.ACARS -> Radio.startAcars()
            Function.FT8 -> { f?.let { Radio.setFt8(it, Radio.ft8Mode.value) }; Radio.startFt8() }
            Function.SSTV -> { f?.let { Radio.setSstv(it, Radio.sstvDemod.value) }; Radio.startSstv() }
            Function.FAX -> { f?.let { Radio.setFax(it) }; Radio.startFax() }
            Function.RTTY -> Radio.startRtty()
            else -> fail("${o.fn.name.lowercase()} gibt es in der Kommandozeile noch nicht")
        }
    }

    private fun status() {
        Radio.pollInputLevel()
        val l = Radio.inputLevel.value
        val loaded = Engine.loaded
        val parts = mutableListOf(
            "status", Radio.function.value.name.lowercase(),
            when (val d = Radio.device.value) { is DeviceState.Connected -> "stick=ok"; else -> "stick=" + d::class.simpleName },
        )
        if (loaded) parts += "center=%.4fM rate=%d".format(Locale.ROOT, Engine.centerFrequency() / 1e6, Engine.sampleRate())
        l?.let { parts += "level=%.1fdBFS clip=%.2f%%".format(Locale.ROOT, it[1], it[0] * 100) }
        val st = Radio.settings.value
        when {
            st.gain != Engine.GAIN_AUTO -> parts += "gain=%.1fdB(fest)".format(Locale.ROOT, st.gain / 10f)
            Radio.gainStick.value -> parts += "gain=stick-agc"
            else -> Radio.autoGainDb.value?.let { parts += "gain=%.1fdB".format(Locale.ROOT, it) }
        }
        Radio.snr.value?.let { parts += "snr=%.1fdB".format(Locale.ROOT, it) }
        if (loaded) parts += "overruns=${Engine.overruns()}"
        if (Radio.function.value == Function.RADIO) Radio.rds.value.let { parts += "rds_blocks=${it.blocks} rds_good=${it.goodBlocks}" }
        if (Radio.function.value == Function.MPT1327) Radio.mpt1327.stats.value.let {
            parts += "mpt1327_locked=${it.locked} channel=${it.channel.name.lowercase()} sys=${it.sys ?: "-"} good=${it.good} bad=${it.bad}"
        }
        System.err.println(parts.joinToString(" "))
    }

    /** Prints what is new in the function's result lists (a changed entry counts as new). */
    private class Output(val json: Boolean) {
        private val seen = HashMap<String, HashSet<String>>()
        private var lastRds = ""
        private var lastDab = ""

        /** Marks what the lists already hold as seen, without printing it. */
        fun baseline(fn: Function) {
            for ((name, flow, key) in sources(fn)) {
                val set = seen.getOrPut(name) { HashSet() }
                for (item in flow.value) if (item != null) set.add(key(item))
            }
        }

        fun poll(fn: Function) {
            for ((name, flow, key) in sources(fn)) {
                val set = seen.getOrPut(name) { HashSet() }
                for (item in flow.value) {
                    if (item == null) continue
                    val k = key(item)
                    if (set.add(k)) emit(name, item)
                }
            }
            if (fn == Function.RADIO) {
                // only what a listener sees changes (station, name, text, sync), not the block counters
                val r = Radio.rds.value
                val s = "${r.synced}|${r.pi}|${r.ps}|${r.rt}|${r.pty}"
                if (s != lastRds) { lastRds = s; emit("rds", mapOf("synced" to r.synced, "pi" to (if (r.pi >= 0) "%04X".format(r.pi) else null), "ps" to r.ps, "rt" to r.rt, "pty" to r.pty, "quality" to r.quality)) }
            }
            if (fn == Function.DAB) {
                val d = Radio.dab.value
                val s = "${d.ensemble}|${d.current?.label}|${d.status}|${d.stations.size}|${d.scanning}"
                if (s != lastDab) { lastDab = s; emit("dab", mapOf("ensemble" to d.ensemble, "current" to d.current?.label, "status" to d.status, "stations" to d.stations.size, "scanning" to d.scanning)) }
            }
        }

        private fun emit(name: String, item: Any) {
            val t = System.currentTimeMillis()
            if (json) println("{\"t\":$t,\"type\":\"$name\",\"data\":${Json.of(item)}}")
            else println("%tT %s %s".format(t, name, item))
            System.out.flush()
        }

        private data class Src(val name: String, val flow: StateFlow<List<Any?>>, val key: (Any) -> String)

        @Suppress("UNCHECKED_CAST")
        private fun src(name: String, f: StateFlow<List<*>>, key: (Any) -> String = { it.toString() }) = Src(name, f as StateFlow<List<Any?>>, key)

        private fun sources(fn: Function): List<Src> = when (fn) {
            Function.ISM -> listOf(src("ism", Radio.rtl433.devices))
            // an aircraft changes every second: print each one once, the status line counts them
            Function.ADSB -> listOf(src("aircraft", Radio.adsb.aircraft) { (it as app.pocketspectra.sdr.Aircraft).hex })
            Function.PAGER -> listOf(src("pager", Radio.pager.messages))
            Function.APRS -> listOf(src("aprs", Radio.aprs.frames))
            Function.SONDE -> listOf(src("sonde", Radio.sonde.sondes))
            Function.VDL2 -> listOf(src("vdl2", Radio.vdl2.messages))
            Function.ACARS -> listOf(src("acars", Radio.acars.messages))
            Function.AIS -> listOf(src("ais", Radio.ais.ships))
            Function.TETRA -> listOf(src("tetra", Radio.tetra.seen))
            Function.TETRAPOL -> listOf(src("tetrapol", Radio.tetrapol.seen))
            Function.P25 -> listOf(src("p25", Radio.p25.seen))
            Function.DIGIVOICE -> listOf(src("call", Radio.voice.calls))
            Function.FT8 -> listOf(src("ft8", Radio.ft8.messages))
            Function.SSTV -> listOf(src("image", Radio.sstv.images))
            Function.FAX -> listOf(src("image", Radio.fax.images))
            else -> emptyList()
        }
    }

    /** Small reflective JSON writer for the app's data classes (no annotations needed). */
    object Json {
        fun of(v: Any?, depth: Int = 0): String = when {
            v == null -> "null"
            v is String -> str(v)
            v is Boolean -> v.toString()
            v is Float -> if (v.isFinite()) v.toString() else "null"
            v is Double -> if (v.isFinite()) v.toString() else "null"
            v is Number -> v.toString()
            v is Char -> str(v.toString())
            v is Enum<*> -> str(v.name)
            v is File -> str(v.absolutePath)
            depth > 4 -> str(v.toString())
            v is Map<*, *> -> v.entries.joinToString(",", "{", "}") { str(it.key.toString()) + ":" + of(it.value, depth + 1) }
            v is ByteArray || v is ShortArray || v is FloatArray -> "null"
            v is IntArray -> v.joinToString(",", "[", "]")
            v is DoubleArray -> v.joinToString(",", "[", "]") { of(it) }
            v is Iterable<*> -> v.joinToString(",", "[", "]") { of(it, depth + 1) }
            v is Array<*> -> v.joinToString(",", "[", "]") { of(it, depth + 1) }
            v.javaClass.name.startsWith("app.pocketspectra") -> obj(v, depth)
            else -> str(v.toString())
        }

        private fun obj(v: Any, depth: Int): String {
            val fields = generateSequence(v.javaClass as Class<*>?) { it.superclass }.takeWhile { it != Any::class.java }
                .flatMap { it.declaredFields.asSequence() }
                .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic && !it.name.startsWith("_") && !it.name.contains('$') }
            return fields.mapNotNull { f ->
                runCatching { f.isAccessible = true; str(f.name) + ":" + of(f.get(v), depth + 1) }.getOrNull()
            }.joinToString(",", "{", "}")
        }

        fun str(s: String): String {
            val b = StringBuilder("\"")
            for (c in s) when {
                c == '"' -> b.append("\\\"")
                c == '\\' -> b.append("\\\\")
                c == '\n' -> b.append("\\n")
                c == '\r' -> b.append("\\r")
                c == '\t' -> b.append("\\t")
                c < ' ' -> b.append("\\u%04x".format(c.code))
                else -> b.append(c)
            }
            return b.append('"').toString()
        }
    }
}
