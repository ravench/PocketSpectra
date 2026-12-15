// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** Issue #58: the details cache is pruned, photo addresses only from known https hosts. */
class AircraftCacheTest {
    @Test fun photoHosts() {
        val ok = "https://www.airport-data.com/images/aircraft/001/234/001234567.jpg"
        assertEquals(ok, photoUrlOk(ok))
        assertNull("plain http", photoUrlOk("http://www.airport-data.com/x.jpg"))
        assertNull("other host", photoUrlOk("https://evil.example/x.jpg"))
        assertNull("look-alike host", photoUrlOk("https://airport-data.com.evil.example/x.jpg"))
        assertNull("no address", photoUrlOk("not a url"))
    }

    @Test fun cachePruned() {
        val dir = File(System.getProperty("java.io.tmpdir"), "acdb-" + System.nanoTime()).apply { mkdirs() }
        try {
            val now = 1_000_000_000_000L
            File(dir, "old.json").apply { writeText("{}"); setLastModified(now - 91L * 24 * 3600 * 1000) }
            File(dir, "new.json").apply { writeText("{}"); setLastModified(now - 1000) }
            pruneCache(dir, now)
            assertEquals(listOf("new.json"), dir.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }
}
