package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.ln.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class StartedNodeTest {
    private class Host(override var dir: String = "/fixture/A") : LndHost {
        override fun writeText(path: String, text: String) = error("unexpected write")
        override fun readBytes(path: String): ByteArray? = error("unexpected read")
        override fun writeBytes(path: String, bytes: ByteArray) = error("unexpected write")
        override fun exists(path: String): Boolean = error("unexpected lookup")
        override fun delete(path: String) = error("unexpected delete")
        override fun tail(path: String, maxBytes: Int): String? = null
        override fun resolve(host: String) = emptyList<String>()
        override fun http(method: String, url: String, body: String?): Pair<Int,String> = error("unexpected network")
        override fun nowSeconds() = 0L
    }
    private class Engine(val reply: (LndCallback) -> Unit) : ClosedNodeExportEngine {
        var stops = 0
        override fun start(args: String, cb: LndCallback) = error("unexpected start")
        override fun stream(method: String, request: ByteArray, cb: LndCallback) = error("unexpected stream")
        override fun call(method: String, request: ByteArray, cb: LndCallback) = error("ordinary RPC must not authorize export")
        override fun stopAndAwaitDatabaseClosure(dir: String, cb: LndCallback) {
            assertEquals("/fixture/A", dir); stops++; reply(cb)
        }
    }
    @Test fun ordinaryEngineCannotStartExportOrStopNode() = runBlocking {
        val host = Host(); val backing = Engine { error("must not stop") }
        val legacy = object : LndEngine by backing {}
        assertFailsWith<IllegalStateException> {
            StartedNode(legacy,host,host.dir).requestMoveStop(legacy,host) { true }
        }
        assertEquals(0,backing.stops)
    }

    @Test fun packingWaitsForClosureNotification() = runBlocking {
        val host = Host(); val pending = CompletableDeferred<LndCallback>()
        val engine = Engine { pending.complete(it) }
        val move = async(start = CoroutineStart.UNDISPATCHED) {
            StartedNode(engine,host,host.dir).requestMoveStop(engine,host) { true }
        }
        val callback = pending.await()
        assertFalse(move.isCompleted)
        callback.onResponse(null)
        move.await()
        assertEquals(1,engine.stops)
    }

    @Test fun successRequiresAcknowledgementFromOriginalEngine() = runBlocking {
        val host = Host(); val engine = Engine { it.onResponse(null) }
        StartedNode(engine,host,host.dir).requestMoveStop(engine,host) { true }
        assertEquals(1, engine.stops)
    }
    @Test fun wrongHostDirectoryEngineOrSessionNeverSendsStop() = runBlocking {
        val host = Host(); val engine = Engine { it.onResponse(null) }; val other = Engine { error("wrong engine") }
        val node = StartedNode(engine,host,host.dir)
        assertFailsWith<IllegalStateException> { node.requestMoveStop(other,host) { true } }
        assertFailsWith<IllegalStateException> { node.requestMoveStop(engine,Host()) { true } }
        assertFailsWith<IllegalStateException> { node.requestMoveStop(engine,host) { false } }
        host.dir = "/fixture/B"
        assertFailsWith<IllegalStateException> { node.requestMoveStop(engine,host) { true } }
        assertEquals(0,engine.stops); assertEquals(0,other.stops)
    }
    @Test fun rejectedOrSilentRpcDoesNotReturnSuccess() = runBlocking {
        val host = Host()
        for (e in listOf(Engine { it.onError("fixture rejection") }, Engine { })) {
            assertFailsWith<LndError> { StartedNode(e,host,host.dir).requestMoveStop(e,host,100) { true } }
            assertEquals(1,e.stops)
        }
    }
    @Test fun sourceChangingDuringRpcDoesNotAuthorizePacking() = runBlocking {
        val host = Host(); var current = true; val e = Engine { current = false; it.onResponse(null) }
        assertFailsWith<IllegalStateException> { StartedNode(e,host,host.dir).requestMoveStop(e,host) { current } }
        assertEquals(1,e.stops)
    }
}
