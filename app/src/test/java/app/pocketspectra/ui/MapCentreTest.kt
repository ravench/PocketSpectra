// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.data.OwnFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The own-position button on the maps, as in other map apps: the map moves at once to the last
 * known position, then once more to a current position (one request, only where there is a
 * location service and it is on). Without any position it says where to enter one.
 */
class MapCentreTest {
    private val last = OwnFix(48.14, 11.58, 1200f)
    private val stored = OwnFix(52.52, 13.40)

    @Test fun centresAtOnceOnTheLastKnownAndAsksForACurrentPosition() {
        assertEquals(CentrePlan(last, request = true, hint = MapHint.NONE), planTap(service = true, enabled = true, immediate = last))
    }

    @Test fun withoutAnyPositionStillAsksAndMovesWhenTheFixArrives() {
        assertEquals(CentrePlan(null, request = true, hint = MapHint.NONE), planTap(service = true, enabled = true, immediate = null))
        assertEquals(MapHint.NONE, hintAfterRequest(OwnFix(47.0, 8.0, 30f), hadImmediate = false))
    }

    @Test fun noCurrentFixLeavesTheLastKnownWithAMessage() {
        assertEquals(MapHint.NO_FIX_LAST, hintAfterRequest(null, hadImmediate = true))
        assertEquals(MapHint.NO_POSITION, hintAfterRequest(null, hadImmediate = false))
    }

    @Test fun locationSwitchedOffAsksNothingAndSaysSo() {
        assertEquals(CentrePlan(stored, request = false, hint = MapHint.OFF_LAST), planTap(service = true, enabled = false, immediate = stored))
        assertEquals(CentrePlan(null, request = false, hint = MapHint.OFF_NONE), planTap(service = true, enabled = false, immediate = null))
    }

    @Test fun permissionRefusedFallsBackToTheStoredPosition() {
        assertEquals(CentrePlan(stored, request = false, hint = MapHint.DENIED_LAST), planDenied(stored))
        // the message says where to allow it (also after "don't ask again", when no dialog comes)
        assertEquals(CentrePlan(null, request = false, hint = MapHint.DENIED_NONE), planDenied(null))
    }

    @Test fun linuxUsesTheEnteredPositionOnly() {
        // no location service: no request, no "switched off" message
        assertEquals(CentrePlan(stored, request = false, hint = MapHint.NONE), planTap(service = false, enabled = false, immediate = stored))
        assertEquals(CentrePlan(null, request = false, hint = MapHint.NO_POSITION), planTap(service = false, enabled = false, immediate = null))
    }

    @Test fun aRunningRequestShowsAsPending() {
        val r = CentreRequest()
        assertFalse(r.pending)
        val t = r.start(gestures = 0)
        assertTrue(r.pending)
        assertEquals(Arrival.MOVE, r.arrive(t, gestures = 0))
        assertFalse(r.pending)
    }

    @Test fun aSecondTapCancelsTheFirstRequest() {
        val r = CentreRequest()
        var cancelled = 0
        val first = r.start(gestures = 0)
        r.attach(first) { cancelled++ }
        val second = r.start(gestures = 0)
        assertEquals("the platform request of the first tap is cancelled", 1, cancelled)
        assertNull("a late answer to the first tap does nothing", r.arrive(first, gestures = 0))
        assertTrue(r.pending)
        assertEquals(Arrival.MOVE, r.arrive(second, gestures = 0))
    }

    @Test fun nothingHappensAfterCancel() {
        // leaving the screen cancels: no map move, no message, no dot
        val r = CentreRequest()
        var cancelled = 0
        val t = r.start(gestures = 0)
        r.attach(t) { cancelled++ }
        r.cancel()
        assertEquals(1, cancelled)
        assertFalse(r.pending)
        assertNull(r.arrive(t, gestures = 0))
        // a cancel that comes in after the request was replaced is run at once
        r.attach(t) { cancelled++ }
        assertEquals(2, cancelled)
    }

    @Test fun aLateFixAfterTheUserMovedTheMapOnlyMovesTheDot() {
        val r = CentreRequest()
        val t = r.start(gestures = 4)
        assertEquals(Arrival.DOT_ONLY, r.arrive(t, gestures = 5))
    }

    @Test fun theDotIsDrawnForFiveMinutes() {
        val f = OwnFix(47.0, 8.0, 50f, time = 1_000_000L)
        assertTrue(ownFixFresh(f, 1_000_000L + OWN_FIX_MAX_AGE_MS))
        assertFalse(ownFixFresh(f, 1_000_000L + OWN_FIX_MAX_AGE_MS + 1))
        assertEquals(5 * 60_000L, OWN_FIX_MAX_AGE_MS)
    }
}
