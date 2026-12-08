package com.kilombino.kilowallet.app

/**
 * v1.7.2 persists holds under device-wide kw.roblo.roblo.ln.<payment hash>, with no wallet ID.
 * Do not query an arbitrary node or treat a missing-payment response as a terminal payment outcome.
 * Requalify the embedded Lightning bridge when upstream ships ownership and restore evidence.
 */
internal object RobloTaggedHoldPolicy {
    const val unavailable = "Embedded ROBLO Lightning is unavailable: this version cannot verify the wallet that owns a payment hold."
    val bridgeFeatures = listOf("walletPay", "walletAddress")
    fun backgroundFinished(readKeys: () -> Set<String>): Boolean = try {
        readKeys().none { it.startsWith("kw.roblo.roblo.ln.") }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
      catch (_: Exception) { false }
}
