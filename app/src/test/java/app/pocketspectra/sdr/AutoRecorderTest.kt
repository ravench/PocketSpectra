// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.data.Demod
import app.pocketspectra.ui.parseClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Auto recorder: programs survive storing, planned starts move on correctly, results read as
 * text and the report holds every step with its content (Pager text included, the user's wish).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AutoRecorderTest {
    private val plan = RecPlan(
        42, "Abend", listOf(
            RecStep(Function.ADSB, minutes = 10),
            RecStep(Function.PAGER, 466_075_000, minutes = 5),
            RecStep(Function.RADIO, 100_600_000, Demod.WFM, 3),
            RecStep(Function.WXSAT, minutes = 15, sat = 59051),
            RecStep(Function.DIGIVOICE, 438_412_500, minutes = 5, mode = VoiceMode.M17.name),
            RecStep(Function.FT8, 14_080_000, minutes = 5, mode = Ft8Mode.FT4.name),
            RecStep(Function.SSTV, 14_230_000, Demod.USB, 5),
        ),
        rounds = 2, start = RecStart.PASS, sat = 59051, minElevation = 30, repeat = true, armed = true, nextAt = 1_000, passEnd = 2_000,
    )

    @Test fun plansSurviveStoring() {
        val back = AutoRecorder.plansFromJson(AutoRecorder.plansToJson(listOf(plan)))
        assertEquals(listOf(plan), back)
    }

    @Test fun brokenEntriesAreSkipped() {
        val json = """[{"id":1,"name":"ok","steps":[{"fn":"ADSB","min":5},{"fn":"GIBTSNICHT","min":5}]},{"name":"ohne id"}]"""
        val back = AutoRecorder.plansFromJson(json)
        assertEquals(1, back.size)
        assertEquals(listOf(RecStep(Function.ADSB, minutes = 5)), back[0].steps)
    }

    @Test fun timedStartMovesOnByDays() {
        val day = 86_400_000L
        val p = RecPlan(1, "t", plan.steps, start = RecStart.TIME, at = 10 * day + 5_000)
        // in the future: as set
        assertEquals(10 * day + 5_000, AutoRecorder.plannedNext(p, 10 * day)!!.nextAt)
        // passed, once: cannot be planned
        assertNull(AutoRecorder.plannedNext(p, 12 * day))
        // passed, daily: the next day at the same time
        assertEquals(13 * day + 5_000, AutoRecorder.plannedNext(p.copy(repeat = true), 12 * day + 6_000)!!.nextAt)
        // by hand: never planned
        assertNull(AutoRecorder.plannedNext(p.copy(start = RecStart.NOW), 0))
    }

    /** A daily start keeps its clock time across the change to summer time and back (a day of 23 or 25 hours). */
    @Test fun dailyStartKeepsItsClockTime() {
        val zone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Zurich"))
        try {
            fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0) =
                java.util.Calendar.getInstance().apply { clear(); set(y, m - 1, d, h, min) }.timeInMillis
            val p = RecPlan(1, "t", plan.steps, start = RecStart.TIME, at = at(2026, 3, 27, 6), repeat = true)
            // 29.3.2026: the clocks go forward at 02:00
            assertEquals(at(2026, 3, 28, 6), AutoRecorder.plannedNext(p, at(2026, 3, 27, 6))!!.nextAt)
            assertEquals(at(2026, 3, 29, 6), AutoRecorder.plannedNext(p, at(2026, 3, 28, 6, 1))!!.nextAt)
            assertEquals(at(2026, 3, 30, 6), AutoRecorder.plannedNext(p, at(2026, 3, 29, 6))!!.nextAt)
            // months later, across the change back (25.10.2026)
            assertEquals(at(2026, 10, 26, 6), AutoRecorder.plannedNext(p, at(2026, 10, 25, 12))!!.nextAt)
            // a time the changing night skips (02:30) is back the day after
            val night = p.copy(at = at(2026, 3, 27, 2, 30))
            assertEquals(at(2026, 3, 30, 2, 30), AutoRecorder.plannedNext(night, at(2026, 3, 29, 12))!!.nextAt)
            // a start ahead stays as set
            assertEquals(p.at, AutoRecorder.plannedNext(p, p.at - 1)!!.nextAt)
        } finally { java.util.TimeZone.setDefault(zone) }
    }

    /** New elements move a planned pass, but never to another pass, also not when it is a little lower now. */
    @Test fun newElementsMoveThePlannedPass() {
        val tle = app.pocketspectra.sat.Tle.parseAll(java.io.File("src/main/assets/tle.txt").readText()).first { it.catalog == 25544 }
        val from = ((tle.epochJd - 2440587.5) * 86_400_000).toLong()
        val passes = app.pocketspectra.sat.findPasses(tle, app.pocketspectra.sat.Observer(47.5, 8.7), from, 48, 0.0)
        assertTrue(passes.size > 4)
        for (x in passes) {
            val p = plan.copy(start = RecStart.PASS, sat = 25544, minElevation = 90, armed = true, nextAt = x.aos - 60_000 + 45_000, passEnd = x.los + 45_000)
            val m = AutoRecorder.movedTo(p, passes)!!
            assertEquals(x.aos - 60_000, m.nextAt)
            assertEquals(x.los, m.passEnd)
            assertEquals(p, m.copy(nextAt = p.nextAt, passEnd = p.passEnd))
        }
        val gone = plan.copy(start = RecStart.PASS, sat = 25544, armed = true, nextAt = passes[0].los + 60_000, passEnd = passes[0].los + 120_000)
        assertEquals(null, AutoRecorder.movedTo(gone, passes))
    }

    /** After the computer slept through a start: a few minutes late still runs, hours late not; a pass runs until its end. */
    @Test fun lateStartAfterSleep() {
        val t = RecPlan(1, "t", plan.steps, start = RecStart.TIME, at = 1_000_000, armed = true, nextAt = 1_000_000)
        assertFalse(AutoRecorder.tooLate(t, 1_000_000 + 5 * 60_000))
        assertTrue(AutoRecorder.tooLate(t, 1_000_000 + 11 * 60_000))
        val pass = t.copy(start = RecStart.PASS, passEnd = 1_000_000 + 15 * 60_000)
        assertFalse(AutoRecorder.tooLate(pass, 1_000_000 + 12 * 60_000))
        assertTrue(AutoRecorder.tooLate(pass, 1_000_000 + 15 * 60_000))
    }

    /** Linux keeps the computer awake only with the switch on and a program planned or running. */
    @Test fun awakeWhilePlanned() {
        val armed = plan.copy(armed = true, nextAt = 5_000)
        assertFalse(AutoRecorder.wantAwake(false, listOf(armed), null))
        assertTrue(AutoRecorder.wantAwake(true, listOf(armed), null))
        assertFalse(AutoRecorder.wantAwake(true, listOf(armed.copy(armed = false)), null))
        assertFalse(AutoRecorder.wantAwake(true, emptyList(), null))
        assertTrue(AutoRecorder.wantAwake(true, emptyList(), RecLive(plan, 1, 0, 0, 0, 0)))
    }

    /** The step's label names the kind it is planned for. */
    @Test fun labelNamesThePlannedKind() {
        assertTrue(AutoRecorder.stepLabel(plan.steps[4]).startsWith("M17 438"))
        assertTrue(AutoRecorder.stepLabel(plan.steps[5]).startsWith("FT4 "))
        assertTrue(AutoRecorder.stepLabel(RecStep(Function.DIGIVOICE, 438_412_500)).startsWith("Digitale Sprache "))
    }

    @Test fun clockInput() {
        assertEquals(19 * 60 + 14, parseClock("19:14"))
        assertEquals(7 * 60 + 5, parseClock("7.05"))
        assertEquals(6 * 60, parseClock("0600"))
        assertNull(parseClock("24:00"))
        assertNull(parseClock("abc"))
    }

    @Test fun resultsReadAsText() {
        val m = PagerMessage(0, 466_075_000, "POCSAG1200", "1234567", 3, "Alpha", "Testtext")
        assertEquals("POCSAG1200 1234567/3 Alpha: Testtext", AutoRecorder.describe(m))
        val f = Ft8Message(0, -12, 0.1f, 1234, "CQ HB9XYZ JN47")
        assertEquals("-12 dB · 1234 Hz · CQ HB9XYZ JN47", AutoRecorder.describe(f))
    }

    @Test fun reportHoldsStepsAndContent() {
        val r1 = StepResult(plan.steps[1], 1, 0).apply {
            end = 300_000
            items["a"] = RecItem(1_000, "POCSAG1200 1234567 Alpha: <Einsatz> & Test")
            sample(12f, doubleArrayOf(0.0, -20.0))
            sample(18f, doubleArrayOf(0.002, -18.0))
        }
        val r2 = StepResult(plan.steps[0], 1, 300_000).apply { end = 900_000; note("Stick nicht verbunden") }
        val html = AutoRecorder.reportHtml(plan, 0, 900_000, listOf(r1, r2), "Programm beendet", "rtl_tcp 10.0.0.2:1234")
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        // content escaped, not dropped
        assertTrue(html.contains("Alpha: &lt;Einsatz&gt; &amp; Test"))
        assertFalse(html.contains("<Einsatz>"))
        assertTrue(html.contains("15.0 / 18.0 dB"))
        assertTrue(html.contains("Stick nicht verbunden"))
        assertTrue(html.contains("Nichts empfangen"))
        assertTrue(html.contains("rtl_tcp 10.0.0.2:1234"))
        assertTrue(html.contains("1 Resultat insgesamt"))
    }
}
