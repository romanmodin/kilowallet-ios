package com.kilombino.kilowallet.core.ln

import com.kilombino.kilowallet.core.crypto.Hashes

/**
 * Experimental detached authenticator. No file format or production caller yet.
 * Source MUST establish that these closed files came from the same running node
 * as the GetInfo result and that the selected wallet did not change meanwhile.
 * This attests bytes and wallet selection, never freshness or exclusive node use.
 */
internal object NodeMoveOwnership {
    private fun mac(seed: ByteArray, sealed: ByteArray): ByteArray {
        require(seed.size == 64 && sealed.isNotEmpty())
        val key = Hashes.hmacSha256(seed, "Kilowallet:Lightning:move-owner:v1".encodeToByteArray())
        return try { Hashes.hmacSha256(key, Hashes.sha256(sealed)) } finally { key.fill(0) }
    }

    fun attest(seed: ByteArray, sourceNodeIdentity: String, sealed: ByteArray): ByteArray {
        require(seed.size == 64 && sourceNodeIdentity == LnSeed.nodePubkey(seed))
        return mac(seed, sealed)
    }

    fun matches(seed: ByteArray, sealed: ByteArray, authenticator: ByteArray?): Boolean {
        if (authenticator == null || authenticator.size != 32 || sealed.isEmpty() || seed.size != 64) return false
        val expected = mac(seed, sealed)
        var difference = 0
        for (i in expected.indices) difference = difference or (expected[i].toInt() xor authenticator[i].toInt())
        expected.fill(0)
        return difference == 0
    }
}
