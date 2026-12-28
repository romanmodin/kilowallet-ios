package com.kilombino.kilowallet.app

import kotlinx.serialization.json.*
import kotlin.test.*

class WalletPrivacyBackupTest {
    private class StoredPrefs : Prefs {
        val cache = mutableMapOf<String, String>()
        val disk = mutableMapOf<String, String>()
        var failFlush = false
        var discardWrites = false
        var rejectAddress = false
        override fun get(key: String) = cache[key]
        override fun put(key: String, value: String?) {
            if (rejectAddress && key.startsWith("addresses.v1.")) error("Synthetic address write failure")
            if (discardWrites) return
            if (value == null) cache.remove(key) else cache[key] = value
        }
        override fun flush() {
            check(!failFlush) { "Synthetic flush failure" }
            disk.clear()
            disk.putAll(cache)
        }
        fun restart() = StoredPrefs().also { it.cache.putAll(disk); it.disk.putAll(disk) }
    }
    private val owner = "synthetic-native-account"
    private val tap = "synthetic-taproot-account"
    private val other = "another-synthetic-account"
    private val nativeScript = "0014" + "11".repeat(20)
    private val tapScript = "5120" + "22".repeat(32)

    private fun snapshot(): JsonObject {
        val p = StoredPrefs()
        AddressBook(p).mergeProgress(owner, AddressBook.Progress(8, 4, 2, 1))
        AddressBook(p).mergeProgress(tap, AddressBook.Progress(5, 3, 1, 2))
        PoolDisclosureHistory(p).merge(owner, listOf(nativeScript, tapScript))
        return WalletPrivacyBackup(p).export(owner, tap)
    }

    @Test fun freshRestoreRetainsNativeAndTaprootProgressAndDisclosureAfterRestart() {
        val p = StoredPrefs()
        WalletPrivacyBackup(p).merge(owner, tap, snapshot())
        val restarted = p.restart()
        assertEquals(AddressBook.Progress(8, 4, 2, 1), AddressBook(restarted).read(owner))
        assertEquals(AddressBook.Progress(5, 3, 1, 2), AddressBook(restarted).read(tap))
        assertEquals(setOf(nativeScript, tapScript), PoolDisclosureHistory(restarted).read(owner))
        assertEquals(AddressBook.Progress(), AddressBook(restarted).read(other))
        assertTrue(PoolDisclosureHistory(restarted).read(other).isEmpty())
    }

    @Test fun olderBackupMergesAndNeverRollsBackCountersOrDisclosures() {
        val p = StoredPrefs()
        val a = AddressBook(p)
        a.mergeProgress(owner, AddressBook.Progress(12, 2, 10, 0))
        a.mergeProgress(tap, AddressBook.Progress(4, 8, 3, 6))
        val additional = "0014" + "33".repeat(20)
        PoolDisclosureHistory(p).merge(owner, listOf(additional))
        WalletPrivacyBackup(p).merge(owner, tap, snapshot())
        assertEquals(AddressBook.Progress(12, 4, 10, 1), a.read(owner))
        assertEquals(AddressBook.Progress(5, 8, 3, 6), a.read(tap))
        assertEquals(setOf(additional, nativeScript, tapScript), PoolDisclosureHistory(p).read(owner))
        val once = p.cache.toMap()
        WalletPrivacyBackup(p).merge(owner, tap, snapshot())
        assertEquals(once, p.cache)
    }

    @Test fun importedOlderIndexCannotOverrideLegacyReceiveProgress() {
        val p = StoredPrefs()
        p.put("receiveIndex.$owner", "25")
        WalletPrivacyBackup(p).merge(owner, tap, snapshot())
        assertEquals(26, AddressBook(p).next(owner, 0))
        assertEquals("25", p.get("receiveIndex.$owner"))
    }

    @Test fun absentSectionDoesNotWriteAnything() {
        val p = StoredPrefs()
        p.put("pending.$other", "synthetic-pending")
        p.put("engine.other.backup", "synthetic-engine")
        p.flush()
        val before = p.cache.toMap()
        WalletPrivacyBackup(p).merge(owner, null, null)
        assertEquals(before, p.cache)
    }

