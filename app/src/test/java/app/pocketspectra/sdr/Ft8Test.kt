// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FT8/FT4/Q65/MSK144 in Kotlin: who sent a message, locator to position, time slots, list of stations heard. */
class Ft8Test {
    private fun p(text: String) = Ft8Parser.parse(text)

    @Test fun cqNamesCallerAndLocator() {
        assertEquals(Ft8Parser.Parsed("DL1ABC", "JN48", true), p("CQ DL1ABC JN48"))
        assertEquals(Ft8Parser.Parsed("OE3KAB", "JN88", true), p("CQ DX OE3KAB JN88"))
        assertEquals(Ft8Parser.Parsed("OH1LWZ", "KP11", true), p("CQ JA OH1LWZ KP11"))
        assertEquals(Ft8Parser.Parsed("K1ABC", null, true), p("CQ K1ABC"))
        assertEquals(Ft8Parser.Parsed("LZ365BM", null, true), p("CQ LZ365BM"))
        assertEquals(Ft8Parser.Parsed("W9XYZ", "EN37", true), p("CQ 123 W9XYZ EN37"))
    }

    @Test fun senderIsTheSecondCallsign() {
        assertEquals(Ft8Parser.Parsed("HB9XYZ", "JN47", false), p("DL1ABC HB9XYZ JN47"))
        assertEquals(Ft8Parser.Parsed("HB9XYZ", "JN47", false), p("DL1ABC HB9XYZ R JN47"))
        assertEquals(Ft8Parser.Parsed("DL1ABC", null, false), p("HB9XYZ DL1ABC -07"))
        assertEquals(Ft8Parser.Parsed("HB9XYZ", null, false), p("DL1ABC HB9XYZ R-12"))
        assertEquals(Ft8Parser.Parsed("W9XYZ", null, false), p("K1ABC W9XYZ 73"))
        assertEquals(Ft8Parser.Parsed("2M0OGG/P", null, false), p("PJ4/K1ABC 2M0OGG/P RRR"))
    }

    /** "RR73" looks like a locator in the far north-east of Siberia. */
    @Test fun rr73IsNoLocator() {
        assertEquals(Ft8Parser.Parsed("DL1ABC", null, false), p("HB9XYZ DL1ABC RR73"))
    }

    @Test fun hashedCallsigns() {
        assertEquals("4U1A", p("<...> 4U1A -20").call)
        assertEquals("LZ365BM", p("K1ABC <LZ365BM> 73").call)
        assertNull(p("LZ365BM <...> 73").call)
    }

    @Test fun otherMessagesAreTextOnly() {
        for (t in listOf("TNX BOB 73 GL", "HELLO W1AW", "0123456789ABCDEF01", "PA3XYZ/P R 590003 IO91NP", "TU; W9XYZ K1ABC R 579 MA", ""))
            assertEquals(t, Ft8Parser.Parsed(null, null, false), p(t))
    }

    @Test fun locatorToPosition() {
        assertEquals(48.5 to 9.0, Maidenhead.toLatLon("JN48"))
        assertEquals(-89.5 to -179.0, Maidenhead.toLatLon("AA00"))
        assertEquals(89.5 to 179.0, Maidenhead.toLatLon("RR99"))
        val (lat, lon) = Maidenhead.toLatLon("jo62qm")!!  // Berlin
        assertEquals(52.521, lat, 0.001)
        assertEquals(13.375, lon, 0.001)
        for (bad in listOf("", "JN4", "SN48", "JNA8", "JN48Y", "JN48YZ", "JN48AB1")) assertNull(bad, Maidenhead.toLatLon(bad))
    }

