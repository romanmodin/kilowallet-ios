package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.ln.Kiloswap.Swap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

// One store per wallet model. Always operate on a complete persisted snapshot, never the UI list.
internal class KiloswapRecords(
    val readList: () -> String?, val putList: (String) -> Unit,
    val readSecret: (String) -> String?, val putSecret: (String, String?) -> Unit,
    val publish: (List<Swap>) -> Unit,
    private val mutex: Mutex = Mutex(),
) {
    companion object {
        fun forWallet(scoped: AppPlatform, owner: () -> Unit, mutex: Mutex, publish: (List<Swap>) -> Unit) =
            KiloswapRecords(
                { owner(); scoped.prefs.get(KiloswapModel.K_LIST) },
                { owner(); scoped.prefs.put(KiloswapModel.K_LIST, it) },
                { owner(); scoped.secretGet("kiloswap.$it") },
                { id, value -> owner(); scoped.secretPut("kiloswap.$id", value) }, publish, mutex)
    }

    // A .kab does not carry swap claim secrets. Serialize the final check and file handoff
    // with swap writes, including when a swap starts while the archive is being encrypted.
    suspend fun handOffBackupIfSettled(handoff: () -> Unit): Boolean = mutex.withLock {
        if (!settled()) return@withLock false
        handoff()
        true
    }

    // Never queue a destructive request that could run after the selected wallet changes.
    fun tryRemoveIfSettled(remove: () -> Unit): Boolean {
        if (!mutex.tryLock()) return false
        try {
            if (!settled()) return false
            remove()
            return true
        } finally { mutex.unlock() }
    }

    private fun settled(): Boolean = try { snapshot().none { it.swap.open } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }

    private data class Row(val raw: JsonObject, val swap: Swap)
    private val keyHex = Regex("[0-9a-fA-F]{64}")
    private fun snapshot(): List<Row> {
        val raw = readList() ?: return emptyList()
        val seen = mutableSetOf<String>()
        return Json.parseToJsonElement(raw).jsonArray.map {
            val obj = it.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            check(id.isNotBlank() && seen.add(id)) { "Invalid or duplicate Kiloswap record." }
            val parts = readSecret(id)?.split(':')
            check(parts != null && parts.size == 2 && parts.all(keyHex::matches)) {
                "Cannot read all Kiloswap secrets. Unlock this device and try again."
            }
            Row(obj, Swap.fromJson(obj, parts[0], parts[1]))
        }
    }
    private fun show(rows: List<Row>) = rows.map { it.swap }.sortedByDescending { it.created }.also(publish)
    private fun commit(rows: List<Row>) {
        val raw = JsonArray(rows.map { it.raw }).toString()
        putList(raw)
        check(readList() == raw) { "Could not verify saved Kiloswap records." }
        show(rows)
    }
    suspend fun load(): List<Swap> = mutex.withLock { show(snapshot()) }

    // null expected means a new record. A stale follow/payment callback cannot regress a newer state.
    suspend fun save(expected: Swap?, next: Swap) = mutex.withLock {
        val rows = snapshot()
        val old = rows.singleOrNull { it.swap.id == next.id }
        check(old?.swap == expected) { "This Kiloswap record changed. Reopen it before continuing." }
        check(next.id.isNotBlank() && keyHex.matches(next.preimage) && keyHex.matches(next.claimKey))
        val secret = next.preimage + ":" + next.claimKey
        val prior = readSecret(next.id)
        check(prior == secret || (prior == null && old == null)) { "Conflicting Kiloswap secret." }
        if (prior == null) putSecret(next.id, secret)
        check(readSecret(next.id) == secret) { "Could not verify the saved Kiloswap secret." }
        val row = Row(JsonObject(old?.raw.orEmpty() + next.toJson()), next)
        commit(if (old == null) rows + row else rows.map { if (it === old) row else it })
    }
    suspend fun prune(now: Long) = mutex.withLock {
        val rows = snapshot()
        val (gone, keep) = rows.partition { !it.swap.open && now - it.swap.created > 7 * 86400 }
        if (gone.isNotEmpty()) {
            commit(keep)
            gone.forEach { putSecret(it.swap.id, null) }
        } else show(rows)
        Unit
    }
}
