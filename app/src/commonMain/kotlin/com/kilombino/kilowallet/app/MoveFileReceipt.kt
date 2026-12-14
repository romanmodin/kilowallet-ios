package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex

internal object MoveFileReceipt {
    /** The iOS preference cache can echo a write before it has reached disk. */
    fun persist(prefs: Prefs, key: String, value: String) {
        val scopedKey = "ln.$key"
        prefs.put(scopedKey, value)
        prefs.flush()
        check(prefs.get(scopedKey) == value) { "Wallet settings could not be saved to disk." }
    }

    fun digest(file: ByteArray): String {
        require(file.isNotEmpty())
        return Hashes.sha256(file).toHex()
    }

    fun matches(expected: String?, file: ByteArray?): Boolean =
        expected?.length == 64 && file != null && file.isNotEmpty() && digest(file) == expected
}