    @Test fun slotsFollowTheClock() {
        val minute = 1_700_000_040_000L  // 22:14:00 UTC
        assertEquals(0L, minute % 60_000)
        assertEquals(minute + 15_000, Ft8Mode.FT8.slotStart(minute + 15_000))
        assertEquals(minute + 15_000, Ft8Mode.FT8.slotStart(minute + 29_999))
        assertEquals(minute + 30_000, Ft8Mode.FT8.slotStart(minute + 30_000))
        assertEquals(minute + 22_500, Ft8Mode.FT4.slotStart(minute + 29_999))
        assertEquals(0.5f, Ft8Mode.FT8.slotProgress(minute + 52_500), 1e-6f)
        assertEquals(0f, Ft8Mode.FT4.slotProgress(minute + 52_500), 1e-6f)
        assertEquals(0.2f, Ft8Mode.FT4.slotProgress(minute + 9_000), 1e-6f)
        assertEquals(minute, Ft8Mode.WSPR.slotStart(minute + 119_999))  // from every even minute
        assertEquals(minute - minute % 1_800_000, Ft8Mode.FST4W.slotStart(minute, 1800))
        assertEquals(minute, Ft8Mode.FST4.slotStart(minute + 59_999))  // no period given: the usual one
        assertEquals(0.25f, Ft8Mode.FST4.slotProgress(minute - minute % 300_000 + 75_000, 300), 1e-6f)
        assertEquals(120_000L, Ft8Mode.FST4W.slotMs(15))  // FST4W has no short slots
        assertEquals(-15_000L, Ft8Mode.FT8.slotStart(-1))  // before 1970 as well
    }

    @Test fun workingFrequenciesOfTheBands() {
        assertEquals(17, FT8_BANDS.size)
        assertEquals(14_074_000L, FT8_BANDS.first { it.name == "20 m" }.freq(Ft8Mode.FT8))
        assertEquals(7_047_500L, FT8_BANDS.first { it.name == "40 m" }.freq(Ft8Mode.FT4))
        assertNull(FT8_BANDS.first { it.name == "160 m" }.freq(Ft8Mode.FT4))
        assertEquals(14_095_600L, FT8_BANDS.first { it.name == "20 m" }.freq(Ft8Mode.WSPR))
        assertNull(FT8_BANDS.first { it.name == "630 m" }.freq(Ft8Mode.FT8))
        assertEquals(7_078_000L, FT8_BANDS.first { it.name == "40 m" }.freq(Ft8Mode.JS8))
        assertEquals(50_275_000L, FT8_BANDS.first { it.name == "6 m" }.freq(Ft8Mode.Q65))
        assertEquals(1_296_065_000L, FT8_BANDS.first { it.name == "23 cm" }.freq(Ft8Mode.Q65))
        assertNull(FT8_BANDS.first { it.name == "20 m" }.freq(Ft8Mode.Q65))
        assertNull(FT8_BANDS.first { it.name == "70 cm" }.freq(Ft8Mode.FT8))
        assertEquals(listOf("6 m", "4 m", "2 m", "70 cm"), FT8_BANDS.filter { it.freq(Ft8Mode.MSK144) != null }.map { it.name })
        assertEquals(144_360_000L, FT8_BANDS.first { it.name == "2 m" }.freq(Ft8Mode.MSK144))
        assertEquals(listOf(136_000L, 474_200L, 1_836_800L), FT8_BANDS.mapNotNull { it.freq(Ft8Mode.FST4W) })
        assertEquals(1_839_000L, FT8_BANDS.first { it.name == "160 m" }.freq(Ft8Mode.FST4))
        for (m in Ft8Mode.entries) {
            val f = FT8_BANDS.mapNotNull { it.freq(m) }
            assertEquals("ascending, each once", f.sorted().distinct(), f)
        }
    }

    @Test fun wsprMessages() {
        assertEquals(Ft8Parser.Parsed("DL1ABC", "JN48", false), Ft8Parser.parseWspr("DL1ABC JN48 23"))
        assertEquals(Ft8Parser.Parsed("PJ4/K1ABC", null, false), Ft8Parser.parseWspr("PJ4/K1ABC 37"))
        assertEquals(Ft8Parser.Parsed("PJ4/K1ABC", "FK52UD", false), Ft8Parser.parseWspr("<PJ4/K1ABC> FK52UD 37"))
        assertEquals(Ft8Parser.Parsed(null, "FK52UD", false), Ft8Parser.parseWspr("<...> FK52UD 37"))
    }

