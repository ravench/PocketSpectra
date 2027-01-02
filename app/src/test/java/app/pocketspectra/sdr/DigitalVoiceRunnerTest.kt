// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Engine events -> call log (header IDs carried into the call, end time, dPMR IDs; D-STAR and System Fusion fields, sanitised). */
class DigitalVoiceRunnerTest {
    @Test fun dmrCallWithHeader() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.handle("D|H|1|5|2621234|262|1", now = 1000)
        r.handle("D|V|1|0|0|0|1", now = 1100)
        assertTrue(r.calls.value.single().running)
        assertEquals("262", r.calls.value[0].target)
        assertEquals("2621234", r.calls.value[0].source)
        assertEquals(5, r.calls.value[0].colorCode)
        r.handle("D|E|1|5|2621234|262|1", now = 4100)
        val c = r.calls.value.single()
        assertFalse(c.running)
        assertEquals(3, c.seconds)
    }

    @Test fun dmrLateEntryAndEncrypted() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        // joined after the header: voice first, then the colour code, then the IDs of the embedded LC
        r.handle("D|V|1|-1|0|0|1|0", now = 1000)
        assertEquals("", r.calls.value.single().source)
        r.handle("D|H|1|5|0|0|1|0", now = 1060)
        assertEquals(5, r.calls.value.single().colorCode)
        assertFalse(r.calls.value.single().encrypted)
        r.handle("D|H|1|5|2621234|262|1|1", now = 1240)
        val c = r.calls.value.single()
        assertEquals("262", c.target)
        assertEquals("2621234", c.source)
        assertTrue(c.encrypted)
        r.handle("D|E|1|0|0|0|1|0", now = 3000)
        assertTrue(r.calls.value.single().encrypted)
        // a header that says encrypted before the voice starts
        r.handle("D|H|2|5|2635678|9|1|1", now = 4000)
        r.handle("D|V|2|0|0|0|1|0", now = 4100)
        assertTrue(r.calls.value.first { it.running }.encrypted)
    }

    @Test fun dmrAliasAndPosition() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.handle("D|H|1|5|2621234|262|1|0|||", now = 1000)
        r.handle("D|V|1|0|0|0|1|0|||", now = 1100)
        assertEquals("", r.calls.value.single().alias)
        r.handle("D|H|1|5|2621234|262|1|0|||DL1ABC Erika", now = 1900)
        r.handle("D|H|1|5|2621234|262|1|0|52.52000|13.40500|DL1ABC Erika", now = 2300)
        r.handle("D|E|1|5|2621234|262|1|0|||", now = 3000)
        val c = r.calls.value.single()
        assertEquals("DL1ABC Erika", c.alias)
        assertEquals("52.52000, 13.40500", c.position)
        assertEquals("2621234", c.source)
    }

    /** A header with alias and position just before the voice starts (the next over of the same radio): the call shows them at once. */
    @Test fun dmrAliasAndPositionFromTheHeaderBefore() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.handle("D|H|1|5|2621234|262|1|0|52.52000|13.40500|DL1ABC Erika", now = 1000)
        r.handle("D|V|1|0|0|0|1|0|||", now = 1100)
        val c = r.calls.value.single()
        assertEquals("DL1ABC Erika", c.alias)
        assertEquals("52.52000, 13.40500", c.position)
    }

    /** A read still in the engine when the function stops must not start a call that then runs for good. */
    @Test fun lateRecordAfterStopIsDropped() {
        val fake = FakeEngine()
        val engineBefore = Engine.impl
        val inRead = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val first = java.util.concurrent.atomic.AtomicBoolean(true)
        fake.answers["digitalVoicePoll"] = { _ ->
            if (first.getAndSet(false)) {
                inRead.countDown()
                release.await(2, java.util.concurrent.TimeUnit.SECONDS)
                "D|V|1|0|0|0|1"
            } else {
                ""
            }
        }
        Engine.impl = fake.api
        try {
            val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Default))
            r.start(VoiceMode.DMR)
            assertTrue("first read not started", inRead.await(2, java.util.concurrent.TimeUnit.SECONDS))
            r.stop()
            release.countDown()
            Thread.sleep(300)
            assertTrue("a call after the stop", r.calls.value.isEmpty())
        } finally {
            Engine.impl = engineBefore
        }
    }

    @Test fun dmrSlotsSeparate() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.handle("D|V|1|0|0|0|1", now = 1000)
        r.handle("D|V|2|0|0|0|1", now = 1000)
        assertEquals(2, r.calls.value.count { it.running })
        r.handle("D|E|2|0|0|0|1", now = 2000)
        assertEquals(1, r.calls.value.count { it.running && it.slot == 1 })
    }

    @Test fun dpmrIdsLater() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.handle("P|V|||", now = 1000)
        r.handle("P|I|1234567|", now = 1200)
        r.handle("P|E|1234567|7654321", now = 3000)
        val c = r.calls.value.single()
        assertEquals("1234567", c.target)
        assertEquals("7654321", c.source)
        assertEquals(VoiceMode.DPMR, c.mode)
    }

    @Test fun dstarHeaderTextPosition() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.freq = 438_500_000
        r.handle("S|V|N0CALL  |ID51|CQCQCQ  |DB0XYZ B|DB0XYZ G|||", now = 1000)
        var c = r.calls.value.single()
        assertTrue(c.running)
        assertEquals(VoiceMode.DSTAR, c.mode)
        assertEquals("N0CALL/ID51", c.source)
        assertEquals("CQCQCQ", c.target)
        assertEquals(listOf("DB0XYZ B", "DB0XYZ G"), c.via)
        assertEquals("", c.text)
        assertEquals("", c.position)
        assertEquals(438_500_000, c.freq)
        r.freq = 439_000_000  // the scan moved on: the call keeps the channel it was heard on
        r.handle("S|H|N0CALL  |ID51|CQCQCQ  |DB0XYZ B|DB0XYZ G|||Pocket Spectra Test ", now = 1500)
        r.handle("S|H|N0CALL  |ID51|CQCQCQ  |DB0XYZ B|DB0XYZ G|48.11730|11.51667|Pocket Spectra Test ", now = 2500)
        r.handle("S|E|N0CALL  |ID51|CQCQCQ  |DB0XYZ B|DB0XYZ G|48.11730|11.51667|Pocket Spectra Test ", now = 6000)
        c = r.calls.value.single()
        assertFalse(c.running)
        assertEquals(5, c.seconds)
        assertEquals("Pocket Spectra Test", c.text)
        assertEquals("48.11730, 11.51667", c.position)
        assertEquals(438_500_000, c.freq)
        assertEquals("N0CALL/ID51", c.source)
    }

    @Test fun dstarLateEntryAndSimplex() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        // joined after the header: the call starts without callsigns, the slow data brings them
        r.handle("S|V||||||||", now = 1000)
        var c = r.calls.value.single()
        assertEquals("", c.source)
        assertEquals("", c.target)
        assertEquals(listOf("", ""), c.via)
        r.handle("S|H|N0CALL  |    |DL9XYZ  |DIRECT  |DIRECT  |||", now = 1900)
        c = r.calls.value.single()
        assertEquals("N0CALL", c.source)  // no suffix: no slash
        assertEquals("DL9XYZ", c.target)
        assertEquals(listOf("", ""), c.via)  // simplex names no repeater
        r.handle("S|E|N0CALL  |    |DL9XYZ  |DIRECT  |DIRECT  |||", now = 3000)
        // the next transmission is a new entry, the newest first
        r.handle("S|V|DL9XYZ  |    |N0CALL  |DIRECT  |DIRECT  |||", now = 4000)
        assertEquals(2, r.calls.value.size)
        assertEquals("DL9XYZ", r.calls.value[0].source)
        assertTrue(r.calls.value[0].running)
        assertFalse(r.calls.value[1].running)
    }

    @Test fun tetraDirectBaseEncrypted() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.freq = 433_450_000
        r.handle("E|V|1|0|262|1001|2621001|9|0", now = 1000)
        r.handle("E|H|1|0|262|1001|2621001|10|0", now = 1500)
        r.handle("E|E|1|0|262|1001|2621001|10|0", now = 6000)
        var c = r.calls.value.single()
        assertEquals(VoiceMode.TETRA, c.mode)
        assertEquals(listOf("2621001", "10"), listOf(c.source, c.target))
        assertEquals("Direktmodus · MCC 262 · MNC 1001", c.info)
        assertTrue(!c.running && !c.encrypted && c.slot == 0)
        assertEquals(5, c.seconds)
        // a base station: the slot, no IDs; encrypted turns up later; the next start ends it
        r.handle("E|V|0|3|262|2003|0|0|0", now = 10_000)
        r.handle("E|H|0|3|262|2003|0|0|1", now = 10_200)
        c = r.calls.value[0]
        assertEquals(listOf("", ""), listOf(c.source, c.target))
        assertTrue(c.running && c.encrypted && c.slot == 3)
        assertEquals("Basisstation · MCC 262 · MNC 2003", c.info)
        r.handle("E|V|1|0|0|0|7|8|0", now = 12_000)
        assertEquals(12_000L, r.calls.value[1].end)
        assertEquals("Direktmodus", r.calls.value[0].info)
        r.handle("E|V|1|0", now = 13_000)  // too short: ignored
        assertEquals(3, r.calls.value.size)
    }

    @Test fun p25GroupIndividualEncrypted() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.freq = 439_000_000
        // joined late: the IDs come with the first link control
        r.handle("A|V|659|0|0|1|0|0", now = 1000)
        assertEquals("", r.calls.value.single().source)
        r.handle("A|H|659|2620001|4711|1|0|1", now = 1200)
        r.handle("A|E|659|2620001|4711|1|0|1", now = 6000)
        var c = r.calls.value.single()
        assertEquals(VoiceMode.P25, c.mode)
        assertEquals(listOf("2620001", "4711"), listOf(c.source, c.target))
        assertTrue(c.group && !c.running && !c.encrypted)
        assertEquals("Notruf", c.info)
        assertEquals(0x293, c.colorCode)
        assertEquals(439_000_000L, c.freq)
        assertEquals(5, c.seconds)
        // unit to unit, encrypted; the next start ends a call whose end was missed
        r.handle("A|V|659|7|8|0|1|0", now = 10_000)
        r.handle("A|V|659|9|8|1|0|0", now = 12_000)
        assertEquals(3, r.calls.value.size)
        c = r.calls.value[1]
        assertTrue(!c.group && c.encrypted && c.end == 12_000L)
        assertTrue(r.calls.value[0].running)
        r.handle("A|V|659", now = 13_000)  // too short: ignored
        assertEquals(3, r.calls.value.size)
    }

    /** Phase 2: a call in each time slot of its own; the state of the signal, dropped on a new channel and when it goes. */
    @Test fun p25Phase2SlotsAndState() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.handle("T|1|0|0|0", now = 500)
        assertNull("another mode runs", r.p25Phase2.value)
        r.found(VoiceFound(VoiceMode.P25, null), now = 900)
        r.freq = 855_000_000
        val t = System.currentTimeMillis() + 10_000
        r.handle("T|1|0|0|0", now = t)
        assertEquals(P25Phase2(false, 0, 0, 0, t), r.p25Phase2.value)
        r.handle("A|V|929|0|0|1|0|0|1", now = t + 100)
        r.handle("A|V|929|123|99|1|0|0|2", now = t + 200)
        r.handle("A|H|929|2620001|4711|1|0|1|1", now = t + 300)
        assertEquals(2, r.calls.value.count { it.running })
        assertEquals(listOf("99", "4711"), r.calls.value.map { it.target })
        assertEquals(listOf(2, 1), r.calls.value.map { it.slot })
        assertEquals("Notruf", r.calls.value[1].info)
        r.handle("A|E|929|2620001|4711|1|0|1|1", now = t + 400)
        assertEquals(listOf(true, false), r.calls.value.map { it.running })
        r.handle("T|2|781824|1186|929", now = t + 500)
        assertEquals(P25Phase2(true, 0xBEE00, 0x4A2, 0x3A1, t + 500), r.p25Phase2.value)
        r.expire(now = t + 500 + P25Phase2.AGE_MS)
        assertTrue(r.p25Phase2.value != null)
        r.expire(now = t + 501 + P25Phase2.AGE_MS)
        assertNull(r.p25Phase2.value)
        r.handle("T|2|781824|1186|929", now = t + 600)
        r.freq = 856_000_000
        assertNull("another channel", r.p25Phase2.value)
        for (bad in listOf("T|3|1|1|1", "T|2|1048576|1|1", "T|2|1|4096|1", "T|2|1|1|4096", "T|2|1|1")) assertNull(P25Phase2.parse(bad.split('|'), 0))
    }

    @Test fun ysfGroupAndIndividual() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        // V/D mode 2 joined late: the fields come one per frame
        r.handle("Y|V||*****E0Abc|||2|0|0", now = 1000)
        assertEquals("ALL", r.calls.value.single().target)
        r.handle("Y|H|N0CALL    |*****E0Abc|||2|0|0", now = 1100)
        r.handle("Y|H|N0CALL    |*****E0Abc|DB0XYZ    |DB0ABC    |2|0|42", now = 1300)
        r.handle("Y|E|N0CALL    |*****E0Abc|DB0XYZ    |DB0ABC    |2|0|42", now = 9300)
        var c = r.calls.value.single()
        assertEquals(VoiceMode.YSF, c.mode)
        assertEquals("N0CALL", c.source)
        assertEquals("ALL", c.target)
        assertTrue(c.group)
        assertEquals(listOf("DB0XYZ", "DB0ABC"), c.via)
        assertEquals("V/D 2 · DG-ID 42", c.info)
        assertEquals(8, c.seconds)
        r.handle("Y|V|N0CALL    |DL9XYZ/P  |||3|3|0", now = 20_000)
        c = r.calls.value[0]
        assertEquals("DL9XYZ/P", c.target)
        assertFalse(c.group)
        assertEquals("Voice FR", c.info)
        // "ALL" written out and an empty destination of a group call read the same
        r.handle("Y|E|N0CALL    |DL9XYZ/P  |||3|3|0", now = 21_000)
        r.handle("Y|V|N0CALL    |ALL       |||0|0|0", now = 30_000)
        assertEquals("ALL", r.calls.value[0].target)
        assertEquals("V/D 1", r.calls.value[0].info)
    }

    @Test fun modesDoNotMix() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.handle("D|V|1|0|0|0|1", now = 1000)
        r.handle("S|V|N0CALL  |    |CQCQCQ  |DIRECT  |DIRECT  |||", now = 1000)
        r.handle("Y|V|N0CALL    |ALL       |||2|0|0", now = 1000)
        assertEquals(3, r.calls.value.count { it.running })
        r.handle("S|E|N0CALL  |    |CQCQCQ  |DIRECT  |DIRECT  |||", now = 2000)
        assertEquals(setOf(VoiceMode.DMR, VoiceMode.YSF), r.calls.value.filter { it.running }.map { it.mode }.toSet())
        // an end without a start (a terminator alone was heard) is one finished entry
        val r2 = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r2.handle("Y|E|N0CALL    |ALL       |||2|0|0", now = 3000)
        assertFalse(r2.calls.value.single().running)
        assertEquals("N0CALL", r2.calls.value.single().source)
    }

    /** What comes from the air is shown as printable ASCII of the field's length, never trusted. */
    @Test fun airFieldsAreSanitised() {
        assertEquals("N0CALL", airText("N0CALL  ", 8))
        assertEquals("AB?D", airText("AB\u0007D", 8))
        assertEquals("?X?", airText("\u00e4X\ud83d", 8))
        assertEquals("12345678", airText("1234567890ABCDEF", 8))
        assertEquals("", airText("        ", 8))
        assertEquals("", airText("", 8))
        assertEquals("A B", airText("  A B  ", 8))
        assertEquals("52.5, 13.4", airPosition("52.5", "13.4"))
        assertEquals("", airPosition("", ""))
        assertEquals("", airPosition("52.5", ""))
        assertEquals("", airPosition("91.0", "13.4"))
        assertEquals("", airPosition("52.5", "181"))
        assertEquals("", airPosition("NaN", "13.4"))
        assertEquals("", airPosition("abc", "13.4"))
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        // records cut short or with a strange kind change nothing or end nothing
        r.handle("S|V|N0CALL", now = 1000)
        r.handle("Y|V|N0CALL|ALL", now = 1000)
        r.handle("S", now = 1000)
        r.handle("", now = 1000)
        assertTrue(r.calls.value.isEmpty())
        r.handle("S|V|N0\u0001ALL  |I\u007fD |CQCQCQ  |DB0XYZ BXXXXXXXXXXXX|\u00fc       |999|999|" + "x".repeat(500), now = 1000)
        val c = r.calls.value.single()
        assertEquals("N0?ALL/I?D", c.source)
        assertEquals(listOf("DB0XYZ B", "?"), c.via)
        assertEquals("", c.position)
        assertEquals(20, c.text.length)
        assertTrue(c.running)
    }
}
