// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.data.Demod
import app.pocketspectra.i18n.I18n
import app.pocketspectra.sdr.FaxStations
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.RttyStations
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Small display rules of the analog spectrum, the ADS-B radar, the sky plot and the developer panel. */
class SmallUiFixesTest {
    @After fun german() = I18n.setForTest("de", emptyMap())

    /** SSB passes 100 Hz to 100 Hz + width beside the dial: the marked band lies there, not around the dial. */
    @Test fun ssbBandIsMarkedBesideTheDial() {
        assertEquals(1_450, passbandOffsetHz(Demod.USB, 2_700))
        assertEquals(-1_450, passbandOffsetHz(Demod.LSB, 2_700))
        // the marked band starts 100 Hz from the dial on the sideband's side
        assertEquals(SSB_LOW_HZ, passbandOffsetHz(Demod.USB, 2_700) - 2_700 / 2)
        assertEquals(-SSB_LOW_HZ, passbandOffsetHz(Demod.LSB, 2_700) + 2_700 / 2)
        for (d in Demod.entries - setOf(Demod.USB, Demod.LSB)) assertEquals(d.name, 0, passbandOffsetHz(d, 10_000))
    }

    /** AFC left on in NFM does not pull a tap to the peak in the modes that show no AFC switch. */
    @Test fun tapSnapsOnlyWhereAfcIsOffered() {
        for (d in Demod.entries) {
            assertFalse(d.name, tapSnaps(false, d))
            assertEquals(d.name, d in AFC_DEMODS, tapSnaps(true, d))
        }
        assertFalse(tapSnaps(true, Demod.USB))
        assertFalse(tapSnaps(true, Demod.LSB))
        assertFalse(tapSnaps(true, Demod.WFM))
        assertTrue(tapSnaps(true, Demod.NFM))
    }

    /** Rings at a quarter of the range each: 25 km gave "6 km" and "18 km". */
    @Test fun radarRingsAreNotCutToWholeKilometres() {
        I18n.setForTest("de", emptyMap())
        assertEquals(listOf("6,25 km", "12,5 km", "18,75 km", "25 km"), (1..4).map { ringLabel(25, it) })
        assertEquals(listOf("12,5 km", "25 km", "37,5 km", "50 km"), (1..4).map { ringLabel(50, it) })
        assertEquals(listOf("100 km", "200 km", "300 km", "400 km"), (1..4).map { ringLabel(400, it) })
        I18n.setForTest("en", emptyMap())
        assertEquals("6.25 km", ringLabel(25, 1))
    }

    /** The horizon circle leaves room for the compass letters, whatever the screen density. */
    @Test fun skyPlotKeepsItsLabelsInside() {
        for (density in listOf(1f, 2f, 3.5f)) {
            val side = 280 * density
            val labelW = 9 * density
            val labelH = 14 * density
            val gap = 2 * density
            val r = skyPlotRadius(side, side, labelW, labelH, gap)
            // east label: from r + gap to r + gap + width, inside the canvas
            assertTrue(side / 2 + r + gap + labelW <= side)
            // north label: its top is at centre - r - gap - height
            assertTrue(side / 2 - r - gap - labelH >= 0)
            assertTrue(r > side / 3)
        }
    }

    /** The developer panel shows the dial: fax and RTTY receive in USB below the frequency they show. */
    @Test fun developerPanelShowsTheDial() {
        assertEquals(FaxStations.dialHz(7_880_000L), dialOf(Function.FAX, 7_880_000L))
        assertEquals(7_880_000L - 1_900L, dialOf(Function.FAX, 7_880_000L))
        assertEquals(RttyStations.dialHz(10_100_800L), dialOf(Function.RTTY, 10_100_800L))
        assertTrue(dialOf(Function.RTTY, 10_100_800L)!! < 10_100_800L)
        assertEquals(14_070_000L, dialOf(Function.PSK, 14_071_000L))
        assertEquals(14_070_000L, dialOf(Function.OLIVIA, 14_071_000L))
        assertEquals(14_070_000L, dialOf(Function.HELL, 14_071_000L))
        assertEquals(14_070_000L, dialOf(Function.MFSK, 14_071_000L))
        assertEquals(14_070_000L, dialOf(Function.DOMINO, 14_071_000L))
        assertEquals(14_108_500L, dialOf(Function.MT63, 14_110_000L))
        assertEquals(517_000L, dialOf(Function.NAVTEX, 518_000L))
        assertEquals(14_074_000L, dialOf(Function.FT8, 14_074_000L))
        assertEquals(null, dialOf(Function.FAX, null))
    }
}
