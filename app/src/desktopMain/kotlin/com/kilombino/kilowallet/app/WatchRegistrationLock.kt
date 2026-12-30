package com.kilombino.kilowallet.app

internal actual class WatchRegistrationLock actual constructor() {
    private val gate = Any()
    actual fun <T> locked(block: () -> T): T = synchronized(gate, block)
}
