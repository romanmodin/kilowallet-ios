package com.kilombino.kilowallet.app

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/** Temporary publisher guard until a verified tag can reconcile wallet-owned ROBLO holds. */
internal object RobloBackupBoundary {
    fun blocks(app: JsonObject?, hasUnscopedData: () -> Boolean): Boolean {
        if (app?.containsKey("roblo") == true) return true
        return try { hasUnscopedData() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { true }
    }
}
