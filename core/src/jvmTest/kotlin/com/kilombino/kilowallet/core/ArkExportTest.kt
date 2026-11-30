package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.ark.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ArkExportTest {
    private val words = List(11) { "abandon" } + "about"
    private class Host(val secret: String?) : ArkHost {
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
        override fun deleteWords(): Unit = error("unexpected delete")
    }
    private fun host(secret: String? = words.joinToString(" ")) = Host(secret).also { Ark.host = it }
    @Test fun unreadableDatabaseAborts() = runBlocking {
        host().unreadable = "db.sqlite"
        assertFailsWith<IllegalStateException> { Ark.snapshotFiles() }
        Unit
    }
    @Test fun unreadableConfigurationAborts() = runBlocking {
        host().unreadable = "config.toml"
        assertFailsWith<IllegalStateException> { Ark.snapshotFiles() }
        Unit
    }
    @Test fun presentButUnreadableWalAborts() = runBlocking {
        host().apply { files["db.sqlite-wal"] = byteArrayOf(99); unreadable = "db.sqlite-wal" }
        assertFailsWith<IllegalStateException> { Ark.snapshotFiles() }
        Unit
    }
    @Test fun missingDatabaseWithKnownWordsAborts() = runBlocking {
        host().files.remove("db.sqlite")
        assertFailsWith<IllegalStateException> { Ark.snapshotFiles() }
        Unit
    }
    @Test fun absentWalIsOptional() = runBlocking {
        host()
        assertNull(assertNotNull(Ark.snapshotFiles()).dbWal)
    }
    @Test fun unrelatedWalletIsNotIncluded() = runBlocking {
        host(words.joinToString(" ") + "\nother-pass").unreadable = "db.sqlite"
        assertNull(Ark.snapshotForWallet(words, ""))
    }
    @Test fun absentArkIsOptional() = runBlocking {
        host(null).files.clear()
        assertNull(Ark.snapshotForWallet(words, ""))
    }
    @Test fun existingArkWithUnavailableSecretAborts() = runBlocking {
        host(null)
        assertFailsWith<IllegalStateException> { Ark.snapshotForWallet(words, "") }
        Unit
    }
    @Test fun enabledArkWithNoReadableStateAborts() = runBlocking {
        host(null).apply { files.clear(); active = true }
        assertFailsWith<IllegalStateException> { Ark.snapshotForWallet(words, "") }
        Unit
    }
    @Test fun matchingAndDerivedWalletsKeepTheirJournal() = runBlocking {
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
    @Test fun emptyRequiredDatabaseAborts() = runBlocking {
        host().files["db.sqlite"] = byteArrayOf()
        assertFailsWith<IllegalStateException> { Ark.snapshotForWallet(words, "") }
        Unit
    }
}
