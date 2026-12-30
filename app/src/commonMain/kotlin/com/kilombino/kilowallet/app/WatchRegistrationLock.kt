package com.kilombino.kilowallet.app

/** A short, shared synchronous critical section; never held during a server request. */
internal expect class WatchRegistrationLock() {
    fun <T> locked(block: () -> T): T
}
