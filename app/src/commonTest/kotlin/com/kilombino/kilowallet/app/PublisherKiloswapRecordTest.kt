package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.ln.Kiloswap
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class PublisherKiloswapRecordTest {
    private var raw: String? = null
    private val keys = mutableMapOf<String,String>()
    private var omit: String? = null
    private var ignoreListWrite = false
    private var ignoreSecretWrite = false
    private fun store() = KiloswapRecords({raw},{if (!ignoreListWrite) raw=it},
        {if (it == omit) null else keys[it]}, {id,key -> if (!ignoreSecretWrite) { if(key==null) keys.remove(id) else keys[id]=key }}, {})
    private fun swap(id:String)= Kiloswap.Swap(id,1,"11".repeat(32),"22".repeat(32),"invoice","server","lockup",10,1,"script","address",1)
    @Test fun lockedKeyOnRestartPreservesPendingRows(): Unit = runBlocking {
        val a=swap("a"); val b=swap("b"); store().save(null,a); store().save(null,b)
        val saved=raw; val secrets=keys.toMap(); omit="a"
        val restarted=store()
        assertFails { restarted.load() }; assertFails { restarted.save(null,swap("c")) }; assertFails { restarted.prune(1000000) }
        assertEquals(saved,raw); assertEquals(secrets,keys); omit=null
        assertEquals(listOf(a,b),restarted.load())
    }
    @Test fun badJsonAndDuplicateIdsRefuseWrites(): Unit = runBlocking {
        val a=swap("a"); store().save(null,a)
        val obj=a.toJson()
        for (bad in listOf("garbage", "{}", "[{},{}]", JsonArray(listOf(obj,obj)).toString())) {
            raw=bad; assertFails {store().save(null,swap("b"))}; assertEquals(bad,raw); assertNull(keys["b"])
        }
    }
    @Test fun cannotPayTwiceOrRegressAfterRestart(): Unit = runBlocking {
        val a=swap("a"); val paid=a.copy(phase=Kiloswap.Phase.PAID)
        store().save(null,a); store().save(a,paid)
        assertFails {store().save(a,paid)}; assertFails {store().save(null,a)}
        assertFails {store().save(paid,paid.copy(preimage="33".repeat(32)))}
        assertEquals(listOf(paid),store().load())
    }
    @Test fun preserveFutureFieldsInOtherAndChangedRows(): Unit = runBlocking {
        val a=swap("a");val b=swap("b")
        store().save(null,a);store().save(null,b)
        raw=JsonArray(listOf(a,b).map { JsonObject(it.toJson()+("extension" to JsonPrimitive(it.id))) }).toString()
        store().save(b,b.copy(note="updated"))
        assertEquals(listOf("a","b"),Json.parseToJsonElement(raw!!).jsonArray.map {it.jsonObject.getValue("extension").jsonPrimitive.content})
    }
    @Test fun pruneRequiresDurableListBeforeDeletingKeys(): Unit = runBlocking {
        val a=swap("open");val b=swap("done").copy(phase=Kiloswap.Phase.DONE)
        store().save(null,a);store().save(null,b); val old=raw
        ignoreListWrite=true; assertFails { store().prune(1000000) }; assertEquals(old,raw); assertNotNull(keys["done"])
        ignoreListWrite=false; store().prune(1000000)
        assertNull(keys["done"]);assertEquals(listOf(a),store().load());assertNotNull(keys["open"])
    }
    @Test fun cannotPublishWithoutVerifiedSecrets(): Unit = runBlocking {
        ignoreSecretWrite=true;assertFails {store().save(null,swap("a"))}; assertNull(raw)
        ignoreSecretWrite=false; keys["a"]="foreign"; assertFails {store().save(null,swap("a"))};assertEquals("foreign",keys["a"]);assertNull(raw)
    }
}
