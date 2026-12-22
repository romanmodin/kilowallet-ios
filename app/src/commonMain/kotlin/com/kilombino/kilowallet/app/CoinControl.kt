package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.wallet.SpendableUtxo
import com.kilombino.kilowallet.core.wallet.SendPlanner
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

fun SpendableUtxo.coinId(): String = "${txid.lowercase()}:$vout"

/** Frozen outputs are local policy, scoped by canonical account identity. Never silently reset corrupt policy. */
internal class FrozenCoins(private val prefs: Prefs) {
    // If a checkpoint fails, the cache can disagree with disk. Block policy-dependent
    // operations for that account until a new session can reload its persisted state.
    private val unconfirmed = MutableStateFlow(emptySet<String>())
    private fun key(zpub: String) = "frozen.v1." + WalletCatalog.idFor(zpub)
    private fun undoKey(k: String) = k + ".undo"

    private fun decode(raw: String?): Set<String> {
        if (raw == null) return emptySet()
        return Json.parseToJsonElement(raw).jsonArray.map {
            it.jsonPrimitive.content.also(::checkId)
        }.toSet()
    }

    private fun encode(ids: Set<String>) = JsonArray(ids.sorted().map(::JsonPrimitive)).toString()

    private fun checkpoint(key: String, value: String?) {
        prefs.put(key, value)
        prefs.flush()
        check(prefs.get(key) == value) { "Wallet storage is unavailable. Restart the app." }
    }

    fun read(zpub: String): Set<String> {
        val k = key(zpub)
        check(k !in unconfirmed.value) { "Wallet storage is unavailable. Restart the app." }
        // Another account can flush a buffered write. An interrupted removal must
        // never relax policy just because the primary value reached disk.
        return decode(prefs.get(k)) + decode(prefs.get(undoKey(k)))
    }

    fun set(zpub: String, id: String, frozen: Boolean): Set<String> {
        checkId(id)
        val k = key(zpub)
        val previous = read(zpub)
        val next = if (frozen) previous + id else previous - id
        val removing = !frozen && id in previous
        val undo = undoKey(k)
        val recover = prefs.get(undo) != null
        unconfirmed.update { it + k }
        if (removing) checkpoint(undo, encode(previous))
        try {
            checkpoint(k, encode(next))
            // Clear only after the full effective set has been checkpointed.
            if (removing || recover) checkpoint(undo, null)
        } catch (failure: Exception) {
            // Also restore the legacy reader's view when storage permits. The
            // in-session block remains even if this compensation succeeds.
            if (removing) runCatching { checkpoint(k, encode(previous)) }
            throw failure
        }
        unconfirmed.update { it - k }
        return next
    }

    fun clear(zpub: String) {
        val k = key(zpub)
        prefs.put(k, null)
        prefs.put(undoKey(k), null)
    }
    private fun checkId(id: String) {
        val pieces = id.split(':')
        require(pieces.size == 2 && pieces[0].matches(Regex("[0-9a-f]{64}")) &&
            pieces[1].toIntOrNull()?.let { it >= 0 && it.toString() == pieces[1] } == true) { "Invalid frozen coin record." }
    }
}

/** null selection means automatic; an empty manual selection must never fall back to automatic. */
internal fun eligibleCoins(coins: List<SpendableUtxo>, frozen: Set<String>, selected: Set<String>?): List<SpendableUtxo> {
    SendPlanner.validateCoins(coins)
    if (selected != null) {
        require(selected.isNotEmpty()) { "Select at least one unfrozen coin." }
        require(selected.intersect(frozen).isEmpty()) { "A selected coin is frozen. Review your selection." }
        require(coins.map { it.coinId() }.toSet().containsAll(selected)) { "A selected coin is no longer available. Refresh and select again." }
    }
    return coins.filter { it.coinId() !in frozen && (selected == null || it.coinId() in selected) }
}
