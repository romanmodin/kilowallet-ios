package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.wallet.AddressRow

/** Public address high-water marks only. Never stores seeds or private keys. */
internal class AddressBook(private val prefs: Prefs) {
    internal data class Progress(val receive: Int = 0, val change: Int = 0,
        val usedReceive: Int = 0, val usedChange: Int = 0)
    private fun key(zpub: String) = "addresses.v1.$zpub"
    fun read(zpub: String): Progress {
        val raw = prefs.get(key(zpub))
        val progress = if (raw == null) {
            // The old value was an address which may already have been displayed.
            val legacy = prefs.get("receiveIndex.$zpub")
            val next = if (legacy == null) 0 else (legacy.toIntOrNull()
                ?.takeIf { it in 0 until LIMIT } ?: error("Saved address progress is invalid.")) + 1
            Progress(receive = next)
        } else {
            decodeProgress(raw)
        }
        return validateProgress(progress)
    }

    private fun validateProgress(progress: Progress): Progress {
        require(listOf(progress.receive, progress.change, progress.usedReceive, progress.usedChange).all { it in 0..LIMIT }
            && progress.usedReceive <= progress.receive && progress.usedChange <= progress.change) {
            "Saved address progress is invalid."
        }
        return progress
    }

    internal fun decodeProgress(raw: String): Progress {
        val values = raw.split(":").map { it.toIntOrNull() ?: error("Saved address progress is invalid.") }
        require(values.size == 4) { "Saved address progress is invalid." }
        return validateProgress(Progress(values[0], values[1], values[2], values[3]))
    }

    /** Encrypted wallet backup: preserve already displayed/reserved indexes, not just chain history. */
    fun exportProgress(zpub: String): String {
        val progress = read(zpub)
        confirmLatest(zpub, progress)
        return encode(progress)
    }

    /** A restore can only advance existing counters, including the legacy receive index. */
    fun mergeProgress(zpub: String, incoming: Progress) {
        validateProgress(incoming)
        val current = read(zpub)
        val merged = Progress(maxOf(current.receive, incoming.receive), maxOf(current.change, incoming.change),
            maxOf(current.usedReceive, incoming.usedReceive), maxOf(current.usedChange, incoming.usedChange))
        if (merged != current) save(zpub, merged) else confirmLatest(zpub, current)
    }

    private fun encode(p: Progress) = listOf(p.receive, p.change, p.usedReceive, p.usedChange).joinToString(":")

    private fun save(zpub: String, p: Progress) {
        val k = key(zpub)
        val expected = encode(p)
        prefs.put(k, expected)
        prefs.flush()
        check(prefs.get(k) == expected) { "Address progress could not be saved." }
    }

    /** A prior write may still be visible in memory after the storage flush failed. */
    fun confirmLatest(zpub: String, expected: Progress) {
        prefs.flush()
        check(read(zpub) == expected) { "Address progress changed. Refresh and try again." }
    }

    fun observe(zpub: String, rows: List<AddressRow>) {
        val previous = read(zpub)
        rows.forEach { require(it.chainIndex in 0..1 && it.index in 0 until LIMIT) }
        val receive = maxOf(previous.usedReceive, rows.filter { it.chainIndex == 0 && it.isUsed }.maxOfOrNull { it.index + 1 } ?: 0)
        val change = maxOf(previous.usedChange, rows.filter { it.chainIndex == 1 && it.isUsed }.maxOfOrNull { it.index + 1 } ?: 0)
        val next = Progress(maxOf(previous.receive, receive), maxOf(previous.change, change), receive, change)
        if (next != previous) save(zpub, next)
    }
    fun next(zpub: String, chain: Int): Int {
        require(chain in 0..1)
        val p = read(zpub)
        return if (chain == 0) p.receive else p.change
    }
    fun checkAvailable(zpub: String, chain: Int, expected: Int) {
        require(chain in 0..1)
        val p = read(zpub)
        val next = if (chain == 0) p.receive else p.change
        val used = if (chain == 0) p.usedReceive else p.usedChange
        require(expected == next && next < LIMIT) { "Address progress changed. Refresh and try again." }
        require(next - used < GAP) {
            "20 unused ${if (chain == 0) "receive" else "change"} addresses have already been reserved. Refresh after a payment uses one before creating more."
        }
    }
    /** Durable reservation precedes display or broadcast; failed writes never return an address. */
    fun reserve(zpub: String, chain: Int, expected: Int) {
        checkAvailable(zpub, chain, expected)
        val p = read(zpub)
        save(zpub, if (chain == 0) p.copy(receive = expected + 1) else p.copy(change = expected + 1))
    }
    /** Reserve the entire watch-only batch before any script leaves this device. */
    fun reservePoolReceive(zpub: String, expected: Progress, used: Int, next: Int) {
        check(read(zpub) == expected) { "Address progress changed. Refresh and try again." }
        require(used in expected.usedReceive..LIMIT && next in 1..LIMIT)
        require(next > expected.receive && next > used && next - used <= GAP)
        save(zpub, expected.copy(receive = next, usedReceive = used))
    }
    companion object { const val GAP = 20; const val LIMIT = 10_000 }
}
