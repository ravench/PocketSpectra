// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** Television state (jni.cpp tvStatus) -> [TvStats]; nothing to keep before a picture came. */
class TvRunnerTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "tvtest-none")
    private val r = TvRunner(dir, CoroutineScope(Dispatchers.Unconfined))

    @Test fun stateFields() {
        r.handle(intArrayOf(525, 1, 2, 0, 1, 185, 77, 4_500_000, -12_300, 0))
        assertEquals(
            TvStats(lines = 525, picture = true, colour = TvColour.NTSC, interlaced = false, inverted = true, snrDb = 18.5f, pictures = 77, soundHz = 4_500_000, offsetHz = -12_300, fm = false),
            r.stats.value,
        )
    }

    @Test fun aShortOrUnknownRecordChangesNothing() {
        r.handle(intArrayOf(625, 1))
        assertEquals(TvStats(), r.stats.value)
        r.handle(intArrayOf(625, 1, 9, 0, 0, 0, 0, 0, 0, 1))
        assertEquals(TvColour.NONE, r.stats.value.colour)
    }

    @Test fun noPictureNothingKept() {
        assertNull(r.keep(1_280_000_000))
        assertEquals(false, dir.exists())
    }

    /** The same numbers as in atv_rx.h, where the receiver expects the vision carrier. */
    @Test fun carrierPlaceAsInTheEngine() {
        val h = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app/src/main/cpp/atv_rx.h") }.first { it.exists() }.readText()
        fun k(n: String) = Regex("$n = (\\d+)").find(h)!!.groupValues[1].toLong()
        assertEquals(k("kWideRate"), TvRunner.RATE_WIDE.toLong())
        assertEquals(k("kAmBelowHz"), TvRunner.amBelow(true))
        assertEquals(k("kAmBelowNarrowHz"), TvRunner.amBelow(false))
    }
}