    @Test fun q65Setups() {
        assertEquals(Q65Setup(60, 'C'), Q65Setup.parse("60C"))
        for (bad in listOf("", "A", "60", "15D", "30E", "300A", "60F", "x0A")) assertNull(bad, Q65Setup.parse(bad))
        assertEquals("30D", Q65Setup.of(30, 'E').label)  // 65 tones of E do not fit into the audio of 30 s slots
        assertEquals("120B", Q65Setup.of(120, 'B').label)
        assertEquals(17, Q65Setup.PERIODS.sumOf { Q65Setup.submodes(it).count() })
        // as ft8_rx.cpp takes it apart: mode, submode, length
        val id = Q65Setup(120, 'E').id
        assertEquals(listOf(4, 4, 120), listOf(id and 15, id shr 4 and 15, id shr 8))
        val minute = 1_700_000_040_000L
        assertEquals(0.25f, Ft8Mode.progress(minute + 15_000, Q65Setup(60).slotMs), 1e-6f)
        assertEquals(0.5f, Ft8Mode.progress(minute + 60_000, Q65Setup(120).slotMs), 1e-6f)
    }

    @Test fun q65MessagesTellTheAveraging() {
        val r = runner().apply { mode = Ft8Mode.Q65 }
        assertEquals(2, r.handle("$now\n-24|0.3|1040.2|1|CQ K1ABC FN42\n-27|2.5|1700|3|HB9XYZ DL1ABC -21\n-20|0.1|900|K1ABC W9XYZ 73\n"))
        val (a, b) = r.messages.value
        assertEquals("K1ABC" to 1, a.call to a.slots)
        assertEquals("HB9XYZ DL1ABC -21" to 3, b.text to b.slots)
        assertEquals(listOf("DL1ABC", "K1ABC"), r.stations.value.map { it.call }.sorted())
    }

    @Test fun beaconsOfFst4w() {
        assertEquals(Ft8Parser.Parsed("DL0HOT", "JO60", false) to "DL0HOT JO60 30 dBm", Ft8Parser.parseBeacon("DL0HOT JO60 30"))
        assertEquals(Ft8Parser.Parsed("PJ4/K1ABC", null, false) to "PJ4/K1ABC 37 dBm", Ft8Parser.parseBeacon("PJ4/K1ABC 37"))
        assertEquals(Ft8Parser.Parsed("PJ4/K1ABC", "FK52UD", false) to "<PJ4/K1ABC> FK52UD", Ft8Parser.parseBeacon("<PJ4/K1ABC> FK52UD"))
        assertEquals(Ft8Parser.Parsed(null, "FK52UD", false) to "<...> FK52UD", Ft8Parser.parseBeacon("<...> FK52UD"))
        val r = runner().apply { mode = Ft8Mode.FST4W }
        r.handle("$now\n-44|0.4|1433|DL0HOT JO60 30\n")
        assertEquals("DL0HOT JO60 30 dBm", r.messages.value.single().text)
        assertEquals("JO60", r.stations.value.single().grid)
        assertEquals(-44, r.stations.value.single().bestSnr)
    }

    private var now = 1_700_000_040_000L
    private fun runner() = Ft8Runner(CoroutineScope(Dispatchers.Unconfined), { "" }) { now }.apply { home = 48.5 to 9.0 }

    @Test fun decodedSlotBecomesMessages() {
        val r = runner()
        assertEquals(-1, r.handle(""))
        assertEquals(2, r.handle("$now\n-12|0.3|2040|CQ K1ABC FN42\n5|-0.1|731|HB9XYZ DL1ABC -07\nbroken line\n"))
        assertEquals(1, r.slots.value)
        val (a, b) = r.messages.value  // by audio frequency
        assertEquals(Ft8Message(now, 5, -0.1f, 731, "HB9XYZ DL1ABC -07", "DL1ABC"), a)
        assertEquals("K1ABC", b.call)
        assertEquals("FN42", b.grid)
        assertTrue(b.cq)
        assertEquals(5980.6, b.distanceKm!!, 1.0)  // JN48 to FN42: Stuttgart to Boston
        assertEquals(296, b.bearing)
        // the next slot goes on top
        r.handle("${now + 15_000}\n0|0.2|500|CQ G4ABC IO91\n")
        assertEquals(listOf(now + 15_000, now, now), r.messages.value.map { it.time })
    }

