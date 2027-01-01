// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.Demod
import app.pocketspectra.i18n.tr
import app.pocketspectra.sat.SATELLITES
import app.pocketspectra.sat.SatDecoder
import app.pocketspectra.sat.SatInfo
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The programs of the auto recorder as a text file (JSON) that is meant to be written by hand:
 * names instead of numbers, frequencies in MHz, one line per step, and the allowed values in the
 * file itself ("help", ignored when read). The rules are in docs/AUTORECORDER-DATEI.md.
 */
object AutoRecorderFile {
    const val FORMAT = "pocketspectra-autorecorder"
    const val FILE_NAME = "pocketspectra-autorecorder.json"
    /** More than this is no program file: the picker allows any file. */
    const val MAX_BYTES = 1 shl 20
    private const val MAX_ENTRIES = 200

    /** What a file holds: the programs that can be taken over and what is wrong with the others. */
    class Result(val plans: List<RecPlan>, val errors: List<String>)

    private class Bad(message: String) : Exception(message)

    // ------------------------------------------------------------------ writing

    /** Two programs to start from, for a file without programs of its own. */
    fun examples(): List<RecPlan> = listOf(
        RecPlan(
            0, "ISS SSTV", listOf(RecStep(Function.SSTV, 145_800_000, sat = ISS, mode = SatDecoder.SSTV.name)),
            start = RecStart.PASS, sat = ISS, minElevation = 10, repeat = true,
        ),
        RecPlan(
            0, "Abendrunde",
            listOf(
                RecStep(Function.ADSB, minutes = 15), RecStep(Function.DIGIVOICE, 438_412_500, minutes = 20, mode = VoiceChoice.AUTO.name),
                RecStep(Function.RADIO, 145_500_000, Demod.NFM, 10),
            ),
            rounds = 2, start = RecStart.TIME, at = clockAt(19, 30, System.currentTimeMillis()), repeat = true,
        ),
    )

    fun write(plans: List<RecPlan>): String = buildString {
        append("{\n  \"format\": ${q(FORMAT)},\n  \"version\": 1,\n  \"help\": {\n")
        append(help().joinToString(",\n") { (k, v) -> "    ${q(k)}: ${q(v)}" })
        append("\n  },\n  \"programs\": [\n")
        append(plans.joinToString(",\n") { program(it) })
        append("\n  ]\n}\n")
    }

    private fun help() = listOf(
        "start" to "manual | time (time HH:MM, date YYYY-MM-DD) | pass (satellite, minElevation 0-90)",
        "repeat" to "true: every day / every pass",
        "planned" to "true: starts by itself",
        "rounds" to "1 ..., 0 = endless",
        "minutes" to "1-1440 per step (pass: the step of the satellite lasts the whole pass)",
        "function" to AutoRecorder.STEP_FUNCTIONS.filter { it != Function.WXSAT }.joinToString(" ") { it.name },
        "mhz" to "for " + AutoRecorder.STEP_FUNCTIONS.filter { AutoRecorder.tunable(it) }.joinToString(" ") { it.name },
        "modulation" to "RADIO: " + Demod.entries.joinToString(" ") { it.name } + "; SSTV: " + SSTV_DEMODS.joinToString(" ") { it.name },
        "mode" to "DIGIVOICE: " + VoiceChoice.entries.joinToString(" ") { it.name } + "; FT8: " + Ft8Mode.entries.joinToString(" ") { it.name },
        "satellite" to "step without function: name or catalogue number, e.g. ISS; decoder " + SatDecoder.entries.joinToString(" ") { it.name },
    )

    private fun program(p: RecPlan): String {
        val head = mutableListOf("\"name\": ${q(p.name)}", "\"start\": ${q(START.entries.first { it.value == p.start }.key)}")
        when (p.start) {
            RecStart.NOW -> {}
            RecStart.TIME -> {
                val d = Date(if (p.armed && p.nextAt > 0) p.nextAt else p.at)
                head += "\"time\": ${q(SimpleDateFormat("HH:mm", Locale.US).format(d))}"
                if (!p.repeat) head += "\"date\": ${q(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d))}"
            }
            RecStart.PASS -> {
                p.sat?.let { head += "\"satellite\": ${satellite(it)}" }
                head += "\"minElevation\": ${p.minElevation}"
            }
        }
        if (p.start != RecStart.NOW) { head += "\"repeat\": ${p.repeat}"; head += "\"planned\": ${p.armed}" }
        head += "\"rounds\": ${p.rounds}"
        return "    {\n" + head.joinToString("") { "      $it,\n" } +
            "      \"steps\": [\n" + p.steps.joinToString(",\n") { "        " + step(it) } + "\n      ]\n    }"
    }

