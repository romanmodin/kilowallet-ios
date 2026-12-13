package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.ln.LnMove
import kotlin.test.*

class ExistingNodeExportTest {
    private val dir = "/synthetic/wallet-A"
    private val wallet = "$dir/data/chain/bitcoin/mainnet/wallet.db"
    private val channels = "$dir/data/graph/mainnet/channel.db"
    private val recovery = "$dir/data/chain/bitcoin/mainnet/channel.backup"
    private val files = mapOf(wallet to byteArrayOf(11), channels to byteArrayOf(22), recovery to byteArrayOf(33))
    private val pass = "fixture file password"
    private fun export(paths: List<String> = files.keys.toList(), pw: String = "fixture node key",
                       read: (String) -> ByteArray? = { files[it] }) =
        LnMove.exportExistingNode(dir, paths, pw, 77L, pass, read)

    @Test fun unreadableBackupStopsExportEvenWithBothDatabasesPresent() {
        assertFailsWith<IllegalStateException> { export(read = { if (it == recovery) null else files[it] }) }
    }
    @Test fun missingOrEmptyDatabaseStopsExport() {
        for (db in listOf(channels, wallet)) {
            assertFailsWith<IllegalStateException> { export(files.keys.filter { it != db }) }
            assertFailsWith<IllegalStateException> { export(read = { if (it == db) byteArrayOf() else files[it] }) }
        }
    }
    @Test fun anotherWalletAndAnAbsentExistingPasswordAreRefused() {
        assertFailsWith<IllegalArgumentException> { export(listOf("/synthetic/wallet-B/channel.backup")) }
        assertFailsWith<IllegalArgumentException> { export(pw = "") }
    }
    @Test fun completeSyntheticNodeRoundTripsAndCacheIsNeverRead() {
        val marker = "$dir/marker"
        val cache = "$dir/data/neutrino.db"
        val packed = export(files.keys.toList() + listOf(marker, cache)) {
            if (it == cache) error("cache read")
            if (it == marker) byteArrayOf() else files[it]
        }
        val reopened = LnMove.entries(packed, pass).toMap()
        for ((path, bytes) in files) assertContentEquals(bytes, reopened[path.removePrefix("$dir/")])
        assertContentEquals(byteArrayOf(), reopened["marker"])
        assertContentEquals("fixture node key".encodeToByteArray(), reopened[LnMove.PASSWORD_ENTRY])
        assertContentEquals("77".encodeToByteArray(), reopened[LnMove.BIRTHDAY_ENTRY])
        assertEquals(6, reopened.size)
    }
}
