package com.kilombino.kilowallet.core.ln

/** Optional native contract. A success callback must belong to this running node and
 * arrive only after normal daemon exit and closure of its database handles. StopDaemon
 * acknowledgement, an unavailable RPC, or an elapsed timeout do not satisfy it.
 * The currently pinned iPhone engine does not implement this contract. */
interface ClosedNodeExportEngine : LndEngine {
    fun stopAndAwaitDatabaseClosure(dir: String, cb: LndCallback)
}

/** Identity of the platform objects and directory actually passed to the engine at startup. */
internal class StartedNode(val engine: LndEngine, private val host: LndHost, val dir: String) {
    suspend fun requestMoveStop(expectedEngine: LndEngine, expectedHost: LndHost,
                                timeoutMs: Long = 60_000, stillCurrent: () -> Boolean) {
        fun checkSource() = check(engine === expectedEngine && host === expectedHost &&
            dir == expectedHost.dir && stillCurrent()) { "The running Lightning node changed. Nothing was moved." }
        checkSource()
        val exporter = engine as? ClosedNodeExportEngine
            ?: error("Moving this Lightning node to another phone is unavailable in this build.")
        Lnd.call(timeoutMs) { cb -> exporter.stopAndAwaitDatabaseClosure(dir, cb) }
        checkSource()
    }
}