    private fun step(s: RecStep): String {
        val f = mutableListOf<String>()
        if (s.sat != null) f += "\"satellite\": ${satellite(s.sat)}" else f += "\"function\": ${q(s.fn.name)}"
        s.freq?.let { f += "\"mhz\": ${mhz(it)}" }
        if (s.sat != null) SatDecoder.byName(s.mode)?.let { f += "\"decoder\": ${q(it.name)}" }
        else {
            s.demod?.let { f += "\"modulation\": ${q(it.name)}" }
            s.mode?.let { f += "\"mode\": ${q(it)}" }
        }
        f += "\"minutes\": ${s.minutes}"
        return "{ " + f.joinToString(", ") + " }"
    }

    /** The name when it is one satellite's alone (some in the catalogue share one), else the number. */
    private fun satellite(catalog: Int): String =
        SATELLITES.firstOrNull { it.catalog == catalog }?.name?.takeIf { n -> SATELLITES.count { it.name.equals(n, true) } == 1 }?.let(::q) ?: catalog.toString()

    /** Whole hertz as MHz, without an exponent or trailing zeros. */
    private fun mhz(hz: Long): String = java.math.BigDecimal.valueOf(hz, 6).stripTrailingZeros().toPlainString()

    private fun q(s: String): String = JSONObject.quote(s)

    // ------------------------------------------------------------------ reading

    /** Reads a file; programs with a mistake are left out and named in the errors. */
    fun read(text: String, now: Long = System.currentTimeMillis()): Result {
        val list = runCatching {
            val o = JSONObject(text.removePrefix("\uFEFF"))
            if (o.optString("format") != FORMAT) null else o.getJSONArray("programs")
        }.getOrNull() ?: return Result(emptyList(), listOf(tr("Das ist keine Programm-Datei des Auto-Recorders, oder ein Komma oder eine Klammer stimmt nicht.")))
        val plans = mutableListOf<RecPlan>()
        val errors = mutableListOf<String>()
        for (i in 0 until minOf(list.length(), MAX_ENTRIES)) {
            val o = list.opt(i) as? JSONObject
            val name = o?.optString("name").orEmpty().trim()
            try {
                plans += plan(o ?: throw Bad(wrong("programs", list.opt(i))), name, now)
            } catch (e: Bad) {
                errors += tr("Programm {0}: {1}", name.ifEmpty { (i + 1).toString() }, e.message.orEmpty())
            }
        }
        return Result(plans, errors)
    }

    private fun plan(o: JSONObject, name: String, now: Long): RecPlan {
        if (name.isEmpty()) throw Bad(missing("name"))
        o.known(PROGRAM_KEYS)
        val start = o.text("start")?.let { s -> START[s.lowercase(Locale.ROOT)] ?: throw Bad(wrong("start", s)) } ?: RecStart.NOW
        val repeat = o.flag("repeat")
        val sat = if (start == RecStart.PASS) satellite(o.text("satellite") ?: throw Bad(missing("satellite"))) else null
        val raw = o.opt("steps").let { if (it == null && sat != null) JSONArray() else it as? JSONArray ?: throw Bad(missing("steps")) }
        if (raw.length() > MAX_ENTRIES) throw Bad(wrong("steps", raw.length()))
        var steps = (0 until raw.length()).map { i ->
            try {
                step(raw.opt(i) as? JSONObject ?: throw Bad(wrong("steps", raw.opt(i))), sat)
            } catch (e: Bad) {
                throw Bad(tr("Schritt {0}: {1}", i + 1, e.message.orEmpty()))
            }
        }
        // a program for a pass receives its satellite, as in the dialog
        if (sat != null && steps.none { it.sat == sat.catalog }) steps = listOf(RecStep(Function.WXSAT, sat = sat.catalog)) + steps
        if (steps.isEmpty()) throw Bad(missing("steps"))
        return RecPlan(
            0, name.take(100), steps, o.whole("rounds", 0..10_000) ?: 1, start,
            at = if (start == RecStart.TIME) time(o, now) else 0,
            sat = sat?.catalog, minElevation = o.whole("minElevation", 0..90) ?: 20,
            repeat = repeat && start != RecStart.NOW, armed = o.flag("planned") && start != RecStart.NOW,
        )
    }

