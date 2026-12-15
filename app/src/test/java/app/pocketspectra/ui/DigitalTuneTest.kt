// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Spectrum of a digital decoder: a tap on a signal puts the dial the mode's offset below it
 * (SSB decoders hear the signal above the dial), a drag moves the dial by the dragged amount only.
 */
class DigitalTuneTest {
    private val offsets = listOf(0, 1_500, -1_500)

    @Test fun tapPutsTheDialTheOffsetBelowTheSignal() {
        for (off in offsets) assertEquals(14_074_000L - off, tapDialHz(14_074_000L, off))
    }

    @Test fun dragMovesTheDialByTheDraggedAmountOnly() {
        for (off in offsets) {
            // the dial a tap gave, then three drag events of 100 Hz: 300 Hz in all, whatever the offset
            var dial = tapDialHz(14_074_000L, off)
            val start = dial
            repeat(3) { dial = dragDialHz(dial, 100L) }
            assertEquals(start + 300L, dial)
            assertEquals(start - 250L, dragDialHz(start, -250L))
        }
    }
}
