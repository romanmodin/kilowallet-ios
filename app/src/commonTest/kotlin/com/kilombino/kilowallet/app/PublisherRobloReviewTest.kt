package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.roblo.RobloWallet
import kotlin.test.*

class PublisherRobloReviewTest {
    @Test fun aPendingRecordCannotBeAssignedToTheCurrentWallet() {
        val pending = setOf("kw.roblo.roblo.ln." + "11".repeat(32))
        repeat(2) { assertFalse(RobloTaggedHoldPolicy.backgroundFinished { pending }) }
    }
    @Test fun anUnreadableOrMalformedRecordDoesNotCountAsFinished() {
        assertFalse(RobloTaggedHoldPolicy.backgroundFinished { setOf("kw.roblo.roblo.ln.invalid") })
    }
    @Test fun unrelatedPreferencesAreNotPendingHolds() {
        assertTrue(RobloTaggedHoldPolicy.backgroundFinished { setOf("kw.roblo.garage_key") })
    }
    @Test fun unavailableStorageNeverMeansSettled() {
        assertFalse(RobloTaggedHoldPolicy.backgroundFinished { error("unavailable") })
    }
    @Test fun embeddedLightningIsNotAdvertisedAsQualified() {
        assertEquals(listOf("walletPay","walletAddress"),RobloTaggedHoldPolicy.bridgeFeatures)
    }
    @Test fun lateWalletCallbackCannotAnswerANewerOrder() {
        val a=RobloWallet.Request.Address("a","refund","synthetic/1")
        val b=RobloWallet.Request.Address("b","refund","synthetic/2")
        val answers=mutableListOf<String>()
        val previous=RobloWallet.answer
        try {
            RobloWallet.answer={id,ok,_ -> answers.add("$id:$ok")}
            assertTrue(RobloWallet.offer(a)); RobloWallet.finish(a,false,"wallet switched")
            assertTrue(RobloWallet.offer(b)); RobloWallet.finish(a,true,"stale address")
            assertSame(b,RobloWallet.request.value); RobloWallet.finish(b,true,"fixture address")
            assertEquals(listOf("a:false","b:true"),answers)
        } finally { RobloWallet.request.compareAndSet(a,null);RobloWallet.request.compareAndSet(b,null);RobloWallet.answer=previous }
    }
}
