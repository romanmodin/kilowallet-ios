package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.ark.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ArkExportTest {
    private val words = List(11) { "abandon" } + "about"
    internal class Host(val secret: String?) : ArkHost {
        override val dir = "/synthetic"
        val files = mutableMapOf("config.toml" to "config".encodeToByteArray(), "db.sqlite" to byteArrayOf(12))
        var unreadable: String? = null
        var active = false
        override fun exists(path: String) = path.substringAfterLast('/') in files
        override fun readBytes(path: String) = path.substringAfterLast('/').let { if (it == unreadable) null else files[it] }
        override fun readText(path: String) = readBytes(path)?.decodeToString()
        override fun pref(key: String) = if (active && key == "ark.enabled") "1" else null
        override fun loadWords() = secret
        override fun http(method: String, url: String, body: String?, headers: Map<String,String>, timeoutMs: Int): Pair<Int,String> = error("unexpected network")
        override fun writeText(path: String,text: String): Unit = error("unexpected write")
        override fun writeBytes(path: String,bytes: ByteArray): Unit = error("unexpected write")
        override fun delete(path: String): Unit = error("unexpected delete")
        override fun list(path: String) = files.keys.toList()
        override fun tail(path: String,maxBytes: Int): String? = error("unexpected tail")
        override fun setPref(key: String,value: String?): Unit = error("unexpected pref change")
        override fun saveWords(text: String): String? = error("unexpected secret change")
        override fun insertWords(text: String): String? = error("unexpected secret insertion")
        override fun deleteWords(): Unit = error("unexpected delete")
    }
    private fun host(secret: String? = words.joinToString(" ")) = Host(secret).also { Ark.host = it }
    @Test fun freshActivationStoresOnceAndNeverErasesAnAmbiguousAttempt() = runTest {
        for (status in listOf(200, 504)) {
            val base = Host(null).apply { files.clear() }
            var saved: String? = null
            var requests = 0
            var starts = 0
            val prefs = mutableMapOf<String,String?>()
            val owner = object : ArkHost by base {
                override fun loadWords() = saved
                override fun insertWords(text: String): String? { check(saved == null); saved = text; return null }
                override fun pref(key: String) = prefs[key]
                override fun setPref(key: String, value: String?) { prefs[key] = value }
                override fun http(method: String, url: String, body: String?, headers: Map<String,String>, timeoutMs: Int): Pair<Int,String> {
                    assertEquals("POST", method); assertTrue(url.endsWith("/api/v1/wallet/create"))
                    requests++
                    return status to "{}"
                }
            }
            Ark.host = owner
            Ark.engine = object : ArkEngine {
                override fun start(datadir: String, port: Int, mnemonic: String?, passphrase: String): String {
                    assertNull(mnemonic); starts++; return "synthetic"
                }
                override fun stop() {}
            }
            try {
                if (status == 200) Ark.createFreshWallet(owner, words, "", true)
                else assertFailsWith<Ark.ArkError> { Ark.createFreshWallet(owner, words, "", true) }
                assertEquals(words.joinToString(" "), saved)
                assertEquals(status == 200, Ark.enabled())
                assertEquals(status == 200, Ark.running)
                assertFailsWith<IllegalStateException> { Ark.createFreshWallet(owner, words, "", true) }
                assertEquals(1, requests); assertEquals(1, starts)
            } finally { Ark.stop() }
        }
    }
    @Test fun reopenAndBackupRefusePartialArkEvenWithNoReadableWords() = runTest {
        val base = Host(null).apply { files.clear() }
        for (evidence in listOf("empty", "directory", "config.toml", "db.sqlite", "db.sqlite-wal", "preference", "words")) {
            val owner = object : ArkHost by base {
                override fun exists(path: String) = (evidence == "directory" && path == dir) || path == "$dir/$evidence"
                override fun pref(key: String) = if (evidence == "preference" && key == "ark.words_derived") "1" else null
                override fun loadWords() = words.joinToString(" ").takeIf { evidence == "words" }
            }
            Ark.host = owner
            assertEquals(evidence == "empty", Ark.canStartFresh(owner), evidence)
            assertFalse(Ark.canStartFresh(base))
            if (evidence == "empty") assertNull(Ark.snapshotForWallet(words, ""))
            else assertFailsWith<IllegalStateException>(evidence) { Ark.snapshotForWallet(words, "") }
        }
    }
    @Test fun backupRestoreRequiresAnEmptyCapturedOwner() = runTest {
        val f = Ark.Files("server_address = 'https://other.invalid'\nesplora_address = 'https://chain.invalid'", byteArrayOf(23), byteArrayOf(42))
        val old = host()
        val empty = Host(null).apply { files.clear() }
        for (owner in listOf(old, empty)) {
            // old contains a wallet; empty is not the currently bound host.
            val err = assertFailsWith<IllegalStateException> { Ark.restoreFiles(owner, f, words, "", true) }
            assertEquals("Existing Ark wallet data must be recovered before activation.", err.message)
        }
        assertEquals(setOf("config.toml","db.sqlite"), old.files.keys)
        assertContentEquals(byteArrayOf(12), old.files["db.sqlite"])
        assertTrue(empty.files.isEmpty())
        var saved: String? = null
        val prefs = mutableMapOf<String,String?>()
        val owner = object : ArkHost by empty {
            override fun insertWords(text: String): String? { check(saved == null); saved = text; return null }
            override fun loadWords() = saved
            override fun writeText(path: String,text: String) { empty.files[path.substringAfterLast('/')] = text.encodeToByteArray() }
            override fun writeBytes(path: String,bytes: ByteArray) { empty.files[path.substringAfterLast('/')] = bytes }
            override fun setPref(key: String,value: String?) { prefs[key] = value }
        }
        Ark.host = owner
        Ark.restoreFiles(owner, f, words, "", true)
        assertEquals(words.joinToString(" "), saved)
        assertEquals("server_address = \""+Ark.SERVER+"\"\nesplora_address = \""+Ark.ESPLORA+"\"\n", empty.readText("config.toml"))
        assertContentEquals(f.db, empty.files["db.sqlite"])
        assertContentEquals(f.dbWal, empty.files["db.sqlite-wal"])
        assertEquals("1", prefs["ark.enabled"])
        assertEquals("1", prefs["ark.words_derived"])
        assertFailsWith<IllegalStateException> { Ark.restoreFiles(owner, f, words, "", true) }
    }
    @Test fun invalidArkConfigFailsBeforeAnyRestoreMutation() = runTest {
        val owner = Host(null).apply { files.clear() }
        Ark.host = owner
        for (config in listOf(
            "server_address = 'https://other.invalid'\n\"SERVER_ADDRESS\" = 'https://duplicate.invalid'",
            "server_address = 'https://other.invalid'\nsocks5_proxy = 'socks5h://proxy.invalid:9050'",
            "server_address = 'https://other.invalid'\nvtxo_key_gap_limit = 100001"
        )) {
            val files = Ark.Files(config, byteArrayOf(23), byteArrayOf(42))
            val error = assertFailsWith<IllegalStateException> { Ark.restoreFiles(owner, files, words, "", true) }
            // The Host test double throws on *any* secret, file, preference or
            // network mutation. Only the configuration preflight may fail here.
            assertTrue(error.message.orEmpty().contains("Keep the original backup file."))
            assertNull(owner.loadWords())
            assertTrue(owner.files.isEmpty())
            assertTrue(Ark.canStartFresh(owner))
            assertFalse(Ark.enabled())
        }
    }
    @Test fun backupRestoreDoesNotEnableOrEraseAPartialInstall() = runTest {
        val base = Host(null).apply { files.clear() }
        var inserted = false
        val owner = object : ArkHost by base {
            override fun loadWords() = if (inserted) words.joinToString(" ") else null
            override fun insertWords(text: String): String? { check(!inserted); inserted = true; return null }
            override fun writeText(path: String, text: String) { base.files[path.substringAfterLast('/')] = text.encodeToByteArray() }
            override fun writeBytes(path: String, bytes: ByteArray): Unit = error("synthetic disk failure")
        }
        Ark.host = owner
        val files = Ark.Files("server_address = 'https://other.invalid'\nesplora_address = 'https://chain.invalid'", byteArrayOf(23), null)
        val err = assertFailsWith<IllegalStateException> { Ark.restoreFiles(owner, files, words, "", false) }
        assertEquals("synthetic disk failure", err.message)
        assertTrue(inserted)
        assertEquals(setOf("config.toml"), base.files.keys)
        assertFalse(Ark.enabled())
        val retry = assertFailsWith<IllegalStateException> { Ark.restoreFiles(owner, files, words, "", false) }
        assertEquals("Existing Ark wallet data must be recovered before activation.", retry.message)
        assertEquals(setOf("config.toml"), base.files.keys)
    }
    @Test fun unreadableDatabaseAborts() = runTest {
        host().unreadable = "db.sqlite"
        assertFailsWith<IllegalStateException> { Ark.snapshotFiles() }
        Unit
    }
    @Test fun unreadableConfigurationAborts() = runTest {
        host().unreadable = "config.toml"
        assertFailsWith<IllegalStateException> { Ark.snapshotFiles() }
        Unit
    }
    @Test fun presentButUnreadableWalAborts() = runTest {
        host().apply { files["db.sqlite-wal"] = byteArrayOf(99); unreadable = "db.sqlite-wal" }
        assertFailsWith<IllegalStateException> { Ark.snapshotFiles() }
        Unit
    }
    @Test fun missingDatabaseWithKnownWordsAborts() = runTest {
        host().files.remove("db.sqlite")
        assertFailsWith<IllegalStateException> { Ark.snapshotFiles() }
        Unit
    }
    @Test fun absentWalIsOptional() = runTest {
        host()
        assertNull(assertNotNull(Ark.snapshotFiles()).dbWal)
    }
    @Test fun unrelatedWalletIsNotIncluded() = runTest {
        host(words.joinToString(" ") + "\nother-pass").unreadable = "db.sqlite"
        assertNull(Ark.snapshotForWallet(words, ""))
    }
    @Test fun absentArkIsOptional() = runTest {
        host(null).files.clear()
        assertNull(Ark.snapshotForWallet(words, ""))
    }
    @Test fun existingArkWithUnavailableSecretAborts() = runTest {
        host(null)
        assertFailsWith<IllegalStateException> { Ark.snapshotForWallet(words, "") }
        Unit
    }
    @Test fun enabledArkWithNoReadableStateAborts() = runTest {
        host(null).apply { files.clear(); active = true }
        assertFailsWith<IllegalStateException> { Ark.snapshotForWallet(words, "") }
        Unit
    }
    @Test fun matchingAndDerivedWalletsKeepTheirJournal() = runTest {
        val pass = "synthetic-pass"
        for (derived in listOf(false, true)) {
            val secret = if (derived) ArkDerive.words(words, pass).joinToString(" ") else words.joinToString(" ") + "\n" + pass
            host(secret).files["db.sqlite-wal"] = byteArrayOf(28)
            val (files, flag) = assertNotNull(Ark.snapshotForWallet(words, pass))
            assertEquals(derived, flag)
            assertContentEquals(byteArrayOf(12), files.db)
            assertContentEquals(byteArrayOf(28), files.dbWal)
        }
    }
    @Test fun emptyRequiredDatabaseAborts() = runTest {
        host().files["db.sqlite"] = byteArrayOf()
        assertFailsWith<IllegalStateException> { Ark.snapshotForWallet(words, "") }
        Unit
    }
}
