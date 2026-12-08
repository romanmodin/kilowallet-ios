package com.kilombino.kilowallet.app
import com.kilombino.kilowallet.core.jam.JoinMarket
import kotlin.test.*
class PublisherJamWatchOwnerTest {
    private val a = JoinMarket.Export("mainnet", (0..4).map { "synthetic-a-$it" }, emptyList())
    @Test fun replacingAnImportDoesNotReadThePriorWalletOrUnownedCache() {
        val stored = mutableMapOf("JAM" to "old unowned list", jamWatchOwner(a) to "list A", "wallet-existing" to "hot list")
        val b = a.copy(xpubs = a.xpubs.toMutableList().apply { this[4] = "synthetic-b-4" })
        assertNull(stored[jamWatchOwner(b)])
        stored[jamWatchOwner(b)] = "list B"
        assertEquals("list A", stored[jamWatchOwner(a)])
        assertEquals("hot list", stored["wallet-existing"])
        assertEquals("list B", stored.toMap()[jamWatchOwner(b.copy())])
    }
    @Test fun networkAndJarOrderDistinguishWalletsButBondRefreshDoesNot() {
        assertNotEquals(jamWatchOwner(a),jamWatchOwner(a.copy(network="regtest")))
        assertNotEquals(jamWatchOwner(a),jamWatchOwner(a.copy(xpubs=a.xpubs.reversed())))
        assertEquals(jamWatchOwner(a),jamWatchOwner(a.copy(bonds=listOf(JoinMarket.Bond(82,1793491200)))))
    }
}
