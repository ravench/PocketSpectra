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
        assertTrue(html.contains("1 Resultate insgesamt"))
    }
}
