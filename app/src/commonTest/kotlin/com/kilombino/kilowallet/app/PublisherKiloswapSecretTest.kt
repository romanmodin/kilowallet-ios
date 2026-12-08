package com.kilombino.kilowallet.app

import kotlin.test.*

class PublisherKiloswapSecretTest {
    private val vault = mutableMapOf("kiloswap.same" to "legacy-fixture", "node-rpc" to "existing-fixture")
    private var legacy = false
    private fun wallet(id: Char) = KiloswapWalletSecrets("wallet-" + id.toString().repeat(64),
        { legacy }, vault::get, { k,v -> if (v == null) vault.remove(k) else vault[k] = v })
    @Test fun restartAndDeleteWithIdenticalTradeIds() {
        val key = "kiloswap.same"; val a = wallet('a'); val b = wallet('b')
        assertNull(a.get(key)); a.put(key,"first-fixture"); assertNull(b.get(key))
        b.put(key,"second-fixture"); assertEquals("first-fixture",wallet('a').get(key))
        wallet('b').put(key,null); assertNull(b.get(key)); assertEquals("first-fixture",a.get(key))
        assertEquals("legacy-fixture",vault[key])
    }
    @Test fun ambiguousListBlocksReadWriteAndDelete() {
        val a=wallet('a'); a.put("kiloswap.same","fixture"); legacy=true
        val before=vault.toMap()
        assertFailsWith<IllegalStateException> { a.checkLegacy() }
        assertFailsWith<IllegalStateException> { a.get("kiloswap.same") }
        assertFailsWith<IllegalStateException> { a.put("kiloswap.same","x") }
        assertFailsWith<IllegalStateException> { a.put("kiloswap.same",null) }
        assertEquals(before,vault)
    }
    @Test fun existingUnrelatedKeysKeepTheirNames() {
        legacy=true;val a=wallet('a');assertEquals("existing-fixture",a.get("node-rpc"))
        a.put("node-rpc","new-fixture");assertEquals("new-fixture",vault["node-rpc"])
    }
}
