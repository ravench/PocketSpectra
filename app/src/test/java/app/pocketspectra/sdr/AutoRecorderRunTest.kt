// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.data.Demod
import java.io.File
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Auto-Recorder's run loop against the real [Radio] on a fake engine ([FakeEngine]): a program
 * runs to its end through a DAB+ search and a lost stick, leaves alone what the user started by
 * hand, starts each step in its planned kind and writes the report step by step. The loop's
 * second and the step's minute are shortened ([AutoRecorder.tickMs], [AutoRecorder.minuteMs]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AutoRecorderRunTest {
    private val fake = FakeEngine()
    private var engineBefore: EngineApi? = null
    private val seen = java.util.Collections.synchronizedSet(LinkedHashSet<Function>())

    private fun set(name: String, value: Any?) {
        val f = Radio.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(Radio) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Lets the main thread and the background work run until [cond] holds. */
    private fun waitFor(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (true) {
            idle()
            seen += Radio.function.value
            if (cond()) return
            if (System.currentTimeMillis() > end) fail("waited in vain: $what (function ${Radio.function.value}, live ${AutoRecorder.live.value})")
            Thread.sleep(2)
        }
    }

    private fun plan(vararg steps: RecStep) = RecPlan(7, "Test", steps.toList())

    /** Runs [p] to its end and returns the report. */
    private fun runToEnd(p: RecPlan): String {
        AutoRecorder.start(p)
        waitFor("the program ends") { AutoRecorder.live.value == null }
        return report()
    }

    private fun report(): String = AutoRecorder.lastReport.value!!.file.readText()

    private fun reportDir() = File(Radio.filesDir, "autorec")

    /** How often the radio's foreground service was stopped since the last call. */
    private fun serviceStops(): Int {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var n = 0
        while (shadowOf(app).nextStoppedService != null) n++
        return n
    }

    /** Until the recorder has seen the running step's function (from then on a missing function counts). */
    private fun waitStarted() = waitFor("the recorder sees the step run") { AutoRecorder.live.value?.started == true }

    @Before fun setUp() {
        engineBefore = Engine.impl
        Engine.impl = fake.api
        Radio.init(ApplicationProvider.getApplicationContext())
        set("_device", DeviceState.Connected("fake", listOf(0, 100)))
        AutoRecorder.tickMs = 10
        AutoRecorder.minuteMs = 300
        reportDir().deleteRecursively()
        seen.clear()
        serviceStops()
    }

    @After fun tearDown() {
        AutoRecorder.stop()
        waitFor("the program stops") { AutoRecorder.live.value == null }
        Radio.stop(); idle()
        AutoRecorder.tickMs = 1_000
        AutoRecorder.minuteMs = 60_000
        Radio.dabScanSleep = { delay(it) }
        engineBefore?.let { Engine.impl = it }
    }

    /** A DAB+ step ends with its search (the search stops the radio itself); the steps behind it run. */
    @Test fun dabSearchEndsItsStepNotTheProgram() {
        // an empty band, each wait of the search a millisecond: through in about a second
        Radio.dabScanSleep = { delay(1) }
        AutoRecorder.start(plan(RecStep(Function.DAB, minutes = 200), RecStep(Function.ADSB, minutes = 1)))
        waitFor("the step behind the search runs") { Radio.function.value == Function.ADSB }
        // the search ends with a stop: the service stays for the next step (Android 12+ would not start it again from the background)
        assertEquals("the service was stopped between the steps", 0, serviceStops())
        waitFor("the program ends") { AutoRecorder.live.value == null }
        waitFor("the service goes with the program") { serviceStops() == 1 }
        val html = report()
        assertTrue("the step behind the search ran: $seen", Function.ADSB in seen)
        assertTrue(html.contains("Programm beendet"))
        assertFalse(html.contains("Von Hand unterbrochen"))
        assertFalse(html.contains("Suchlauf nicht fertig geworden"))
        assertEquals(Function.IDLE, Radio.function.value)
    }

    /** A search the user stopped is not a finished one: that still ends the program, as any stop by hand does. */
    @Test fun dabSearchStoppedByHandEndsTheProgram() {
        Radio.dabScanSleep = { delay(20) }
        AutoRecorder.start(plan(RecStep(Function.DAB, minutes = 200), RecStep(Function.ADSB, minutes = 1)))
        waitFor("the search runs") { Radio.function.value == Function.DAB && Radio.dab.value.scanning }
        waitStarted()
        Radio.stop()
        waitFor("the program ends") { AutoRecorder.live.value == null }
        assertTrue(report().contains("Von Hand unterbrochen"))
        assertFalse(Function.ADSB in seen)
    }

    /**
     * A minute before a planned start the user is asked only while receiving something; a skipped
     * start leaves the user's reception alone, and a daily program stays planned for the next day.
     */
    @Test fun upcomingStartCanBeSkipped() {
        val set = mutableListOf<RecPlan>()
        val before = AutoRecorder.alarm
        AutoRecorder.alarm = object : AutoRecorder.Alarm {
            override fun set(plan: RecPlan) { set += plan }
            override fun cancel(id: Long) {}
        }
        val shown = mutableListOf<AutoRecorder.Upcoming?>()
        AutoRecorder.notifier = { shown += it }
        try {
            // fired on time (the next start counts from a minute after the alarm)
            val at = System.currentTimeMillis() + 30_000
            val p = RecPlan(9001, "Täglich", listOf(RecStep(Function.ADSB, minutes = 1)), start = RecStart.TIME, at = at, repeat = true, armed = true)
            assertNull(AutoRecorder.savePlan(p))
            // nothing received: no question
            AutoRecorder.warn(p.id)
            assertNull(AutoRecorder.upcoming.value)
            // receiving by hand: the notice comes, inside and outside the app
            Radio.startAis(); idle()
            AutoRecorder.warn(p.id)
            assertEquals(p.id, AutoRecorder.upcoming.value?.id)
            assertNotNull(shown.lastOrNull())
            AutoRecorder.skip(p.id)
            assertNull(AutoRecorder.upcoming.value)
            assertNull(shown.last())
            AutoRecorder.fire(p.id); idle()
            assertNull("the skipped start ran", AutoRecorder.live.value)
            assertEquals(Function.AIS, Radio.function.value)
            val next = AutoRecorder.plans.value.first { it.id == p.id }
            assertTrue(next.armed)
            assertEquals(at + 86_400_000, next.nextAt)
            assertEquals(next, set.last())
            // "OK": the start comes
            AutoRecorder.warn(p.id)
            AutoRecorder.dismissUpcoming()
            assertNull(AutoRecorder.upcoming.value)
        } finally {
            AutoRecorder.deletePlan(9001)
            AutoRecorder.alarm = before
            AutoRecorder.notifier = null
        }
    }

    /** What the user starts by hand while a program runs ends the program, and keeps running. */
    @Test fun functionStartedByHandIsLeftRunning() {
        AutoRecorder.start(plan(RecStep(Function.ADSB, minutes = 200), RecStep(Function.PAGER, minutes = 1)))
        waitStarted()
        Radio.startAis()
        waitFor("the program ends") { AutoRecorder.live.value == null }
        idle()
        assertEquals("the recorder stopped the user's function", Function.AIS, Radio.function.value)
        assertTrue(report().contains("Abgebrochen: eine andere Funktion wurde von Hand gestartet"))
        assertFalse(Function.PAGER in seen)
    }

    /** The recorder's own function is stopped at the end, also when the program is stopped by hand. */
    @Test fun ownFunctionIsStopped() {
        AutoRecorder.start(plan(RecStep(Function.ADSB, minutes = 200)))
        waitFor("the step runs") { Radio.function.value == Function.ADSB }
        AutoRecorder.stop()
        waitFor("the program ends") { AutoRecorder.live.value == null }
        idle()
        assertEquals(Function.IDLE, Radio.function.value)
        assertTrue(report().contains("Von Hand gestoppt"))
    }

    /**
     * A loose plug: the radio stops the function and connects again for up to 90 s. The recorder
     * waits (it does not count that as "taken by hand", and so does not stop the reconnect) and
     * goes on when the function is back.
     */
    @Test fun lostStickDoesNotEndTheProgram() {
        AutoRecorder.start(plan(RecStep(Function.ADSB, minutes = 3), RecStep(Function.AIS, minutes = 1)))
        waitStarted()
        // what recover() leaves while it tries: no function, the device "reconnecting"
        Radio.stop(); idle()
        set("_device", DeviceState.Reconnecting(0, "Stick wurde getrennt"))
        val until = System.currentTimeMillis() + 200  // 20 looks of the recorder, it gave up after 5
        waitFor("the reconnect time passes") { System.currentTimeMillis() > until }
        assertNotNull("the program ended during the reconnect", AutoRecorder.live.value)
        assertEquals("still in the first step", 0, AutoRecorder.live.value?.step)
        assertTrue("the reconnect was called off", Radio.device.value is DeviceState.Reconnecting)
        // the stick is back: the radio resumes the function
        set("_device", DeviceState.Connected("fake", listOf(0, 100)))
        Radio.startAdsb()
        waitFor("the program ends") { AutoRecorder.live.value == null }
        val html = report()
        assertTrue("the next step ran: $seen", Function.AIS in seen)
        assertTrue(html.contains("Programm beendet"))
        assertTrue("the report names the interruption", html.contains("Stick wurde getrennt"))
        assertFalse(html.contains("Von Hand unterbrochen"))
    }

    /** A stick that does not come back costs the step, not the program: the next step tries again. */
    @Test fun stickThatStaysAwayCostsTheStepOnly() {
        AutoRecorder.start(plan(RecStep(Function.ADSB, minutes = 1), RecStep(Function.AIS, minutes = 1)))
        waitStarted()
        Radio.stop(); idle()
        set("_device", DeviceState.Error("Verbindung zum Stick verloren."))
        // a reconnect that gives up (here: USB access refused) lets the service go, but not while a program runs
        Radio.onPermissionResult(false); idle()
        set("_device", DeviceState.Error("Verbindung zum Stick verloren."))
        waitFor("the second step begins") { AutoRecorder.live.value?.step == 1 || AutoRecorder.live.value == null }
        assertEquals("the program went on to the next step", 1, AutoRecorder.live.value?.step)
        assertEquals("the service was stopped during the program", 0, serviceStops())
        set("_device", DeviceState.Connected("fake", listOf(0, 100)))
        AutoRecorder.stop()
        waitFor("the program ends") { AutoRecorder.live.value == null }
        assertTrue(report().contains("Stick-Fehler: Verbindung zum Stick verloren."))
    }

    /** Digital voice, FT8 and SSTV steps start in the kind they were planned for, not in the one last used. */
    @Test fun stepsRunInTheirPlannedKind() {
        val voice = Radio.voiceMode.value
        val ft8 = Radio.ft8Mode.value
        val ft8Freq = Radio.ft8Freq.value
        val sstv = Radio.sstvDemod.value
        val sstvFreq = Radio.sstvFreq.value
        try {
            Radio.setVoiceMode(VoiceMode.DMR)
            Radio.setFt8(ft8Freq, Ft8Mode.FT8)
            Radio.setSstv(sstvFreq, Demod.NFM)
            val html = runToEnd(
                plan(
                    RecStep(Function.DIGIVOICE, 438_412_500, minutes = 1, mode = VoiceMode.M17.name),
                    RecStep(Function.FT8, minutes = 1, mode = Ft8Mode.FT4.name),
                    RecStep(Function.SSTV, 14_230_000, Demod.USB, 1),
                ),
            )
            assertEquals(VoiceMode.M17, Radio.voiceMode.value)
            assertEquals(Ft8Mode.FT4, Radio.ft8Mode.value)
            assertEquals("the frequency of a step without one is kept", ft8Freq, Radio.ft8Freq.value)
            assertEquals(Demod.USB, Radio.sstvDemod.value)
            assertEquals(Ft8Mode.FT4.id, fake.last("ft8Start"))
            // the report names the kind
            assertTrue(html.contains("M17"))
            assertTrue(html.contains("FT4"))
            assertTrue(html.contains("SSTV USB"))
            // a step without a kind (an older program) runs with what is set
            runToEnd(plan(RecStep(Function.DIGIVOICE, 438_412_500, minutes = 1), RecStep(Function.FT8, minutes = 1), RecStep(Function.SSTV, minutes = 1)))
            assertEquals(VoiceMode.M17, Radio.voiceMode.value)
            assertEquals(Ft8Mode.FT4, Radio.ft8Mode.value)
            assertEquals(Demod.USB, Radio.sstvDemod.value)
        } finally {
            Radio.setVoiceMode(voice)
            Radio.setFt8(ft8Freq, ft8)
            Radio.setSstv(sstvFreq, sstv)
        }
    }

    /**
     * Each step is in the report file when it ends, and its lines are dropped from memory: a
     * process that is killed has lost only the running step, an endless program does not grow.
     */
    @Test fun reportIsWrittenStepByStep() {
        AutoRecorder.start(plan(RecStep(Function.PAGER, 466_075_000, minutes = 1), RecStep(Function.ADSB, minutes = 200)).copy(name = "Nacht"))
        waitFor("the second step begins") { AutoRecorder.live.value?.step == 1 }
        waitFor("the report of the first step is there") { AutoRecorder.reports.value.isNotEmpty() }
        val file = AutoRecorder.reports.value.single().file
        val early = file.readText()
        assertTrue(early.startsWith("<!DOCTYPE html>"))
        assertTrue(early.trimEnd().endsWith("</body></html>"))
        assertTrue("says that the program still runs", early.contains("Läuft: Nacht"))
        assertTrue(early.contains("<h2>1. Pager"))
        assertFalse(early.contains("<h2>2. ADS-B"))
        assertNull("not offered as the finished report yet", AutoRecorder.lastReport.value?.takeIf { it.file == file })
        AutoRecorder.stop()
        waitFor("the program ends") { AutoRecorder.live.value == null }
        val html = report()
        assertEquals("one file for the whole run", file, AutoRecorder.lastReport.value!!.file)
        assertEquals(listOf(file.name), reportDir().list()!!.toList())
        assertTrue(html.contains("Von Hand gestoppt"))
        assertFalse(html.contains("Läuft: Nacht"))
        assertEquals("each step once", 1, Regex("<h2>1\\. Pager").findAll(html).count())
        assertTrue(html.contains("<h2>2. ADS-B"))
        assertTrue(html.trimEnd().endsWith("</body></html>"))
    }

    /** A report of a run that was killed says so at the next start, not "Läuft" for ever; its place in the list stays. */
    @Test fun killedRunIsMarkedInterrupted() {
        // what a killed process leaves: the report as written after a step
        val file = File(reportDir().apply { mkdirs() }, "20261224-060000_Nacht.html")
        val running = AutoRecorder.writeReport(
            plan(RecStep(Function.PAGER)).copy(name = "Nacht"), 0, 60_000, emptyList(), "Läuft: Nacht", file, File(file.path + ".part"), done = false,
        )
        assertTrue(running.readText().contains("Läuft: Nacht"))
        running.setLastModified(1_000_000_000_000)
        AutoRecorder.closeInterrupted()
        val html = file.readText()
        assertFalse(html.contains("Läuft: Nacht"))
        assertTrue(html.contains("Unterbrochen: die App wurde beendet · PocketSpectra"))
        assertTrue(html.trimEnd().endsWith("</body></html>"))
        assertEquals(1_000_000_000_000, file.lastModified())
        // a finished report is left as it is
        AutoRecorder.closeInterrupted()
        assertEquals(html, file.readText())
    }

    /** SSTV's NFM is named "FM" in the report, as on the step dialog's chip. */
    @Test fun sstvFmIsNamedAsOnTheChip() {
        val r = StepResult(RecStep(Function.SSTV, 145_800_000, Demod.NFM), 1, 0)
        val html = AutoRecorder.reportHtml(plan(r.step), 0, 60_000, listOf(r), "Programm beendet", "fake")
        assertTrue(html.contains("SSTV FM"))
        assertFalse(html.contains("SSTV NFM"))
    }

    /** Lines of a step that is written stay counted in the overview. */
    @Test fun releasedStepKeepsItsCount() {
        val r = StepResult(RecStep(Function.PAGER, 466_075_000), 1, 0).apply {
            items["a"] = RecItem(1_000, "eins")
            items["b"] = RecItem(2_000, "zwei")
        }
        assertEquals(2, r.count)
        r.release()
        assertTrue(r.items.isEmpty())
        assertEquals(2, r.count)
        val html = AutoRecorder.reportHtml(plan(r.step), 0, 60_000, listOf(r), "Programm beendet", "fake")
        assertTrue(html.contains("2 Resultate insgesamt"))
    }

    /**
     * A program that cannot be planned (its time has passed) is kept, not planned, and the reason
     * comes back: the steps typed in are not lost with the dialog.
     */
    @Test fun programThatCannotBePlannedIsKept() {
        val p = RecPlan(991, "Gestern", listOf(RecStep(Function.ADSB)), start = RecStart.TIME, at = System.currentTimeMillis() - 3_600_000, armed = true)
        try {
            assertEquals("Die Startzeit ist vorbei.", AutoRecorder.savePlan(p))
            val kept = AutoRecorder.plans.value.single { it.id == p.id }
            assertEquals(p.copy(armed = false), kept)
            assertEquals("stored too", kept, AutoRecorder.plansFromJson(Radio.prefs.recPlans).single { it.id == p.id })
            // arming it again says why not, and it stays
            assertEquals("Die Startzeit ist vorbei.", AutoRecorder.arm(p.id, true))
            assertFalse(AutoRecorder.plans.value.single { it.id == p.id }.armed)
            // with a time ahead it is planned
            val ahead = p.copy(at = System.currentTimeMillis() + 3_600_000)
            assertNull(AutoRecorder.savePlan(ahead))
            assertEquals(ahead.at, AutoRecorder.plans.value.single { it.id == p.id }.also { assertTrue(it.armed) }.nextAt)
        } finally { AutoRecorder.deletePlan(p.id) }
    }
}
