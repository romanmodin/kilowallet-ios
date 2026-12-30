package com.kilombino.kilowallet.app

import platform.Foundation.NSLock

internal actual class WatchRegistrationLock actual constructor() {
    private val gate = NSLock()
    actual fun <T> locked(block: () -> T): T {
        gate.lock()
        return try { block() } finally { gate.unlock() }
    }
}
