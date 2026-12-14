package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.ln.*
import com.kilombino.kilowallet.core.crypto.Hashes
import kotlin.test.*

class NodeMoveOwnershipTest {
    private val seed = ByteArray(64) { it.toByte() }
    private val other = ByteArray(64) { (it+1).toByte() }
    private val key get() = LnSeed.nodePubkey(seed)

    @Test fun matchesIndependentHmacVector() {
        val payload = "synthetic archive bytes".encodeToByteArray()
        assertContentEquals(Hashes.hexToBytes("47b785d02e3493f8259c0b9ef8fc24e33b70e13bb29eba439913ff6b3dc7e1c4"), NodeMoveOwnership.attest(seed, key, payload))
    }

    @Test fun differentSourceNodeCannotIssueProof() {
        assertFailsWith<IllegalArgumentException> {
            NodeMoveOwnership.attest(seed, LnSeed.nodePubkey(other), byteArrayOf(1))
        }
    }

    @Test fun exactSealedArchiveRequired() {
        val payload = LnMove.pack(listOf("data/test.db" to byteArrayOf(1, 2)), byteArrayOf(3), 42L, "synthetic transfer fixture")
        val proof = NodeMoveOwnership.attest(seed, key, payload)
        assertTrue(NodeMoveOwnership.matches(seed, payload, proof))
        assertFalse(NodeMoveOwnership.matches(other, payload, proof))
        assertFalse(NodeMoveOwnership.matches(seed, payload, null))
        assertFalse(NodeMoveOwnership.matches(seed, payload, proof.copyOf(31)))
        for (i in listOf(0, 9, 25, 37, payload.lastIndex)) {
            val changed = payload.copyOf()
            changed[i] = (changed[i].toInt() xor 1).toByte()
            assertFalse(NodeMoveOwnership.matches(seed, changed, proof))
        }
    }
}
