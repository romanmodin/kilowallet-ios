package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.ln.*
import kotlin.test.*

class InstallMovedNodeTest {
    private val wallet = "data/chain/bitcoin/mainnet/wallet.db"
    private val channels = "data/graph/mainnet/channel.db"
    private val archive = listOf(wallet to byteArrayOf(1), channels to byteArrayOf(2),
        LnMove.PASSWORD_ENTRY to "synthetic".encodeToByteArray(), LnMove.BIRTHDAY_ENTRY to "77".encodeToByteArray())
    private val staged = mutableMapOf<String, ByteArray>()
    private val destination = mutableMapOf<String, ByteArray>()
    private var stores = 0
    private var starts = 0
    private fun runMove(items: List<Pair<String,ByteArray>> = archive, mismatch: Boolean = false,
                        rejectKey: Boolean = false, lateArrival: Boolean = false): Long =
        installMovedNode(items, { destination.isNotEmpty() }, { starts++; "stage" },
            { p,b -> staged[p]=b }, { p -> if (mismatch) null else staged[p] },
            { if (rejectKey) error("existing password"); stores++ },
            { if (lateArrival) destination["original"] = byteArrayOf(9)
              check(destination.isEmpty()); destination.putAll(staged) }, { staged.clear() })
    @Test fun existingNodeNeverStagesOrTouchesPassword() {
        destination["original"]=byteArrayOf(9)
        assertFails { runMove() }; assertEquals(0, starts); assertEquals(0, stores)
        assertContentEquals(byteArrayOf(9), destination["original"])
    }
    @Test fun readbackFailureLeavesDestinationAndPasswordUntouched() {
        assertFails { runMove(mismatch=true) }; assertTrue(staged.isEmpty() && destination.isEmpty()); assertEquals(0, stores)
    }
    @Test fun differentKeyPreventsPromotion() {
        assertFails { runMove(rejectKey=true) }; assertTrue(staged.isEmpty() && destination.isEmpty())
    }
    @Test fun concurrentDestinationWins() {
        assertFails { runMove(lateArrival=true) }; assertEquals(setOf("original"), destination.keys)
        assertContentEquals(byteArrayOf(9), destination["original"]); assertTrue(staged.isEmpty())
    }
    @Test fun missingDatabaseOrDuplicateIsRefusedBeforeStaging() {
        assertFails { runMove(archive.filterNot { it.first == channels }) }
        assertFails { runMove(archive+archive.first()) }; assertEquals(0, starts)
    }
    @Test fun completeImportPublishesOnlyDatabaseFiles() {
        assertEquals(77L, runMove()); assertEquals(1, stores); assertTrue(staged.isEmpty())
        assertEquals(setOf("stage/$wallet","stage/$channels"),destination.keys)
        assertContentEquals(byteArrayOf(2),destination["stage/$channels"])
    }
}