    private fun step(o: JSONObject, passSat: SatInfo?): RecStep {
        o.known(STEP_KEYS)
        val hz = o.text("mhz")?.let { t ->
            val v = t.replace(',', '.').toBigDecimalOrNull()?.movePointRight(6)?.toDouble()?.let(Math::round)
            v?.takeIf { it in MIN_FREQ_HZ..MAX_FREQ_HZ } ?: throw Bad(wrong("mhz", t))
        }
        o.text("satellite")?.let { n ->
            val sat = satellite(n)
            val dec = o.text("decoder")?.let { d -> SatDecoder.entries.firstOrNull { it.name.equals(d, true) || it.label.equals(d, true) } ?: throw Bad(wrong("decoder", d)) }
            val freq = hz ?: dec?.let { d -> sat.links.firstOrNull { it.decoder == d }?.freqHz }
            if (freq != null && sat.links.none { it.freqHz == freq }) throw Bad(wrong("mhz", mhz(freq)))
            val min = o.whole("minutes", 1..1440) ?: if (passSat?.catalog == sat.catalog) 15 else throw Bad(missing("minutes"))
            return RecStep(dec?.let { Radio.satFunction(it) } ?: Function.WXSAT, freq, minutes = min, sat = sat.catalog, mode = dec?.name)
        }
        val f = o.text("function") ?: throw Bad(missing("function"))
        val fn = AutoRecorder.STEP_FUNCTIONS.firstOrNull { it != Function.WXSAT && (it.name.equals(f, true) || AutoRecorder.label(it).equals(f, true)) } ?: throw Bad(wrong("function", f))
        val tunable = AutoRecorder.tunable(fn)
        if (tunable && hz == null) throw Bad(missing("mhz"))
        val modulation = o.text("modulation")
        val demods = when (fn) { Function.RADIO -> Demod.entries; Function.SSTV -> SSTV_DEMODS; else -> emptyList() }
        val demod = if (demods.isEmpty() || modulation == null) null
        else demods.firstOrNull { it.name.equals(modulation, true) || it.label.equals(modulation, true) || (it == Demod.NFM && modulation.equals("FM", true)) } ?: throw Bad(wrong("modulation", modulation))
        if (fn == Function.RADIO && demod == null) throw Bad(missing("modulation"))
        val m = o.text("mode")
        val mode = when {
            m == null -> null
            fn == Function.DIGIVOICE ->
                (VoiceChoice.entries.firstOrNull { it.name.equals(m, true) || it.label.equals(m, true) }?.name ?: VoiceMode.entries.firstOrNull { it.name.equals(m, true) }?.name) ?: throw Bad(wrong("mode", m))
            fn == Function.FT8 -> Ft8Mode.entries.firstOrNull { it.name.equals(m, true) }?.name ?: throw Bad(wrong("mode", m))
            else -> null
        }
        return RecStep(fn, if (tunable) hz else null, demod, o.whole("minutes", 1..1440) ?: throw Bad(missing("minutes")), mode = mode)
    }

    private fun satellite(n: String): SatInfo =
        SATELLITES.firstOrNull { it.catalog.toString() == n.trim() || it.name.equals(n.trim(), true) } ?: throw Bad(wrong("satellite", n))

    private fun time(o: JSONObject, now: Long): Long {
        val t = o.text("time") ?: throw Bad(missing("time"))
        val m = Regex("([01]?\\d|2[0-3]):([0-5]\\d)").matchEntire(t.trim()) ?: throw Bad(wrong("time", t))
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        val d = o.text("date") ?: return clockAt(h, min, now)
        val day = Regex("(20\\d\\d)-(\\d\\d)-(\\d\\d)").matchEntire(d.trim()) ?: throw Bad(wrong("date", d))
        val (y, mo, dd) = day.destructured
        return runCatching {
            Calendar.getInstance().apply { clear(); isLenient = false; set(y.toInt(), mo.toInt() - 1, dd.toInt(), h, min) }.timeInMillis
        }.getOrNull() ?: throw Bad(wrong("date", d))
    }

    /** The next time after [now] the clock shows [hour]:[minute]. */
    private fun clockAt(hour: Int, minute: Int, now: Long): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        if (timeInMillis <= now) add(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis

    /** A value as text, whether written with quotes or without; null when missing or empty. */
    private fun JSONObject.text(key: String): String? = when (val v = opt(key)) {
        null, JSONObject.NULL -> null
        is String, is Number, is Boolean -> v.toString().trim().ifEmpty { null }
        else -> throw Bad(wrong(key, v))
    }

    private fun JSONObject.whole(key: String, range: IntRange): Int? =
        text(key)?.let { t -> t.toBigDecimalOrNull()?.let { runCatching { it.intValueExact() }.getOrNull() }?.takeIf { it in range } ?: throw Bad(wrong(key, t)) }

    private fun JSONObject.flag(key: String): Boolean = when (val t = text(key)?.lowercase(Locale.ROOT)) {
        null, "false" -> false
        "true" -> true
        else -> throw Bad(wrong(key, t))
    }

    /** A misspelt name would otherwise be passed over in silence; one that begins with _ is a remark. */
    private fun JSONObject.known(names: Set<String>) {
        keys().asSequence().firstOrNull { it !in names && !it.startsWith("_") }?.let { throw Bad(tr("„{0}“ gibt es nicht", it.take(40))) }
    }

    private fun missing(key: String) = tr("„{0}“ fehlt", key)
    private fun wrong(key: String, value: Any?) = tr("„{0}“ stimmt nicht: {1}", key, value.toString().take(40))

    private const val ISS = 25544
    private val PROGRAM_KEYS = setOf("name", "start", "time", "date", "satellite", "minElevation", "repeat", "planned", "rounds", "steps")
    private val STEP_KEYS = setOf("function", "mhz", "modulation", "mode", "satellite", "decoder", "minutes")
    private val SSTV_DEMODS = listOf(Demod.NFM, Demod.USB, Demod.LSB)
    private val START = linkedMapOf("manual" to RecStart.NOW, "time" to RecStart.TIME, "pass" to RecStart.PASS)
}