    @Test fun msk144Messages() {
        assertEquals(Ft8Parser.Parsed("HB9XYZ", null, false), Ft8Parser.parse("<DL1ABC HB9XYZ> R+03"))
        assertEquals(Ft8Parser.Parsed("PA3XYZ/P", "IO91NP", false), Ft8Parser.parse("<G4XYZ> <PA3XYZ/P> R 590003 IO91NP"))
        assertEquals(Ft8Parser.Parsed("G4ABC", "JO22AB", false), Ft8Parser.parse("<...> <G4ABC> 550012 JO22AB"))
        assertEquals(Ft8Parser.Parsed(null, null, false), Ft8Parser.parse("<PA3XYZ> <...> 550012 JO22AB"))
    }

    @Test fun pingsOfASlotAreOneEntry() {
        val r = runner().apply { mode = Ft8Mode.MSK144 }
        // the start of the audio and the time from there: 13.1 s into the slot
        assertEquals(1, r.handle("${now + 12_800}\n3|0.3|1502|CQ G4ABC IO91\n"))
        val a = r.messages.value.single()
        assertEquals(now, a.time)
        assertEquals(13.1f, a.dt, 0.001f)
        assertTrue(a.ping)
        // the same trail 0.3 s later: stronger counts, weaker does not
        r.handle("${now + 13_100}\n7|0.2|1501|CQ G4ABC IO91\n")
        r.handle("${now + 13_400}\n-1|0.2|1500|CQ G4ABC IO91\n")
        assertEquals(listOf(7), r.messages.value.map { it.snr })
        assertEquals(13.3f, r.messages.value.single().dt, 0.001f)
        assertEquals(7, r.stations.value.single().bestSnr)
        assertEquals(1, r.stations.value.single().count)
        // over the end of the slot: another entry, on top
        r.handle("${now + 14_900}\n2|0.3|1500|CQ G4ABC IO91\n5|0.0|1450|CQ OE3KAB JN88\n")
        assertEquals(listOf(now + 15_000, now, now), r.messages.value.map { it.time })
        assertEquals(2, r.stations.value.first { it.call == "G4ABC" }.count)
        // several blocks at once, when the phone was behind: one entry as well
        r.handle("${now + 30_000}\n2|1.3|1500|CQ SM5ABC JO89\n4|1.6|1501|CQ SM5ABC JO89\n")
        assertEquals(listOf(4), r.messages.value.filter { it.call == "SM5ABC" }.map { it.snr })
    }

    @Test fun heardStations() {
        val r = runner()
        r.handle("$now\n-12|0.3|2040|CQ K1ABC FN42\n-5|0.1|731|HB9XYZ DL1ABC -07\n3|0.1|1200|TNX BOB 73 GL\n")
        r.handle("${now + 30_000}\n-3|0.3|2040|DL1ABC K1ABC -15\n")
        val (k1, dl) = r.stations.value  // last heard first
        assertEquals("K1ABC", k1.call)
        assertEquals("FN42", k1.grid)  // kept from the CQ
        assertEquals(now + 30_000, k1.lastHeard)
        assertEquals(-3, k1.bestSnr)
        assertEquals(2, k1.count)
        assertEquals(5980.6, k1.distanceKm!!, 1.0)
        assertEquals(Ft8Station("DL1ABC", null, now, -5, 1), dl)
        r.clear()
        assertTrue(r.messages.value.isEmpty() && r.stations.value.isEmpty())
    }

    @Test fun pauseKeepsTheLists() {
        val r = runner()
        r.handle("$now\n-12|0.3|2040|CQ K1ABC FN42\n")
        r.setPaused(true)
        assertEquals(1, r.handle("${now + 15_000}\n0|0.2|500|CQ G4ABC IO91\n"))
        assertEquals(1, r.messages.value.size)
        assertEquals(1, r.stations.value.size)
        r.setPaused(false)
        r.handle("${now + 30_000}\n0|0.2|500|CQ G4ABC IO91\n")
        assertEquals(2, r.stations.value.size)
        assertFalse(r.paused.value)
    }

    @Test fun withoutPositionNoDistance() {
        val r = runner().apply { home = null }
        r.handle("$now\n-12|0.3|2040|CQ K1ABC FN42\n")
        assertNull(r.messages.value.single().distanceKm)
        assertNull(r.stations.value.single().bearing)
    }
}
