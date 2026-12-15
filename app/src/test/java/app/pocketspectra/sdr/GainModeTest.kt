// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Test

/** Who regulates gain "Automatisch": the app (default) or the stick. */
class GainModeTest {
    /** Each position runs itself; a tuner without AGC always gets the app. */
    @Test
    fun effective() {
        for (m in GainMode.entries) assertEquals(m, GainMode.effective(m))
        for (m in GainMode.entries) assertEquals(GainMode.APP, GainMode.effective(m, stickAgc = false))
    }

    /** FC0012 and FC2580 have no AGC in the bundled librtlsdr (their gain-mode call does nothing). */
    @Test
    fun tunersWithoutAgc() {
        for (t in listOf("R820T", "R828D", "E4000", "FC0013")) assertEquals(t, true, GainMode.stickAgc("Generic RTL2832U, Tuner $t"))
        for (t in listOf("FC0012", "FC2580")) assertEquals(t, false, GainMode.stickAgc("Generic RTL2832U, Tuner $t"))
        assertEquals(true, GainMode.stickAgc("rtl_tcp 10.0.0.2:1234, Tuner R820T"))
    }

    /** Stored names; nothing stored, anything unknown and the former per-function "AUTO" are the app. */
    @Test
    fun parse() {
        for (m in GainMode.entries) assertEquals(m, GainMode.parse(m.name))
        for (n in listOf(null, "AUTO", "SOMETHING")) assertEquals(GainMode.APP, GainMode.parse(n))
    }
}
