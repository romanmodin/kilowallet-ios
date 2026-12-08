package com.kilombino.kilowallet.app
import com.kilombino.kilowallet.core.chain.TransportFactory
import com.kilombino.kilowallet.core.jam.JoinMarket
import com.kilombino.kilowallet.core.wallet.Scanner
import kotlin.test.*
import java.lang.reflect.Proxy
import kotlinx.serialization.json.*
import com.kilombino.kilowallet.core.chain.LineTransport
class PublisherJamReplaceTest {
    private val keys = listOf(
        "zpub6rFR7y4Q2AijBEqTUquhVz398htDFrtymD9xYYfG1m4wAcvPhXNfE3EfH1r1ADqtfSdVCToUG868RvUUkgDKf31mGDtKsAYz2oz2AGutZYs",
        "zpub6rFR7y4Q2AijF6Gk1bofHLs1d66hKFamhXWdWBup1Em25wfabZqkDqvaieV63fDQFaYmaatCG7jVNUpUiM2hAMo6SAVHcrUpSnHDpNzucB7",
        "zpub6rFR7y4Q2AijHxf5H8YD9SZ1S1hrLi3PmbR9iJeVVZSJmK8R86EPCwBhyTaycoeXEVqLigViktQUy2tt3yLnvcZ7BcXz9QxHrLjaTeJn3xL",
        "zpub6rFR7y4Q2AijKtJ66XKz29oDCtvXLTHgJ71fjNCS5kWGi97AcTfHkPPxL9GNPzR2TaqfcJx2WrcfQEHCjx7LcJz3jwwvQm4D1fcW7aiGxfT",
        "zpub6rFR7y4Q2AijM8GBWicX3FmPEK8juiGC1TueN7qQzGFLTKQbFrQsgBwrco3DgKidS4DwYUC12UULUux5XvPtgzmy1HoDpDhGABnnEyBQzsL",
    )
    @Test fun replacingAndForgettingWatchExportLeaveHotWalletAndOtherCountersAlone() {
        val old = JoinMarket.Export("mainnet", keys, emptyList())
        val next = old.copy(xpubs = keys.reversed())
        val data=mutableMapOf(BalanceWatch.KEY_ON to "1","watch.list.wallet-fixture" to "hot","jam.used.fixture.0" to "7")
        val prefs=object: Prefs {override fun get(key:String)=data[key];override fun put(key:String,value:String?){if(value==null)data.remove(key) else data[key]=value}}
        val plat=Proxy.newProxyInstance(AppPlatform::class.java.classLoader,arrayOf(AppPlatform::class.java)){_,m,_->when(m.name){"getPrefs"->prefs;"getDemoScreen"->"fixture";"getLabConfig"->null;else->error("unexpected platform call "+m.name)}} as AppPlatform
        fun model()=JamModel(plat,Scanner(TransportFactory { _,_,_,_->error("unexpected transport") }),{error("unexpected network")},{10})
        val m=model()
        assertNull(m.import(old.encode()));val entry=listOf(BalanceWatch.Entry("synthetic",0,0))
        BalanceWatch.rememberEntries(prefs,jamWatchOwner(old),entry)
        assertNotNull(m.import("invalid import"));assertEquals(old,m.state.value.export)
        assertNull(m.import(next.encode()))
        assertNull(prefs.get("watch.list."+jamWatchOwner(old)))
        assertNull(prefs.get("watch.list."+jamWatchOwner(next)))
        val reopened=model();assertEquals(next,reopened.state.value.export)
        BalanceWatch.rememberEntries(prefs,jamWatchOwner(next),entry);reopened.forget()
        assertNull(model().state.value.export);assertNull(prefs.get("watch.list."+jamWatchOwner(next)))
        assertEquals("hot",prefs.get("watch.list.wallet-fixture"));assertEquals("7",prefs.get("jam.used.fixture.0"))
    }
    @Test fun backgroundCheckIgnoresLegacyListAndDiscardsReplacedWalletResponse() {
        val old = JoinMarket.Export("mainnet", keys, emptyList())
        val next = old.copy(xpubs = keys.reversed())
        val fixturePin = "ab".repeat(32)
        // BLAKE2b header vector at height 976086; exercise the real tip check without a connection.
        val fixtureHeader = "000000a0700c8b9690014507c6c277900d743ac3ed6d814f90772d060000000000000000670caeac2404c80798669b242623ea7310be8f47166168e9734baab9dec80446b2c2c66a2ad80019be9815dad0f4b1da0000000000000000b10cf8578500000000000000b2c2c66a7501000000000000000000000000000000000000d6e40e000000000000000000000000000000000000000000000000000000000000000000"
        val data = mutableMapOf("pin.fixture.invalid:1234" to fixturePin, BalanceWatch.KEY_ON to "1", JamModel.KEY_EXPORT to old.encode(),
            "watch.list.JAM" to "unowned,1,0", "server.host" to "fixture.invalid", "server.port" to "1234")
        val prefs = object : Prefs {
            override fun get(key: String) = data[key]
            override fun put(key: String, value: String?) { if (value == null) data.remove(key) else data[key] = value }
        }
        BalanceWatch.rememberEntries(prefs, jamWatchOwner(old), listOf(BalanceWatch.Entry("old-fixture", 25, 0)))
        val queries = mutableListOf<String>()
        val transport = object : LineTransport {
            override val fingerprint = fixturePin
            lateinit var request: JsonObject
            override fun writeLine(line: String) { request = Json.parseToJsonElement(line).jsonObject }
            override fun readLine(): String {
                val result: JsonElement = when (val method = request.getValue("method").jsonPrimitive.content) {
                    "server.version" -> buildJsonArray { add("fixture"); add("1.4") }
                    "blockchain.headers.subscribe" -> buildJsonObject { put("hex", fixtureHeader); put("height", 976086) }
                    "blockchain.scripthash.listunspent" -> {
                        queries += request.getValue("params").jsonArray.single().jsonPrimitive.content
                        prefs.put(JamModel.KEY_EXPORT, next.encode())
                        BalanceWatch.forget(prefs, jamWatchOwner(old))
                        buildJsonArray {}
                    }
                    else -> error("Unexpected call: $method")
                }
                return buildJsonObject { put("id", request.getValue("id")); put("result", result) }.toString()
            }
            override fun close() {}
        }
        val factory = TransportFactory { host,_,_,_ -> check(host == "fixture.invalid"); transport }
        val plat = Proxy.newProxyInstance(AppPlatform::class.java.classLoader, arrayOf(AppPlatform::class.java)) { _, method, _ ->
            when (method.name) { "getPrefs" -> prefs; "getTransports" -> factory; else -> error(method.name) }
        } as AppPlatform
        assertEquals(emptyList(), BalanceWatch.check(plat))
        assertEquals(listOf("old-fixture"), queries)
        assertNull(data["watch.list." + jamWatchOwner(old)])
        assertNull(data["watch.list." + jamWatchOwner(next)])
        assertEquals(next, JamModel.load(prefs))
    }
}
