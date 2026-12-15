// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which provider the own-position button asks for one current position, with the coarse
 * permission only: Android 9-11 can use the network provider only (GPS needs the fine
 * permission), Android 12+ fused, then network, then GPS.
 */
class ProviderOrderTest {
    private val all = listOf("passive", "gps", "network", "fused")

    @Test fun android9To11UseTheNetworkProviderOnly() {
        for (sdk in 28..30) assertEquals(listOf("network"), providerOrder(sdk, all))
    }

    @Test fun android9To11WithoutNetworkLocationGetNone() {
        // phones without a network location provider (no Google services): no fresh fix, only the message
        assertEquals(emptyList<String>(), providerOrder(29, listOf("passive", "gps")))
    }

    @Test fun android12UsesFusedThenNetworkThenGps() {
        assertEquals(listOf("fused", "network", "gps"), providerOrder(31, all))
        assertEquals(listOf("network", "gps"), providerOrder(34, listOf("gps", "network")))
        assertEquals(listOf("gps"), providerOrder(34, listOf("gps", "passive")))
    }

    @Test fun nothingEnabledNothingToAsk() {
        assertEquals(emptyList<String>(), providerOrder(34, emptyList()))
    }
}
