// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.ui.choiceHint
import app.pocketspectra.ui.notPlayedLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The choice in Digitale Sprache (D-13, D-14, D-15): Auto and the standards, what the engine is told,
 * stored names (also the former NXDN48/NXDN96 and Auto Recorder steps), what the engine found,
 * the line for a mode whose speech is not played, and the call list when the mode changes.
 */
class VoiceChoiceTest {
    @Test fun choicesAndTheirMasks() {
        assertEquals(listOf("Auto", "DMR", "dPMR", "NXDN", "D-STAR", "YSF", "M17", "P25", "TETRA"), VoiceChoice.entries.map { it.label })
        assertEquals(VoiceMode.entries, VoiceChoice.AUTO.modes)
        // every mode, plus the recognition of TETRA, Tetrapol and P25, plus analogue FM (D-15: Auto only)
        assertEquals(0x1FF or VoiceChoice.NETWORKS or VoiceChoice.FM, VoiceChoice.AUTO.mask)
        assertEquals(1 shl 9, VoiceChoice.NETWORKS)
        assertEquals(1 shl 10, VoiceChoice.FM)
        assertEquals(0, VoiceChoice.NXDN.mask and VoiceChoice.FM)
        assertEquals(1 shl VoiceMode.NXDN48.ordinal or (1 shl VoiceMode.NXDN96.ordinal), VoiceChoice.NXDN.mask)
        for (c in VoiceChoice.entries.filter { it != VoiceChoice.AUTO && it != VoiceChoice.NXDN }) {
            assertFalse(c.detects)
            assertEquals("${c.label}: one decoder, no automatic choice", 0, c.mask)
            assertEquals(c.label, c.modes.single().label)
        }
        assertTrue(VoiceChoice.AUTO.detects && VoiceChoice.NXDN.detects)
        // the engine's order (voice_auto.h Kind) is the mode order
        assertEquals(listOf("DMR", "DPMR", "NXDN48", "NXDN96", "DSTAR", "YSF", "M17", "P25", "TETRA"), VoiceMode.entries.map { it.name })
        assertNotNull(choiceHint(VoiceChoice.AUTO))
        assertNotNull(choiceHint(VoiceChoice.NXDN))
        assertNull(choiceHint(VoiceChoice.DMR))
    }

    @Test fun storedNamesStillWork() {
        for (m in VoiceMode.entries) assertEquals(m.name, VoiceChoice.of(m.name), VoiceChoice.of(m))
        assertEquals(VoiceChoice.NXDN, VoiceChoice.of("NXDN48"))
        assertEquals(VoiceChoice.NXDN, VoiceChoice.of("NXDN96"))
        assertEquals(VoiceChoice.AUTO, VoiceChoice.of("AUTO"))
        assertEquals(VoiceChoice.NXDN, VoiceChoice.of("NXDN"))
        assertNull(VoiceChoice.of("TETRAPOL"))
        assertNull(VoiceChoice.of(null))
        // Auto Recorder steps keep what they stored; a new one runs with Auto
        val old = RecStep(Function.DIGIVOICE, 438_412_500, mode = "NXDN96")
        assertEquals(VoiceChoice.NXDN, old.voiceChoice)
        assertEquals("NXDN96", old.voiceLabel)
        assertEquals("Auto", RecStep(Function.DIGIVOICE, 438_412_500, mode = "AUTO").voiceLabel)
        assertEquals(VoiceChoice.M17, RecStep(Function.DIGIVOICE, 438_412_500, mode = "M17").voiceChoice)
        assertNull(RecStep(Function.FT8, 7_074_000, mode = "AUTO").voiceChoice)
    }

