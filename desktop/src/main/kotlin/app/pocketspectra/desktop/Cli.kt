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
        Function.RADIO, Function.DAB, Function.ISM, Function.ADSB, Function.PAGER, Function.APRS, Function.SATTLM, Function.SONDE,
        Function.VDL2, Function.TETRA, Function.TETRAPOL, Function.P25, Function.DIGIVOICE, Function.AIS,
        Function.ACARS, Function.FT8, Function.SSTV, Function.FAX, Function.RTTY, Function.PSK, Function.OLIVIA, Function.MFSK, Function.DOMINO, Function.MT63, Function.NAVTEX, Function.HDLC4800, Function.WMBUS, Function.IRIDIUM, Function.LORA, Function.TV, Function.DVBS, Function.DVBT, Function.DVBT2,
        Function.MPT1327,
    )

    /** What "functions" prints: the functions run takes, not every one the app has. */
    internal fun runnable(): List<Function> = Function.entries.filter { it in LIVE }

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
            "functions" -> { runnable().forEach { println(it.name.lowercase()) }; exitProcess(0) }
            "run" -> {}
            "autorec" -> { autorec(args.drop(1)); return }
            else -> fail("Unbekannter Befehl: ${args[0]}")
        }
        val o = parse(args.drop(1))
        val c = check(o)
        System.setProperty("java.awt.headless", "true")
        if ("shared-settings" !in o.flags) useCliProfile()
        useOwnCache()
        val ctx = androidx.compose.ui.platform.DesktopContext.app
        PocketSpectraApp.start(ctx)
        val restoreSource = Radio.source.value
        val restoreGain = Radio.settings.value.let { it.gain to it.gainMode }
        val code = untilSignal(body = { done -> run(o, c, done) }, restore = {
            Radio.stop()
            // --gain and --gain-control hold for this run only
            if ("gain" in o.map || "gain-control" in o.map) Radio.updateSettings { it.copy(gain = restoreGain.first, gainMode = restoreGain.second) }
            // --server holds for this run only: the stored connection stays as it was
            if ("server" in o.map) Radio.setSource(restoreSource.network, restoreSource.host, restoreSource.port)
        })
        Thread.sleep(300)
        exitProcess(code)
    }

    private fun fail(msg: String): Nothing = throw CliError(msg)

    /**
     * Runs [body] with the flag that Ctrl+C or SIGTERM sets, then [restore]. The JVM ends as soon
     * as its shutdown hooks return, whatever the main thread still does: the hook therefore waits
     * until [restore] has put the stored settings back (it used to sleep 300 ms and hope).
     */
    internal fun <T> untilSignal(
        addHook: (Thread) -> Unit = Runtime.getRuntime()::addShutdownHook,
        body: (java.util.concurrent.atomic.AtomicBoolean) -> T,
        restore: () -> Unit,
    ): T {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val restored = java.util.concurrent.CountDownLatch(1)
        addHook(Thread {
            done.set(true)
            // a main thread that hangs in the stick does not hold the shutdown for ever
            if (!restored.await(5, java.util.concurrent.TimeUnit.SECONDS)) runCatching { Radio.stop() }
        })
        try { return body(done) } finally {
            try { restore() } finally { restored.countDown() }
        }
    }

    /**
     * Why a run from the stick ends with an error, or null. [started]: reception ran at some time;
     * [ended]: --secs is over. A connection the radio gave up (also to a --server) ends the run;
     * a run whose time is over without reception ever starting (no stick, server not reached in
     * time) is an error too, not a quiet exit 0.
     */
    internal fun failure(dev: DeviceState, started: Boolean, idle: Boolean, elapsedMs: Long, ended: Boolean): String? = when {
        dev is DeviceState.Error && dev.message.isNotBlank() && idle && elapsedMs > 15_000 -> dev.message
        ended && !started -> when (dev) {
            is DeviceState.Error -> dev.message.ifBlank { "Empfang nicht gestartet" }
            DeviceState.NoDevice -> "Kein Stick gefunden"
            else -> "Empfang nicht gestartet"
        }
        else -> null
    }

    /** "host", "host:1235", "[::1]:1235" → host and port (1234 when none is given). */
    internal fun parseServer(s: String): Pair<String, Int> {
        val host = if (s.startsWith("[")) s.substringBefore("]") + "]" else s.substringBefore(':')
        val port = (if (s.startsWith("[")) s.substringAfter("]").removePrefix(":") else s.substringAfter(':', "")).toIntOrNull() ?: 1234
        return host to port
    }

    internal class Autorec(val steps: List<app.pocketspectra.sdr.RecStep>, val server: Pair<String, Int>?, val name: String)

    /** The arguments of autorec, checked like those of run: an unknown option or a second word is an error. */
    internal fun parseAutorec(a: List<String>): Autorec {
        var spec: String? = null
        var server: Pair<String, Int>? = null
        var name = "CLI"
        var i = 0
        while (i < a.size) {
            when {
                a[i] == "--server" -> server = parseServer(a.getOrNull(++i) ?: fail("Wert fehlt für --server"))
                a[i] == "--name" -> name = a.getOrNull(++i) ?: fail("Wert fehlt für --name")
                a[i].startsWith("--") -> fail("Unbekannte Option: ${a[i]}")
                spec != null -> fail("Unerwartet: ${a[i]}")
                else -> spec = a[i]
            }
            i++
        }
        return Autorec(parseSteps(spec ?: fail("Schritte fehlen")), server, name)
    }

    /**
     * An own cache folder for this run, removed at its end: the decoders' pipes and work files have
     * fixed names there, and a run next to the open window (or a second run) took them over.
     */
    private fun useOwnCache() {
        val base = File(System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() } ?: (System.getProperty("user.home") + "/.cache"), "pocketspectra")
        val own = ownCache(android.content.Context.privateDir(base), ProcessHandle.current().pid()) { ProcessHandle.of(it).isPresent }
        Runtime.getRuntime().addShutdownHook(Thread { own.deleteRecursively() })
        System.setProperty("pocketspectra.cache", own.absolutePath)
    }

    /** cli-<pid> under [base]; the folders of runs that no longer live (killed) are removed. */
    internal fun ownCache(base: File, pid: Long, alive: (Long) -> Boolean): File {
        base.listFiles { f -> f.isDirectory && f.name.startsWith("cli-") }?.forEach { d ->
            val p = d.name.removePrefix("cli-").toLongOrNull()
            if (p != null && p != pid && !alive(p)) d.deleteRecursively()
        }
        return File(base, "cli-$pid").apply { mkdirs() }
    }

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
        val p = parseAutorec(a)
        val steps = p.steps
        val server = p.server
        val name = p.name
        System.setProperty("java.awt.headless", "true")
        useCliProfile()
        useOwnCache()
        PocketSpectraApp.start(androidx.compose.ui.platform.DesktopContext.app)
        app.pocketspectra.sdr.AutoRecorder.load()
        val restoreSource = Radio.source.value
        server?.let { (host, port) -> Radio.setSource(true, host, port) }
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
        val cli = File(android.content.Context.privateDir(base), "cli")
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
        val server = o.map["server"]?.let { parseServer(it) }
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

    private fun run(o: Opts, c: Checked, done: java.util.concurrent.atomic.AtomicBoolean): Int {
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

        val t0 = System.currentTimeMillis()
        var lastStatus = t0
        var sawPlayback = false
        var halfway = false
        var dabPlayed = false
        var started = false
        while (!done.get()) {
            Thread.sleep(200)
            out.poll(o.fn)
            val now = System.currentTimeMillis()
            val dev = Radio.device.value
            val idle = Radio.function.value == Function.IDLE
            if (!idle) started = true
            val ended = secs != null && now - t0 >= secs * 1000
            if (file == null) failure(dev, started, idle, now - t0, ended)?.let {
                System.err.println("Fehler: $it")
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
            if (ended) break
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
            Function.SATTLM -> { f?.let { Radio.setSatTlm(Radio.satTlmSettings.value.copy(freq = it)) }; Radio.startSatTlm() }
            Function.SONDE -> { f?.let { Radio.setSondeFreq(it) }; Radio.startSonde() }
            Function.VDL2 -> { f?.let { Radio.setVdl2Freq(it) }; Radio.startVdl2() }
            Function.TETRA -> { f?.let { Radio.setTetraFreq(it) }; Radio.startTetra() }
            Function.TETRAPOL -> { f?.let { Radio.setTetrapolFreq(it) }; Radio.startTetrapol() }
            Function.P25 -> { f?.let { Radio.setP25Freq(it) }; Radio.startP25() }
            Function.MPT1327 -> { f?.let { Radio.setMpt1327Freq(it) }; Radio.startMpt1327() }
            Function.HDLC4800 -> { f?.let { Radio.setHdlc4800Freq(it) }; Radio.startHdlc4800() }
            Function.DIGIVOICE -> { f?.let { Radio.setVoiceFreq(it) }; Radio.startDigitalVoice() }
            Function.AIS -> Radio.startAis()
            Function.WMBUS -> Radio.startWmbus()
            Function.IRIDIUM -> Radio.startIridium()
            Function.LORA -> Radio.startLora()
            Function.TV -> { f?.let { Radio.setTv(Radio.tvSettings.value.copy(freq = it)) }; Radio.startTv() }
            Function.DVBT -> { f?.let { Radio.setDvbt(Radio.dvbtSettings.value.copy(freq = it)) }; Radio.startDvbt() }
            Function.DVBT2 -> { f?.let { Radio.setDvbt2(Radio.dvbt2Settings.value.copy(freq = it)) }; Radio.startDvbt2() }
            // a frequency the stick reaches itself is meant without a converter
            Function.DVBS -> { f?.let { Radio.setDvbs(Radio.dvbsSettings.value.let { s -> if (it <= Radio.dvbsMaxIf) s.copy(freq = it, loHz = 0) else s.copy(freq = it) }) }; Radio.startDvbs() }
            Function.ACARS -> Radio.startAcars()
            Function.FT8 -> { f?.let { Radio.setFt8(it, Radio.ft8Mode.value) }; Radio.startFt8() }
            Function.SSTV -> { f?.let { Radio.setSstv(it, Radio.sstvDemod.value) }; Radio.startSstv() }
            Function.FAX -> { f?.let { Radio.setFax(it) }; Radio.startFax() }
            Function.RTTY -> Radio.startRtty()
            Function.PSK -> { f?.let { Radio.setPsk(Radio.pskSettings.value.copy(freq = it)) }; Radio.startPsk() }
            Function.OLIVIA -> { f?.let { Radio.setOlivia(Radio.oliviaSettings.value.copy(freq = it)) }; Radio.startOlivia() }
            Function.MFSK -> { f?.let { Radio.setMfsk(Radio.mfskSettings.value.copy(freq = it)) }; Radio.startMfsk() }
            Function.DOMINO -> { f?.let { Radio.setDomino(Radio.dominoSettings.value.copy(freq = it)) }; Radio.startDomino() }
            Function.MT63 -> { f?.let { Radio.setMt63(Radio.mt63Settings.value.copy(freq = it)) }; Radio.startMt63() }
            Function.NAVTEX -> { f?.let { Radio.setNavtex(it) }; Radio.startNavtex() }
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
        // counts only: the recogniser hands out no meter identity
        if (Radio.function.value == Function.WMBUS) Radio.wmbus.stats.value.let {
            parts += "wmbus_recognised=${it.recognised} synced=${it.synced} good=${it.good} t1=${it.modeT} c1=${it.modeC} per_s=${"%.2f".format(Locale.ROOT, it.perSecond)}"
        }
        if (Radio.function.value == Function.TV) Radio.tv.stats.value.let {
            parts += "tv_lines=${it.lines} picture=${it.picture} colour=${it.colour} snr_db=${"%.1f".format(Locale.ROOT, it.snrDb)} pictures=${it.pictures} sound_hz=${it.soundHz}"
        }
        if (Radio.function.value == Function.DVBT) {
            Radio.dvbt.stats.value.let {
                parts += "dvb_stage=${it.stage} mode=${it.mode.replace(' ', '_')} fft=${it.fft} guard=1/${it.guard} snr_db=${"%.1f".format(Locale.ROOT, it.snrDb)} packets=${it.packets} bad=${it.bad} dropped=${it.dropped}"
            }
            Radio.ts.info.value.let { parts += "service=\"${it.current?.name ?: "-"}\" video=${it.video} ${it.width}x${it.height} audio=${it.audio} gaps=${it.gaps}" }
        }
        if (Radio.function.value == Function.DVBT2) {
            Radio.dvbt2.stats.value.let {
                parts += "dvb_stage=${it.stage} mode=${it.mode.replace(' ', '_')} fft=${it.fft} guard=${it.guard} plp=${it.plp} plps=${it.plps.size} snr_db=${"%.1f".format(Locale.ROOT, it.snrDb)} blocks=${it.blocks} bad=${it.bad} dropped=${it.dropped}"
            }
            Radio.ts.info.value.let { parts += "service=\"${it.current?.name ?: "-"}\" video=${it.video} ${it.width}x${it.height} audio=${it.audio} gaps=${it.gaps}" }
        }
        if (Radio.function.value == Function.DVBS) {
            Radio.dvbs.stats.value.let {
                parts += "dvb=${it.phase.name.lowercase()} standard=${it.standard} mode=${it.mode.replace(' ', '_')} symbol_rate=${it.symbolRate} mer_db=${"%.1f".format(Locale.ROOT, it.merDb)} margin_db=${"%.1f".format(Locale.ROOT, it.marginDb)} frames=${it.frames} bad=${it.badFrames} dropped=${it.dropped}"
            }
            Radio.ts.info.value.let { parts += "service=\"${it.current?.name ?: "-"}\" video=${it.video} ${it.width}x${it.height} audio=${it.audio} gaps=${it.gaps}" }
        }
        if (Radio.function.value == Function.LORA) Radio.lora.stats.value.let {
            parts += "lora_starts=${it.starts} headers=${it.headers} good=${it.good} bad=${it.bad} " + it.nets.entries.joinToString(" ") { (n, c) -> "${n.name.lowercase()}=$c" }
        }
        if (Radio.function.value == Function.IRIDIUM) Radio.iridium.stats.value.let {
            parts += "iridium_recognised=${it.recognised} bursts=${it.bursts} on_grid=${it.onGrid} other=${it.other} per_s=${"%.2f".format(Locale.ROOT, it.perSecond)} channels=${it.channels}"
        }
        if (Radio.function.value == Function.MPT1327) Radio.mpt1327.stats.value.let {
            parts += "mpt1327_locked=${it.locked} channel=${it.channel.name.lowercase()} sys=${it.sys ?: "-"} good=${it.good} bad=${it.bad}"
        }
        if (Radio.function.value == Function.HDLC4800) Radio.hdlc4800.stats.value.let {
            parts += "hdlc4800_recognised=${it.recognised} sparse=${it.sparse} frames=${it.frames} per_s=${"%.1f".format(Locale.ROOT, it.perSecond)} octets=${it.minOctets}-${it.maxOctets} grid_ms=${it.gridMs ?: "-"}"
        }
        System.err.println(parts.joinToString(" "))
    }

    /** Prints what is new in the function's result lists (a changed entry counts as new). */
    private class Output(val json: Boolean) {
        private val seen = HashMap<String, News>()
        private var lastRds = ""
        private var lastDab = ""

        /** Marks what the lists already hold as seen, without printing it. */
        fun baseline(fn: Function) {
            for ((name, flow, key, once) in sources(fn)) seen.getOrPut(name) { News(forget = !once) }.baseline(flow.value.filterNotNull().map(key))
        }

        fun poll(fn: Function) {
            for ((name, flow, key, once) in sources(fn)) {
                val items = flow.value.filterNotNull()
                for (i in seen.getOrPut(name) { News(forget = !once) }.fresh(items.map(key))) emit(name, items[i])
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

        /** [once]: keyed by what the entry is (an aircraft's address), printed once in the whole run. */
        private data class Src(val name: String, val flow: StateFlow<List<Any?>>, val key: (Any) -> String, val once: Boolean)

        @Suppress("UNCHECKED_CAST")
        private fun src(name: String, f: StateFlow<List<*>>, key: ((Any) -> String)? = null) = Src(name, f as StateFlow<List<Any?>>, key ?: { it.toString() }, key != null)

        private fun sources(fn: Function): List<Src> = when (fn) {
            Function.ISM -> listOf(src("ism", Radio.rtl433.devices))
            // an aircraft changes every second: print each one once, the status line counts them
            Function.ADSB -> listOf(src("aircraft", Radio.adsb.aircraft) { (it as app.pocketspectra.sdr.Aircraft).hex })
            Function.PAGER -> listOf(src("pager", Radio.pager.messages))
            Function.APRS -> listOf(src("aprs", Radio.aprs.frames))
            Function.SATTLM -> listOf(src("telemetry", Radio.satTlm.frames) { (it as app.pocketspectra.sdr.SatTlmFrame).id.toString() })
            Function.SONDE -> listOf(src("sonde", Radio.sonde.sondes))
            Function.VDL2 -> listOf(src("vdl2", Radio.vdl2.messages))
            Function.ACARS -> listOf(src("acars", Radio.acars.messages))
            Function.AIS -> listOf(src("ais", Radio.ais.ships))
            Function.TETRA -> listOf(src("tetra", Radio.tetra.seen))
            Function.TETRAPOL -> listOf(src("tetrapol", Radio.tetrapol.seen))
            Function.P25 -> listOf(src("p25", Radio.p25.seen))
            Function.DIGIVOICE -> listOf(src("call", Radio.voice.calls))
            Function.NAVTEX -> listOf(src("navtex", Radio.navtex.messages))
            Function.LORA -> listOf(src("lora", Radio.lora.packets) { (it as app.pocketspectra.sdr.MeshPacket).id.toString() }, src("device", Radio.lora.nodes) { (it as app.pocketspectra.sdr.MeshNode).key })
            Function.FT8 -> listOf(src("ft8", Radio.ft8.messages))
            Function.SSTV -> listOf(src("image", Radio.sstv.images))
            Function.FAX -> listOf(src("image", Radio.fax.images))
            Function.MFSK -> listOf(src("image", Radio.mfsk.images))
            else -> emptyList()
        }
    }

    /**
     * Tells what is new in a result list by the entries' keys (their text: a changed entry counts
     * as new). It remembers only the keys the list held at the last look, so a run of weeks whose
     * entries change all the time (ship and sonde positions) does not grow; what was there before
     * the run started stays known. Without [forget] every key is kept (keys that name a thing, not
     * its state: as many as there are things).
     */
    internal class News(private val forget: Boolean = true) {
        private val before = HashSet<String>()
        private var last: Set<String> = emptySet()
        val size: Int get() = before.size + last.size

        fun baseline(keys: List<String>) { before += keys }

        /** Indexes of the entries that are new since the last look. */
        fun fresh(keys: List<String>): List<Int> {
            val now = HashSet<String>(keys.size * 2)
            val out = ArrayList<Int>()
            keys.forEachIndexed { i, k -> if (now.add(k) && k !in before && k !in last) out += i }
            last = if (forget) now else last + now
            return out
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
