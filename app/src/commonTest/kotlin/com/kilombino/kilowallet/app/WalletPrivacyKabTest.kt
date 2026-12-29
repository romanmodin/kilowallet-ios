package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.backup.Kab
import com.kilombino.kilowallet.core.crypto.Bip39
import com.kilombino.kilowallet.core.wallet.Signer
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

/** Real authenticated KAB serialization; synthetic words and no node, wallet engine or network. */
class WalletPrivacyKabTest {
    private class TestPrefs : Prefs {
        private val data = mutableMapOf<String, String>()
        override fun get(key: String) = data[key]
        override fun put(key: String, value: String?) {
            if (value == null) data.remove(key) else data[key] = value
        }
    }

    @Test fun encryptedBackupRebindsReservationsToItsOwnDerivedKeys() {
        val words = Bip39.fromEntropy(ByteArray(16) { 37 })
        val pass = "synthetic publisher backup"
        val native = Signer.accountZpub(words, pass)
        val tap = Signer.accountTpub(words, pass)
        val source = TestPrefs()
        AddressBook(source).mergeProgress(native, AddressBook.Progress(9, 3, 2, 0))
        AddressBook(source).mergeProgress(tap, AddressBook.Progress(7, 1, 3, 0))
        val script = "0014" + "aa".repeat(20)
        PoolDisclosureHistory(source).merge(native, listOf(script))
        val section = WalletPrivacyBackup(source).export(native, tap)
        val app = JsonObject(mapOf("ios_wallet_privacy" to section))
        val encoded = Kab.encode(Kab.Snapshot(words, pass, app = app), "synthetic password")
        assertTrue(Kab.isEncryptedBackup(encoded))
        assertFalse(Kab.isEncryptedBackup(encoded.copyOf().also { it[8] = 0 }))
        assertFailsWith<Kab.WrongPassword> { Kab.decode(encoded, "wrong password") }
        val decoded = Kab.decode(encoded, "synthetic password")
        val restored = TestPrefs()
        WalletPrivacyBackup(restored).merge(Signer.accountZpub(decoded.words, decoded.passphrase),
            Signer.accountTpub(decoded.words, decoded.passphrase), decoded.app?.get("ios_wallet_privacy"))
        assertEquals(9, AddressBook(restored).next(native, 0))
        assertEquals(7, AddressBook(restored).next(tap, 0))
        assertEquals(setOf(script), PoolDisclosureHistory(restored).read(native))
        assertFails {
            WalletPrivacyBackup(restored).merge(Signer.accountZpub(words, "another pass"), tap,
                decoded.app?.get("ios_wallet_privacy"))
        }
    }
}
