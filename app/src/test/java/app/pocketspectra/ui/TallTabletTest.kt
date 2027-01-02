// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which windows get the layout of a tablet held upright. */
class TallTabletTest {
    @Test fun uprightTabletsOnly() {
        assertTrue(tallTablet(800, 1280)); assertTrue(tallTablet(600, 960)); assertTrue(tallTablet(1024, 1366))
        assertFalse("sideways", tallTablet(1280, 800))
        assertFalse("phone", tallTablet(412, 915))
        assertFalse("half of a split screen", tallTablet(640, 700))
    }

    @Test fun twoColumnsWhereEachIsAsWideAsAPhone() {
        assertEquals(2, listColumns(800, 1280)); assertEquals(1, listColumns(600, 960))
        assertEquals(1, listColumns(1280, 800)); assertEquals(1, listColumns(360, 780))
    }
}
