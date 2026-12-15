// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Engine record (as built by jni.cpp mpt1327Poll) -> statistics. */
class Mpt1327RunnerTest {
    private fun record(locked: Int, channel: Int, sys: Int, messages: List<Long> = List(14) { it * 10L }) =
        (listOf<Any>(locked, channel, sys, 12L, 3456L, 7L, 1500L, 210L) + messages).joinToString("\u001f")

    @Test fun parsesStatsAndMessageCounts() {
        val r = Mpt1327Runner(CoroutineScope(Dispatchers.Unconfined))
        r.handle(record(1, 1, 0x2B5C))
        val st = r.stats.value
        assertTrue(st.locked)
        assertEquals(Mpt1327Channel.CONTROL, st.channel)
        assertEquals(0x2B5C, st.sys)
        assertEquals(12L, st.syncs); assertEquals(3456L, st.good); assertEquals(7L, st.bad)
        assertEquals(1500L, st.systemCodewords); assertEquals(210L, st.dataCodewords)
        assertEquals(Mpt1327Message.entries.size, st.messages.size)
        assertEquals(10L, st.messages[Mpt1327Message.ALOHA.ordinal])
        assertEquals(130L, st.messages[Mpt1327Message.SPARE.ordinal])
    }

    @Test fun noSystemCodeAndTrafficChannel() {
        val r = Mpt1327Runner(CoroutineScope(Dispatchers.Unconfined))
        r.handle(record(0, 2, -1))
        assertFalse(r.stats.value.locked)
        assertEquals(Mpt1327Channel.TRAFFIC, r.stats.value.channel)
        assertNull(r.stats.value.sys)
        r.handle(record(0, 7, 0x8000))                    // out of range: not shown
        assertEquals(Mpt1327Channel.NONE, r.stats.value.channel)
        assertNull(r.stats.value.sys)
    }

    @Test fun shortOrBrokenRecordKeepsTheLastState() {
        val r = Mpt1327Runner(CoroutineScope(Dispatchers.Unconfined))
        r.handle(record(1, 1, 99))
        r.handle("1\u001f1\u001f5")
        r.handle("")
        assertEquals(99, r.stats.value.sys)
        r.handle(record(1, 1, 99).replace("3456", "x"))  // a field that is no number counts as 0
        assertEquals(0L, r.stats.value.good)
    }
}
