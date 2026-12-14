package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex

internal object MoveFileReceipt {
    fun digest(file: ByteArray): String {
        require(file.isNotEmpty())
        return Hashes.sha256(file).toHex()
    }

    fun matches(expected: String?, file: ByteArray?): Boolean =
        expected?.length == 64 && file != null && file.isNotEmpty() && digest(file) == expected
}
