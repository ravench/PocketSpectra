// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.desktop

import app.pocketspectra.data.Demod
import app.pocketspectra.sdr.GainMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CliTest {
    @Test
    fun frequencies() {
        assertEquals(147_325_000L, Cli.parseFreq("147.325M"))
        assertEquals(433_920_000L, Cli.parseFreq("433.92m"))
        assertEquals(145_800_000L, Cli.parseFreq("145800k"))
        assertEquals(1_090_000_000L, Cli.parseFreq("1.09G"))
        assertEquals(100_600_000L, Cli.parseFreq("100.6"))        // plain number below 100 000: MHz
        assertEquals(161_975_000L, Cli.parseFreq("161975000"))
        assertEquals(1_090_000_000L, Cli.parseFreq("1090MHz"))
        assertNull(Cli.parseFreq("abc"))
        assertNull(Cli.parseFreq("-5M"))
    }

    @Test
    fun autorecSteps() {
        val s = Cli.parseSteps("adsb:10,pager@466.075M:5,radio@100.6M:3")
        assertEquals(3, s.size)
        assertEquals(app.pocketspectra.sdr.RecStep(app.pocketspectra.sdr.Function.ADSB, null, null, 10), s[0])
        assertEquals(466_075_000L, s[1].freq)
        assertEquals(Demod.WFM, s[2].demod)
        assertFailsWith<Cli.CliError> { Cli.parseSteps("adsb") }
        assertFailsWith<Cli.CliError> { Cli.parseSteps("gibtsnicht:5") }
        assertFailsWith<Cli.CliError> { Cli.parseSteps("pager@abc:5") }
    }

    private fun check(vararg a: String) = Cli.check(Cli.parse(a.toList()))

    @Test
    fun optionsAreCheckedBeforeAnyIsApplied() {
        val c = check("radio", "--gain", "38.6", "--gain-control", "stick", "--server", "[::1]:1235", "--demod", "nfm", "--freq", "145.5M")
        assertEquals(386, c.gain)
        assertEquals(GainMode.STICK, c.gainMode)
        assertEquals("[::1]" to 1235, c.server)
        assertEquals(Demod.NFM, c.demod)
        assertEquals(145_500_000L, c.freq)
        assertEquals("host" to 1234, check("pager", "--server", "host").server)
        // a wrong option after --gain or --server: check() fails, so run() never applies them
        assertFailsWith<Cli.CliError> { check("pager", "--gain", "30", "--gain-control", "x") }
        assertFailsWith<Cli.CliError> { check("pager", "--server", "host", "--secs", "x") }
        assertFailsWith<Cli.CliError> { check("radio", "--gain", "auto", "--demod", "xyz") }
        assertFailsWith<Cli.CliError> { check("pager", "--server", "host", "--file", "rec.cu8", "--rate", "960000") }
        assertFailsWith<Cli.CliError> { check("fax", "--gain", "30", "--file", "rec.cu8", "--center", "1M", "--rate", "960000") }
        assertFailsWith<Cli.CliError> { check("dcf77", "--gain", "30") }
        assertFailsWith<Cli.CliError> { Cli.parse(listOf("pager", "--nope")) }
    }

    private enum class Kind { A, B }
    private data class Inner(val x: Int, val k: Kind)
    private data class Item(val name: String?, val f: Float, val list: List<Inner>, val map: Map<String, Any?>)

    @Test
    fun json() {
        assertEquals("\"a\\\"b\\nc\"", Cli.Json.str("a\"b\nc"))
        assertEquals("[1,2]", Cli.Json.of(listOf(1, 2)))
        assertEquals("null", Cli.Json.of(Float.NaN))
        // app data classes (package app.pocketspectra) become objects with their fields
        val s = Cli.Json.of(Item(null, 1.5f, listOf(Inner(3, Kind.B)), mapOf("k" to true)))
        assertEquals("{\"name\":null,\"f\":1.5,\"list\":[{\"x\":3,\"k\":\"B\"}],\"map\":{\"k\":true}}", s)
    }
}
