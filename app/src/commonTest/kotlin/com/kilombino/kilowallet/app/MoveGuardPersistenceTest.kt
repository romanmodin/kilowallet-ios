package com.kilombino.kilowallet.app

import kotlin.test.*

class MoveGuardPersistenceTest {
    private class Buffered(private val disk: MutableMap<String,String>) : Prefs {
        private val cache = disk.toMutableMap()
        var refuse = false
        var discard = false
        override fun get(key: String) = cache[key]
        override fun put(key: String, value: String?) {
            if (!discard) { if (value == null) cache.remove(key) else cache[key] = value }
        }
        override fun flush() {
            check(!refuse)
            disk.clear(); disk.putAll(cache)
        }
    }

    @Test fun guardAndDigestSurviveReopenOnlyInSourceWallet() {
        val disk = mutableMapOf<String,String>()
        val source = EnginePrefs(Buffered(disk), WalletCatalog.LEGACY_ID)
        val hash = MoveFileReceipt.digest(byteArrayOf(3,1,4))
        MoveFileReceipt.persist(source,"moving","1")
        MoveFileReceipt.persist(source,"move_file_sha256",hash)
        val reopened = Buffered(disk)
        assertEquals("1",EnginePrefs(reopened,WalletCatalog.LEGACY_ID).get("ln.moving"))
        assertEquals(hash,EnginePrefs(reopened,WalletCatalog.LEGACY_ID).get("ln.move_file_sha256"))
        val other = EnginePrefs(reopened,"wallet-" + "a".repeat(64))
        assertNull(other.get("ln.moving")); assertNull(other.get("ln.move_file_sha256"))
    }

    @Test fun failureToFlushCannotAuthorizeTheNextStepEvenIfCacheEchoesWrite() {
        val disk = mutableMapOf<String,String>()
        val buffer = Buffered(disk).apply { refuse = true }
        val source = EnginePrefs(buffer,WalletCatalog.LEGACY_ID)
        assertFailsWith<IllegalStateException> { MoveFileReceipt.persist(source,"moving","1") }
        assertEquals("1",source.get("ln.moving"))
        assertNull(EnginePrefs(Buffered(disk),WalletCatalog.LEGACY_ID).get("ln.moving"))
    }

    @Test fun silentlyDroppedWriteRefusesReceipt() {
        val buffer = Buffered(mutableMapOf()).apply { discard = true }
        assertFailsWith<IllegalStateException> {
            MoveFileReceipt.persist(EnginePrefs(buffer,WalletCatalog.LEGACY_ID),"move_file_verified","fixture")
        }
    }
}
