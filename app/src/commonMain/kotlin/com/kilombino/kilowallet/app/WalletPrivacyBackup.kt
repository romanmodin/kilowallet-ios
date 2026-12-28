package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Wallet-scoped script reservations, independent of paid pool labels and removable round history. */
internal class PoolDisclosureHistory(private val prefs: Prefs) {
    private fun key(owner: String) =
        "kilojoin.disclosed." + Hashes.sha256(owner.encodeToByteArray()).toHex().take(12)

    private fun valid(script: String): Boolean =
        script.matches(Regex("(0014[0-9a-f]{40}|5120[0-9a-f]{64})"))

    fun validate(scripts: Collection<String>): Set<String> {
        require(scripts.all(::valid)) { "Invalid disclosed pool address." }
        return scripts.toSet()
    }

    fun read(owner: String): Set<String> {
        val raw = prefs.get(key(owner))
        return if (raw.isNullOrEmpty()) emptySet() else validate(raw.split(','))
    }

    /** Called under the model's checkpoint lock; never remove an older reservation. */
    fun merge(owner: String, scripts: Collection<String>) {
        val incoming = validate(scripts)
        val kept = read(owner)
        val all = kept + incoming
        if (all != kept) prefs.put(key(owner), all.sorted().joinToString(","))
        prefs.flush()
        check(read(owner) == all) { "Pool address reservation could not be verified." }
    }

    fun export(owner: String): Set<String> {
        val snapshot = read(owner)
        prefs.flush()
        check(read(owner) == snapshot) { "Pool address reservation changed during backup." }
        return snapshot
    }
}

/**
 * Optional encrypted .kab section, deliberately scoped to the seed-derived wallet identity.
 * No engine files, seeds, sessions, pending payments or frozen policies are copied or replaced.
 */
internal class WalletPrivacyBackup(private val prefs: Prefs) {
    private val addresses = AddressBook(prefs)
    private val disclosed = PoolDisclosureHistory(prefs)

    private fun identity(key: String) = Hashes.sha256(key.encodeToByteArray()).toHex()
    private fun string(value: JsonElement?): String {
        require(value is JsonPrimitive && value.isString) { "Invalid wallet privacy backup." }
        return value.content
    }

    fun export(owner: String, taproot: String?): JsonObject {
        val nativeProgress = addresses.exportProgress(owner)
        val scripts = disclosed.export(owner)
        val values = linkedMapOf<String, JsonElement>(
            "version" to JsonPrimitive(1),
            "wallet" to JsonPrimitive(identity(owner)),
            "native" to JsonPrimitive(nativeProgress),
            "disclosed" to JsonArray(scripts.sorted().map { JsonPrimitive(it) })
        )
        if (taproot != null) values["taproot"] = JsonObject(mapOf(
            "wallet" to JsonPrimitive(identity(taproot)),
            "progress" to JsonPrimitive(addresses.exportProgress(taproot))
        ))
        return JsonObject(values)
    }

    /** Input must use the keys rederived from the authenticated backup's own recovery words. */
    fun merge(owner: String, derivedTaproot: String?, raw: JsonElement?) {
        if (raw == null) return // Older/Android files need no publisher section.
        require(raw is JsonObject && raw["version"] == JsonPrimitive(1) &&
            string(raw["wallet"]) == identity(owner)) { "Wallet privacy backup belongs to another wallet or version." }
        val native = addresses.decodeProgress(string(raw["native"]))
        val scripts = raw["disclosed"] as? JsonArray ?: error("Invalid disclosed pool addresses.")
        val incoming = disclosed.validate(scripts.map(::string))
        val tap = raw["taproot"]?.let {
            require(it is JsonObject && derivedTaproot != null &&
                string(it["wallet"]) == identity(derivedTaproot)) { "Taproot backup belongs to another wallet." }
            addresses.decodeProgress(string(it["progress"]))
        }
        // Validate every incoming field and all affected local states before the first write.
        addresses.read(owner)
        if (tap != null) addresses.read(requireNotNull(derivedTaproot))
        disclosed.read(owner)
        // Failure after a write may leave an additional reservation, never roll it back.
        // The caller must abort restore before seed/catalog mutation if any storage operation fails.
        disclosed.merge(owner, incoming)
        addresses.mergeProgress(owner, native)
        if (tap != null) addresses.mergeProgress(requireNotNull(derivedTaproot), tap)
    }
}
