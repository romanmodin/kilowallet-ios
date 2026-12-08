package com.kilombino.kilowallet.app

/** Used only by a validated engine-wallet platform. Never migrate a device-wide trade implicitly. */
internal class KiloswapWalletSecrets(
    private val walletId: String,
    private val legacyListPresent: () -> Boolean,
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
) {
    fun checkLegacy() = check(!legacyListPresent()) { "Cannot identify the owner of existing Kiloswap trades." }
    private fun key(name: String): String {
        if (!name.startsWith("kiloswap.")) return name
        checkLegacy()
        return "kiloswap-wallet.$walletId.$name"
    }
    fun get(name: String) = read(key(name))
    fun put(name: String, value: String?) = write(key(name), value)
}