    @Test fun wrongWalletOrTaprootFailsWithoutChangingAnySettings() {
        val p = StoredPrefs()
        p.put("pending.$other", "synthetic-pending"); p.flush()
        val before = p.cache.toMap()
        assertFails { WalletPrivacyBackup(p).merge(other, tap, snapshot()) }
        assertFails { WalletPrivacyBackup(p).merge(owner, other, snapshot()) }
        assertFails { WalletPrivacyBackup(p).merge(owner, null, snapshot()) }
        assertEquals(before, p.cache)
    }

    @Test fun invalidSectionRejectsEveryFieldBeforeAnyWrites() {
        val base = snapshot()
        val bad = listOf(
            base + ("version" to JsonPrimitive(2)),
            base + ("version" to JsonPrimitive("1")),
            base + ("native" to JsonPrimitive("1:2:3:0")),
            base + ("native" to JsonPrimitive("10001:0:0:0")),
            base + ("native" to JsonPrimitive("-1:0:0:0")),
            base + ("native" to JsonPrimitive(42)),
            base + ("disclosed" to JsonArray(listOf(JsonPrimitive(nativeScript), JsonPrimitive("bad")))),
            base + ("disclosed" to JsonArray(listOf(JsonPrimitive(false)))),
            base + ("disclosed" to JsonPrimitive(nativeScript)),
            base + ("taproot" to JsonNull),
            base + ("taproot" to JsonObject(mapOf("wallet" to (base["taproot"] as JsonObject).getValue("wallet"),
                "progress" to JsonPrimitive("0:0:1:0"))))
        )
        for (raw in bad) {
            val p = StoredPrefs(); p.put("sentinel", "unchanged"); p.flush()
            val before = p.cache.toMap()
            assertFails { WalletPrivacyBackup(p).merge(owner, tap, JsonObject(raw)) }
            assertEquals(before, p.cache)
        }
    }

    @Test fun failedStorageStopsRestoreAndRetryConservativelyMerges() {
        val p = StoredPrefs()
        p.discardWrites = true
        assertFails { WalletPrivacyBackup(p).merge(owner, tap, snapshot()) }
        assertTrue(p.disk.isEmpty())
        p.discardWrites = false; p.failFlush = true
        assertFails { WalletPrivacyBackup(p).merge(owner, tap, snapshot()) }
        assertTrue(p.disk.isEmpty())
        p.failFlush = false; p.rejectAddress = true
        assertFails { WalletPrivacyBackup(p).merge(owner, tap, snapshot()) }
        assertEquals(setOf(nativeScript, tapScript), PoolDisclosureHistory(p.restart()).read(owner))
        assertEquals(AddressBook.Progress(), AddressBook(p.restart()).read(owner))
        p.rejectAddress = false
        WalletPrivacyBackup(p).merge(owner, tap, snapshot())
        assertEquals(8, AddressBook(p.restart()).next(owner, 0))
    }

    @Test fun corruptLocalProgressCannotBeSilentlyOverwritten() {
        val p = StoredPrefs()
        p.put("addresses.v1.$tap", "broken"); p.flush()
        val before = p.cache.toMap()
        assertFails { WalletPrivacyBackup(p).merge(owner, tap, snapshot()) }
        assertEquals(before, p.cache)
    }

    @Test fun exportRequiresVerifiedLocalStorageAndKeepsOtherWalletUntouched() {
        val p = StoredPrefs()
        PoolDisclosureHistory(p).merge(other, listOf(nativeScript))
        val section = WalletPrivacyBackup(p).export(owner, null)
        assertNull(section["taproot"])
        assertEquals(JsonArray(emptyList()), section["disclosed"])
        assertEquals(setOf(nativeScript), PoolDisclosureHistory(p).read(other))
        p.failFlush = true
        assertFails { WalletPrivacyBackup(p).export(owner, null) }
    }
}
