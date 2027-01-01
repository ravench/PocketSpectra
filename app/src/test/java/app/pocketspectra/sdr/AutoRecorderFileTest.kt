// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.Demod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar

/** The auto recorder's program file: written and read back the same, and mistakes of a hand-written one are named. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AutoRecorderFileTest {
    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = Calendar.getInstance().apply { clear(); set(y, m - 1, d, h, min) }.timeInMillis
    private val now = at(2027, 3, 10, 12, 0)

    private fun file(program: String) = """{"format":"pocketspectra-autorecorder","version":1,"programs":[$program]}"""
    private fun one(steps: String, head: String = "") = AutoRecorderFile.read(file("""{"name":"X"$head,"steps":[$steps]}"""), now)

    @Test fun writtenProgramsReadBackTheSame() {
        val plans = listOf(
            RecPlan(0, "Alles „drin“ \"\\ ü", listOf(
                RecStep(Function.ADSB, minutes = 10), RecStep(Function.PAGER, 466_075_000, minutes = 5),
                RecStep(Function.RADIO, 446_006_250, Demod.NFM, 3), RecStep(Function.SSTV, 14_230_000, Demod.USB, 5),
                RecStep(Function.DIGIVOICE, 438_412_500, minutes = 5, mode = "NXDN96"), RecStep(Function.FT8, 14_080_000, minutes = 5, mode = "FT4"),
                RecStep(Function.WXSAT, minutes = 15, sat = 59051), RecStep(Function.APRS, 145_825_000, minutes = 9, sat = 25544, mode = "PACKET_1200"),
            ), rounds = 0),
            RecPlan(0, "Zeit", listOf(RecStep(Function.RTTY, 147_300, minutes = 1440)), 3, RecStart.TIME, at(2027, 4, 1, 6, 5), armed = true),
            RecPlan(0, "Täglich", listOf(RecStep(Function.AIS, minutes = 1)), start = RecStart.TIME, at = at(2027, 3, 11, 6, 5), repeat = true),
            RecPlan(0, "Pass", listOf(RecStep(Function.SSTV, 145_800_000, minutes = 12, sat = 25544, mode = "SSTV")), start = RecStart.PASS, sat = 25544, minElevation = 5, repeat = true, armed = true),
        )
        val r = AutoRecorderFile.read(AutoRecorderFile.write(plans), now)
        assertEquals(emptyList<String>(), r.errors)
        assertEquals(plans, r.plans)
    }

    @Test fun everyStepFunctionCanBeWritten() {
        for (fn in AutoRecorder.STEP_FUNCTIONS - Function.WXSAT) {
            val s = RecStep(fn, if (AutoRecorder.tunable(fn)) 145_000_000 else null, if (fn == Function.RADIO) Demod.AM else null, 7)
            val r = AutoRecorderFile.read(AutoRecorderFile.write(listOf(RecPlan(0, "x", listOf(s)))), now)
            assertEquals("$fn ${r.errors}", listOf(s), r.plans.single().steps)
        }
    }

    @Test fun examplesOfTheAppAndTheDocsAreRight() {
        val own = AutoRecorderFile.read(AutoRecorderFile.write(AutoRecorderFile.examples()), now)
        assertEquals(emptyList<String>(), own.errors)
        assertEquals(2, own.plans.size)
        val docs = listOf(File("../docs"), File("docs")).first { it.isDirectory }
        val example = AutoRecorderFile.read(File(docs, "autorecorder-beispiel.json").readText(), now)
        assertEquals(emptyList<String>(), example.errors)
        assertEquals(3, example.plans.size)
        val rules = File(docs, "AUTORECORDER-DATEI.md").readText()
        val shown = AutoRecorderFile.read(rules.substringAfter("```json").substringBefore("```"), now)
        assertEquals(emptyList<String>(), shown.errors)
        assertEquals(RecStep(Function.SSTV, 145_800_000, minutes = 15, sat = 25544, mode = "SSTV"), shown.plans.single().steps.single())
        // the rules name every value the app takes
        val words = AutoRecorder.STEP_FUNCTIONS.filter { it != Function.WXSAT }.map { it.name } + Demod.entries.map { it.name } +
            VoiceChoice.entries.map { it.name } + Ft8Mode.entries.map { it.name } + app.pocketspectra.sat.SatDecoder.entries.map { it.name }
        assertEquals(emptyList<String>(), words.filter { "`$it`" !in rules })
    }

    @Test fun handWrittenValuesAreReadLeniently() {
        val s = one("""{"function":"sstv","mhz":"145,8","modulation":"FM","minutes":"10"},{"function":"digivoice","mhz":438.4125,"mode":"D-STAR","minutes":5}""", ""","_notiz":"egal"""")
        assertEquals(emptyList<String>(), s.errors)
        assertEquals(listOf(RecStep(Function.SSTV, 145_800_000, Demod.NFM, 10), RecStep(Function.DIGIVOICE, 438_412_500, minutes = 5, mode = "DSTAR")), s.plans.single().steps)
        // a pass program without steps receives its satellite
        val p = AutoRecorderFile.read(file("""{"name":"M","start":"pass","satellite":59051}"""), now)
        assertEquals(listOf(59051), p.plans.single().steps.map { it.sat })
        // a time that has passed today means tomorrow, a coming one today
        fun time(t: String) = AutoRecorderFile.read(file("""{"name":"T","start":"time","time":"$t","steps":[{"function":"AIS","minutes":5}]}"""), now).plans.single().at
        assertEquals(at(2027, 3, 11, 6, 30), time("6:30"))
        assertEquals(at(2027, 3, 10, 19, 30), time("19:30"))
    }

    @Test fun mistakesAreNamedAndTheOthersKept() {
        fun bad(steps: String, head: String, vararg words: String) {
            val r = one(steps, head)
            assertEquals(steps + head, 0, r.plans.size)
            assertTrue("${r.errors}", words.all { it in r.errors.single() })
        }
        val ok = """{"function":"AIS","minutes":5}"""
        bad("""$ok,{"function":"GIBTSNICHT","minutes":5}""", "", "X", "2", "function", "GIBTSNICHT")
        bad("""{"function":"PAGER","minutes":5}""", "", "mhz")
        bad("""{"function":"PAGER","mhz":466075000,"minutes":5}""", "", "mhz", "466075000")
        bad("""{"function":"AIS"}""", "", "minutes")
        bad("""{"function":"AIS","minutes":0}""", "", "minutes")
        bad("""{"function":"AIS","minutes":2.5}""", "", "minutes")
        bad("""{"function":"AIS","minuten":5}""", "", "minuten")
        bad("""{"function":"RADIO","mhz":100,"minutes":5}""", "", "modulation")
        bad("""{"function":"FT8","mhz":14.074,"mode":"DMR","minutes":5}""", "", "mode")
        bad("""{"satellite":"Mond","minutes":5}""", "", "satellite", "Mond")
        bad("""{"satellite":"ISS","mhz":137.1,"minutes":5}""", "", "mhz")
        bad("", "", "steps")
        bad(ok, ""","start":"abends"""", "start")
        bad(ok, ""","start":"time"""", "time")
        bad(ok, ""","start":"time","time":"25:00"""", "25:00")
        bad(ok, ""","start":"time","time":"10:00","date":"2027-02-30"""", "date")
        bad(ok, ""","start":"pass"""", "satellite")
        bad(ok, ""","planned":"vielleicht"""", "planned")
        val r = AutoRecorderFile.read(file("""{"name":"gut","steps":[$ok]},{"steps":[$ok]},7"""), now)
        assertEquals(listOf("gut"), r.plans.map { it.name })
        assertEquals(2, r.errors.size)
        for (t in listOf("", "Hallo", "[]", "{}", """{"format":"x","programs":[]}""", file(ok).dropLast(3))) {
            val x = AutoRecorderFile.read(t, now)
            assertEquals(t, 0, x.plans.size)
            assertEquals(t, 1, x.errors.size)
        }
    }
}