    @Test fun whatTheEngineFound() {
        // [mode + 1, system + 1, DMO bursts/s, ms since the last DMO burst]
        assertEquals(VoiceFound(null, null), VoiceFound.parse(FloatArray(8)))
        assertEquals(VoiceFound(VoiceMode.DMR, null), VoiceFound.parse(floatArrayOf(1f, 0f, 0f, -1f)))
        assertEquals(VoiceFound(VoiceMode.M17, null), VoiceFound.parse(floatArrayOf(7f, 2f, 0f, -1f)))  // a mode wins over a system
        assertEquals(VoiceFound(VoiceMode.P25, null), VoiceFound.parse(floatArrayOf(8f, 4f, 0f, -1f)))  // P25 voice, not only its network
        assertEquals(VoiceFound(VoiceMode.TETRA, null), VoiceFound.parse(floatArrayOf(9f, 1f, 0f, -1f)))
        assertEquals(VoiceFound(null, VoiceSystem.TETRA), VoiceFound.parse(floatArrayOf(0f, 1f, 3f, 200f)))  // activity only for DMO
        assertEquals(VoiceFound(null, VoiceSystem.TETRA_DMO, 17.5f, 1200), VoiceFound.parse(floatArrayOf(0f, 2f, 17.5f, 1200f)))
        assertEquals(VoiceFound(null, VoiceSystem.P25), VoiceFound.parse(floatArrayOf(0f, 4f, 0f, -1f)))
        assertEquals(VoiceFound(null, null), VoiceFound.parse(floatArrayOf(99f, 99f, 0f, -1f)))
        assertEquals(VoiceFound(null, null), VoiceFound.parse(null))
        // D-15: analogue FM, only while neither a mode nor a system was found; the former 4 values: none
        assertEquals(VoiceFound(null, null, fm = true), VoiceFound.parse(floatArrayOf(0f, 0f, 0f, -1f, 1f)))
        assertEquals(VoiceFound(VoiceMode.DMR, null), VoiceFound.parse(floatArrayOf(1f, 0f, 0f, -1f, 1f)))
        assertEquals(VoiceFound(null, VoiceSystem.P25), VoiceFound.parse(floatArrayOf(0f, 4f, 0f, -1f, 1f)))
        assertEquals(VoiceFound(null, null), VoiceFound.parse(floatArrayOf(0f, 0f, 0f, -1f)))
        assertEquals("FM (analog)", fmLabel())
        // TETRA: amateur radio in 430-440 MHz, a network elsewhere; DMO has no network display
        assertEquals("TETRA · Amateurfunk-Band", VoiceSystem.TETRA.title(438_112_500))
        assertEquals("TETRA-Netz", VoiceSystem.TETRA.title(392_512_500))
        assertEquals("TETRA-Netz", VoiceSystem.TETRA.title(440_000_001))
        assertEquals(Function.TETRA, VoiceSystem.TETRA.function)
        assertNull(VoiceSystem.TETRA_DMO.function)
        assertEquals(Function.TETRAPOL, VoiceSystem.TETRAPOL.function)
        assertEquals(Function.P25, VoiceSystem.P25.function)
    }

    @Test fun notPlayedLineFollowsTheSpeechFlag() {
        // a single mode: its own flag
        for (m in VoiceMode.entries) {
            val line = notPlayedLine(VoiceChoice.of(m), null, m)
            if (m.speech) assertNull(m.label, line) else assertEquals("Sprache bei ${m.label} wird noch nicht wiedergegeben.", line)
        }
        // Auto: the mode found, nothing while it searches or found a system
        assertNull(notPlayedLine(VoiceChoice.AUTO, VoiceFound(null, null), VoiceMode.DSTAR))
        assertNull(notPlayedLine(VoiceChoice.AUTO, VoiceFound(null, VoiceSystem.TETRA), VoiceMode.DMR))
        assertNull(notPlayedLine(VoiceChoice.AUTO, VoiceFound(VoiceMode.DMR, null), VoiceMode.DMR))
        val silent = VoiceMode.entries.filter { !it.speech }
        for (m in silent) assertEquals("Sprache bei ${m.label} wird noch nicht wiedergegeben.", notPlayedLine(VoiceChoice.AUTO, VoiceFound(m, null), m))
    }

    @Test fun anotherModeEndsTheCallsOfTheOthers() {
        val r = DigitalVoiceRunner(CoroutineScope(Dispatchers.Unconfined))
        r.freq = 438_000_000
        r.handle("D|V|1|0|0|0|1", now = 1000)
        assertTrue(r.calls.value.single().running)
        var seen: VoiceFound? = null
        var other: Boolean? = null
        r.onFound = { f, o -> seen = f; other = o }
        r.found(VoiceFound(VoiceMode.DMR, null), now = 1500)
        assertTrue("the same mode keeps its call", r.calls.value.single().running)
        r.found(VoiceFound(VoiceMode.M17, null), now = 2000)
        assertFalse(r.calls.value.single().running)
        assertEquals(2000L, r.calls.value.single().end)
        assertEquals(VoiceFound(VoiceMode.M17, null), seen)
        seen = null
        r.found(VoiceFound(VoiceMode.M17, null), now = 2100)
        assertNull("no change, no call", seen)
        // FM starts and ends: told, the calls stay as they are; only FM changing is not another mode
        r.found(VoiceFound(null, null), now = 2120)
        assertEquals("M17 let go: another mode", true, other)
        r.found(VoiceFound(null, null, fm = true), now = 2150)
        assertEquals(true, seen?.fm)
        assertEquals("only FM started: the filter stays", false, other)
        seen = null
        r.found(VoiceFound(null, VoiceSystem.TETRA_DMO, 12f, 100), now = 2200)
        assertEquals(VoiceSystem.TETRA_DMO, seen?.system)
        seen = null
        r.found(VoiceFound(null, VoiceSystem.TETRA_DMO, 13f, 300), now = 2400)
        assertNull("only the activity changed", seen)
        assertEquals(13f, r.found.value?.dmoPerSecond)
        // NXDN records name their rate: NXDN96 found while the mode is NXDN48
        r.handle("N|V|5|1234|56|1|0|0|4800", now = 3000)
        assertEquals(VoiceMode.NXDN96, r.calls.value.first().mode)
        r.handle("N|E|5|1234|56|1|0|0|4800", now = 3500)
        r.handle("N|V|5|1234|56|1|0|0|2400", now = 4000)
        assertEquals(VoiceMode.NXDN48, r.calls.value.first().mode)
    }
}
