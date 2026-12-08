package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.jam.JoinMarket

/** Stable across changing bond metadata, distinct from hot/watch wallet catalog IDs. */
internal fun jamWatchOwner(e: JoinMarket.Export): String {
    val identity = (listOf(e.network) + e.xpubs).joinToString("|")
    return "jam-" + Hashes.sha256(identity.encodeToByteArray()).toHex()
}
