// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stored orbital elements (D1): the bundled set is the base and the last download lies over it,
 * the file is replaced in one step, and nothing but the satellite screen asks for a download.
 */
class TleStoreTest {
    private val bundled = File("src/main/assets/tle.txt").readText()
    private val all = Tle.parseAll(bundled)

    /** The same elements with the epoch day moved, line checksum written anew (the parser checks it). */
    private fun moved(t: Tle, days: Int): String {
        val day = t.line1.substring(20, 23).toInt() + days
        val l1 = "${t.line1.substring(0, 20)}${"%03d".format(day)}${t.line1.substring(23, 68)}"
        val sum = l1.sumOf { c -> if (c.isDigit()) c - '0' else if (c == '-') 1 else 0 } % 10
        return "${t.name}\n$l1$sum\n${t.line2}\n"
    }

    @Test fun withoutStoredFileTheBundledSetIsUsed() {
        val keys = mergeTles(bundled, null).keys
        assertEquals(all.map { it.catalog }.toSet(), keys)
        // the app's own satellites all have bundled elements (the catalogue's: SatCatalogTest)
        assertTrue(BUILT_IN_SATELLITES.all { it.catalog in keys })
    }

    @Test fun satelliteMissingInTheStoredFileComesFromTheBundledSet() {
        // a download made by an older version that knew one satellite less
        val stored = all.drop(1).joinToString("") { moved(it, 2) }
        val merged = mergeTles(bundled, stored)
        assertEquals(all.map { it.catalog }.toSet(), merged.keys)
        assertEquals(all[0].line1, merged[all[0].catalog]!!.line1)
        for (t in all.drop(1)) assertEquals(t.epochJd + 2, merged[t.catalog]!!.epochJd, 1e-6)
    }

    @Test fun newerEpochWins() {
        // stored elements older than the ones a later app version brings along
        val merged = mergeTles(bundled, all.joinToString("") { moved(it, -30) })
        for (t in all) assertEquals(t.epochJd, merged[t.catalog]!!.epochJd, 1e-6)
    }

    @Test fun emptyOrBrokenStoredFileLeavesTheBundledSet() {
        assertEquals(all.size, mergeTles(bundled, "").size)
        assertEquals(all.size, mergeTles(bundled, "NOAA 15\n1 25338U 98030A   263").size)
    }

    @Test fun fileIsReplacedInOneStep() {
        val dir = File("build/tmp/tleStoreTest").apply { deleteRecursively(); mkdirs() }
        val f = File(dir, "tle.txt").apply { writeText("old") }
        writeAtomic(f, "new")
        assertEquals("new", f.readText())
        assertFalse(File(dir, "tle.txt.tmp").exists())
        assertEquals(listOf("tle.txt"), dir.list()!!.toList())
    }

    /** No request at app start: only the satellite screen (opening it, "Abgleichen") and a satellite program of the auto recorder start a download. */
    @Test fun onlyTheSatelliteScreenAndTheRecorderAskForADownload() {
        val src = File("src/main/java/app/pocketspectra")
        val callers = src.walkTopDown().filter { it.extension == "kt" && Regex("""\.syncIfNeeded\(""").containsMatchIn(it.readText()) }
            .map { it.relativeTo(src).path }.toList().sorted()
        assertEquals(listOf("sdr/AutoRecorder.kt", "ui/SatelliteScreen.kt"), callers)
        val load = File(src, "sdr/AutoRecorder.kt").readText().substringAfter("fun load()").substringBefore("private fun save(")
        assertFalse(load.contains("refreshOrbits("))
        val init = File(src, "sdr/Radio.kt").readText()
        assertTrue(init.contains("satellites = SatelliteStore(app, scope)"))
    }
}
