// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Test

/** FreeDV in the radio (D-17): what the engine's state line becomes. */
class FreedvStateTest {
    @Test fun modeSnrAndText() {
        val on = FreedvState(on = true)
        assertEquals(on, on.with(""))
        assertEquals(FreedvState(true, "700D", 7, "ON99XX TEST"), on.with("2|7|ON99XX TEST"))
        assertEquals(FreedvState(true, "1600", -2, ""), on.with("0|-2|"))
        assertEquals(FreedvState(true, "RADE V2", 12, ""), on.with("5|12|"))
        assertEquals("a text may hold the separator", "A|B", on.with("3|4|A|B").text)
        assertEquals("the signal went: nothing stays", on, on.with("2|7|ON99XX").with(""))
        assertEquals(on, on.with("9|1|X"))
        assertEquals(on, on.with("Unsinn"))
    }
}
