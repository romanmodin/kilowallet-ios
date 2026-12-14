package com.kilombino.kilowallet.core.ln

/** Identity of the platform objects and directory actually passed to the engine at startup. */
internal class StartedNode(val engine: LndEngine, private val host: LndHost, val dir: String) {
    suspend fun requestMoveStop(expectedEngine: LndEngine, expectedHost: LndHost,
                                timeoutMs: Long = 60_000, stillCurrent: () -> Boolean) {
        fun checkSource() = check(engine === expectedEngine && host === expectedHost &&
            dir == expectedHost.dir && stillCurrent()) { "The running Lightning node changed. Nothing was moved." }
        checkSource()
        Lnd.call(timeoutMs) { cb -> engine.call("stopDaemon", ByteArray(0), cb) }
        checkSource()
    }
}
