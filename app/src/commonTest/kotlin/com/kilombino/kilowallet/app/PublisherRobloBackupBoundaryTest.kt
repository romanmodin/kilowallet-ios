package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.roblo.RobloHolds
import com.kilombino.kilowallet.core.roblo.RobloStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import kotlin.test.*

class PublisherRobloBackupBoundaryTest {
    private class Raw: RobloStore.KeyValues {
        val data = mutableMapOf<String,String>()
        override fun get(key: String) = data[key]
        override fun put(key: String, value: String) { data[key] = value }
        override fun remove(key: String) { data.remove(key) }
        override fun keys() = data.keys.toSet()
    }
    @Test fun emptyDeviceAcceptsOrdinaryBackup() {
        assertFalse(RobloBackupBoundary.blocks(buildJsonObject { put("lightning", buildJsonObject {}) }) { false })
    }
    @Test fun pendingHoldWithoutGarageBlocksAndStaysOnDisk() {
        val d = Raw(); val h = RobloHolds.Held("fixture","synthetic",0,123,false)
        RobloHolds(d).keep(h)
        assertTrue(RobloBackupBoundary.blocks(null) { d.keys().isNotEmpty() })
        assertEquals(listOf(h), RobloHolds(d).held())
    }
    @Test fun corruptHoldCannotMasqueradeAsEmpty() {
        val d=Raw(); d.put("roblo.ln.fixture","invalid")
        assertFalse(RobloHolds(d).live())
        assertTrue(RobloBackupBoundary.blocks(null) { d.keys().isNotEmpty() })
        assertEquals("invalid", d.get("roblo.ln.fixture"))
    }
    @Test fun unknownOrUnreadableDataBlocks() {
        assertTrue(RobloBackupBoundary.blocks(null) { true })
        assertTrue(RobloBackupBoundary.blocks(null) { error("read unavailable") })
        assertFailsWith<CancellationException> { RobloBackupBoundary.blocks(null) { throw CancellationException() } }
    }
    @Test fun anyIncomingRobloSectionRefusedWithoutTouchingDevice() {
        for (value in listOf(JsonNull,JsonPrimitive("invalid"),buildJsonObject {})) {
            var inspected=false
            assertTrue(RobloBackupBoundary.blocks(buildJsonObject { put("roblo",value) }) { inspected=true;false })
            assertFalse(inspected)
        }
    }
    @Test fun recordAppearingDuringEncodingStopsHandoff() {
        val d=Raw(); val query={ d.keys().isNotEmpty() }
        assertFalse(RobloBackupBoundary.blocks(null,query))
        d.put("roblo.v:garage_key","synthetic")
        assertTrue(RobloBackupBoundary.blocks(null,query))
    }

    @Test fun encryptedLegacySectionIsStillDetectedAfterOpeningFile() {
        val words = com.kilombino.kilowallet.core.crypto.Bip39.fromEntropy(ByteArray(16) { (it + 7).toByte() })
        val kab = com.kilombino.kilowallet.core.backup.Kab
        val password = "fixture-only-password"
        for (hasLegacy in listOf(false,true)) {
            val sections = buildJsonObject {
                put("store", buildJsonObject {})
                if (hasLegacy) put("roblo", buildJsonObject { put("v", 1); put("items", buildJsonObject { put("garage_key", "fixture") }) })
            }
            val file = kab.encode(com.kilombino.kilowallet.core.backup.Kab.Snapshot(words, app = sections), password)
            val opened = kab.decode(file,password)
            assertEquals(words, opened.words)
            assertEquals(hasLegacy, RobloBackupBoundary.blocks(opened.app) { false })
        }
    }
}
