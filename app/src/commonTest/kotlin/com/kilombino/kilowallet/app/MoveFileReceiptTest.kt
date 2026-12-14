package com.kilombino.kilowallet.app

import kotlin.test.*

class MoveFileReceiptTest {
    private val sample = "abc".encodeToByteArray()
    private val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    @Test fun reopenedExactCopyMatchesIndependentVector() {
        assertEquals(expected, MoveFileReceipt.digest(sample))
        assertTrue(MoveFileReceipt.matches(expected, sample.copyOf()))
    }
    @Test fun unknownOrIncompleteFileNeverConfirms() {
        for (b in listOf(null, byteArrayOf(), sample.copyOf(2), sample + 0.toByte(), "abd".encodeToByteArray()))
            assertFalse(MoveFileReceipt.matches(expected, b))
        for (s in listOf(null, "", "0".repeat(64))) assertFalse(MoveFileReceipt.matches(s, sample))
    }
}
