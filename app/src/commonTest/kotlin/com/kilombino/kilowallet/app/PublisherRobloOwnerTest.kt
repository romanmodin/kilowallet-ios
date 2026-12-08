package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.roblo.RobloHolds
import com.kilombino.kilowallet.core.roblo.RobloStore
import com.kilombino.kilowallet.core.roblo.RobloWallet
import kotlin.test.*

class PublisherRobloOwnerTest {
    private val disk = mutableMapOf<String,String>()
    private val kv = object: RobloStore.KeyValues {
        override fun keys() = disk.keys.toSet()
        override fun get(key:String) = disk[key]
        override fun put(key:String,value:String) { disk[key]=value }
        override fun remove(key:String) { disk.remove(key) }
    }
    private fun finished() = RobloTaggedHoldPolicy.backgroundFinished { disk.keys.map { "kw.roblo.$it" }.toSet() }

    @Test fun unknownOwnerRemainsPendingAcrossReopen() {
        val h = RobloHolds.Held("11".repeat(32),"synthetic/1",0,123,true)
        RobloHolds(kv).keep(h); val before=disk.toMap()
        repeat(2) { assertFalse(finished()); assertEquals(listOf(h),RobloHolds(kv).held()) }
        assertEquals(before,disk)
    }
    @Test fun malformedHoldIsNotAnEmptyQueue() {
        disk["roblo.ln.invalid"]="damaged"
        assertFalse(RobloHolds(kv).live()) // v1.7.2's decoded list skips the row.
        assertFalse(finished()); assertEquals("damaged",disk["roblo.ln.invalid"])
    }
    @Test fun unrelatedRecordsDoNotStartARecovery() {
        assertTrue(finished());disk["garage_key"]="fixture";assertTrue(finished())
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
