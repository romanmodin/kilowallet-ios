package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import com.kilombino.kilowallet.core.chain.isOnionHost
import com.kilombino.kilowallet.core.tor.Tor
import com.kilombino.kilowallet.core.wallet.AddressRow
import com.kilombino.kilowallet.core.wallet.formatSats

/** Ephemeral permit for one background refresh. Expiry is serialized with publication. */
class BalanceWatchRefreshPermit {
    internal var expired = false // accessed only under BalanceWatch's gate
    fun expire() = BalanceWatch.expire(this)
    fun isActive(): Boolean = BalanceWatch.isActive(this)
}

/**
 * "Tell me when the balance changes" with the app closed (Android's WatchService + Notifier, as far
 * as iOS lets an app): after each scan the app keeps the wallet's addresses (used ones and the
 * unused window) with what each holds; iOS's background refresh (BGAppRefreshTask, when iOS decides,
 * about 30 s) asks the server for their coins and says, with a local notification, what changed:
 * a payment in the mempool, one confirmed, or one sent. Nothing secret is kept: scripthashes and
 * amounts, as the scan already shows.
 *
 * Not when the server is reached through Tor (an onion, or "Connect to the server through Tor"):
 * Tor doesn't come up in a background refresh's half minute, and nothing goes without it.
 */
object BalanceWatch {
    const val KEY_ON = "watch.notify"
    private const val KEY_LIST = "watch.list."
    private val gate = WatchRegistrationLock()
    internal fun expire(permit: BalanceWatchRefreshPermit) = gate.locked { permit.expired = true }
    internal fun isActive(permit: BalanceWatchRefreshPermit): Boolean = gate.locked { !permit.expired }
    // Process-local identities, never persisted: an outstanding response cannot survive an
    // opt-out/re-enable, same-byte registration replacement or another accepted refresh.
    private var session = Any()
    private val owners = mutableMapOf<String, Any>()
    private fun currentWallets(p: Prefs) = WalletCatalog(p, migrateLegacy = false).value.wallets.map { it.id }
    private data class Snapshot(val kind: String, val raw: String, val entries: List<Entry>, val session: Any, val owner: Any)
    private data class Route(val endpoint: NodeEndpoint, val pinned: String?, val direct: Boolean)
    private data class Capture(val snapshots: List<Snapshot>, val route: Route)

    // User settings changes must use this short critical section. Invalidate every captured
    // observation even if settings are changed back to their previous values (A-B-A).
    // The callback must do local preference writes only, never network work.
    fun <T> changeRoute(change: () -> T): T = gate.locked {
        session = Any()
        change()
    }

    fun syncElectrumTorPreference(p: Prefs) = gate.locked {
        val on = p.get("tor.electrum") == "1"
        if (Tor.electrum != on) {
            session = Any()
            Tor.electrum = on
        }
    }

    private fun route(p: Prefs): Route {
        val host = p.get("server.host")
        val port = p.get("server.port")?.toIntOrNull()
        val endpoint = if (host != null && port != null) NodeEndpoint(host, port, true) else NodeEndpoint.DEFAULT
        return Route(endpoint, p.get("pin.${endpoint.host}:${endpoint.port}"),
            !isOnionHost(endpoint.host) && !Tor.electrum && p.get("tor.electrum") != "1")
    }

    private fun capture(p: Prefs, permit: BalanceWatchRefreshPermit): Capture? = gate.locked {
        if (permit.expired || !enabled(p)) return@locked null
        val ids = currentWallets(p)
        owners.keys.retainAll(ids.toSet())
        val snapshots = ids.mapNotNull { id ->
            val raw = p.get(KEY_LIST + id) ?: return@mapNotNull null
            val entries = decodeRegistration(raw) ?: return@mapNotNull null
            Snapshot(id, raw, entries, session, owners.getOrPut(id) { Any() })
        }
        if (snapshots.isEmpty()) null else Capture(snapshots, route(p))
    }

    // Called only while the gate is held; never do network work in this section.
    private fun current(p: Prefs, s: Snapshot, capturedRoute: Route): Boolean =
        enabled(p) && session === s.session && route(p) == capturedRoute && owners[s.kind] === s.owner &&
            p.get(KEY_LIST + s.kind) == s.raw && s.kind in currentWallets(p)

    private fun rememberLocked(p: Prefs, kind: String, rows: List<AddressRow>) {
        if (!enabled(p) || kind !in currentWallets(p)) return
        owners[kind] = Any()
        p.put(KEY_LIST + kind, encode(rows.map { Entry(it.scriptHash, it.confirmed, it.unconfirmed) }))
    }

    fun setEnabled(p: Prefs, on: Boolean, kind: String?, rows: List<AddressRow>, knownIds: List<String>) =
        gate.locked {
            session = Any()
            owners.clear()
            p.put(KEY_ON, if (on) "1" else null)
            if (on) kind?.let { rememberLocked(p, it, rows) }
            else (knownIds + runCatching { currentWallets(p) }.getOrDefault(emptyList())).distinct()
                .forEach { p.put(KEY_LIST + it, null) }
        }

    // Keep successful catalog removal and forgetting the registration in the same critical
    // section as refresh publication. A failed catalog removal leaves its registration intact.
    fun removeWallet(p: Prefs, kind: String, remove: () -> Unit) = gate.locked {
        remove()
        owners.remove(kind)
        p.put(KEY_LIST + kind, null)
    }

    /** One address: its scripthash, confirmed and unconfirmed sats. */
    data class Entry(val s: String, val c: Long, val u: Long)

    fun enabled(p: Prefs) = p.get(KEY_ON) == "1"

    /** Kept after a scan of the catalog wallet identified by [kind]. */
    fun remember(p: Prefs, kind: String, rows: List<AddressRow>) = gate.locked {
        rememberLocked(p, kind, rows)
    }

    fun forget(p: Prefs, kind: String) = gate.locked {
        owners.remove(kind)
        p.put(KEY_LIST + kind, null)
    }

    fun encode(list: List<Entry>): String = list.joinToString(";") { "${it.s},${it.c},${it.u}" }
    fun decode(text: String?): List<Entry> = text?.split(';')?.mapNotNull { e ->
        val f = e.split(','); if (f.size != 3) null else runCatching { Entry(f[0], f[1].toLong(), f[2].toLong()) }.getOrNull()
    } ?: emptyList()

    // A saved watch cache is public-only, but a partially decoded or overflowing cache must
    // not be queried, overwritten, or mistaken for a genuine balance change. Leave its bytes
    // untouched until a foreground scan replaces the whole registration. A signed unconfirmed
    // delta is valid (a mempool spend); confirmed and combined balances cannot be negative.
    private fun decodeRegistration(raw: String): List<Entry>? {
        val entries = mutableListOf<Entry>()
        val scripts = mutableSetOf<String>()
        var confirmed = 0L
        var total = 0L
        for (row in raw.split(';')) {
            val f = row.split(',')
            if (f.size != 3 || f[0].length != 64 ||
                !f[0].all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } ||
                !scripts.add(f[0].lowercase())) return null
            val c = f[1].toLongOrNull() ?: return null
            val u = f[2].toLongOrNull() ?: return null
            if (c < 0 || u < -c || u > Long.MAX_VALUE - c) return null
            val balance = c + u
            if (c > Long.MAX_VALUE - confirmed || balance > Long.MAX_VALUE - total) return null
            confirmed += c
            total += balance
            entries += Entry(f[0], c, u)
        }
        return entries.takeIf { it.isNotEmpty() }
    }

    /**
     * What changed between [old] and [now] (scripthash → confirmed, unconfirmed), in the words of
     * Android's notifications. Empty when nothing did.
     */
    fun changes(old: List<Entry>, now: Map<String, Pair<Long, Long>>): List<String> {
        val oc = old.sumOf { it.c }; val ou = old.sumOf { it.u }
        val nc = old.sumOf { now[it.s]?.first ?: it.c }; val nu = old.sumOf { now[it.s]?.second ?: it.u }
        val before = oc + ou; val after = nc + nu
        return when {
            after > before && nu > ou -> listOf("New incoming payment in the mempool: +${formatSats(after - before)} sats")
            after > before -> listOf("Received: +${formatSats(after - before)} sats (confirmed)")
            after < before -> listOf("Sent: −${formatSats(before - after)} sats")
            nc > oc -> listOf("Confirmed: ${formatSats(nc - oc)} sats")
            else -> emptyList()
        }
    }

    /**
     * The background check itself (blocking): every kept address list, against the wallet's server
     * with its pinned certificate. Enqueue each notification in the same short critical section
     * as its guarded preference update. OS delivery itself remains outside our control.
     * The notifier must enqueue synchronously without re-entering BalanceWatch.
     */
    fun check(platform: AppPlatform, permit: BalanceWatchRefreshPermit = BalanceWatchRefreshPermit(),
              notify: (String) -> Unit) {
        val p = platform.prefs
        val captured = capture(p, permit) ?: return
        val snapshots = captured.snapshots
        val route = captured.route
        if (!route.direct || !gate.locked { !permit.expired && snapshots.any { current(p, it, route) } }) return
        val client = ElectrumClient(route.endpoint, route.pinned, platform.transports)
        try {
            client.connect()
            for (snapshot in snapshots) {
                if (!gate.locked { !permit.expired && current(p, snapshot, route) }) continue
                val old = snapshot.entries
                val coins = try {
                    client.listUnspentManyForBalanceWatch(old.map { it.s })
                } catch (_: ElectrumClient.InvalidBalanceWatchObservation) {
                    // All JSON-RPC replies for this observation were received before validation.
                    // Keep this wallet's baseline, but allow other wallets to refresh.
                    continue
                }
                if (coins.size != old.size) continue
                val now = old.mapIndexed { i, e ->
                    val u = coins.getOrNull(i).orEmpty()
                    e.s to (u.filter { it.height > 0 }.sumOf { it.value } to u.filter { it.height <= 0 }.sumOf { it.value })
                }.toMap()
                val next = encode(old.map { Entry(it.s, now[it.s]!!.first, now[it.s]!!.second) })
                val messages = changes(old, now)
                gate.locked {
                    if (permit.expired || !current(p, snapshot, route)) return@locked
                    // Advance the owner even if bytes are identical: overlapping refreshes with
                    // the same snapshot must not both publish or let an older result win later.
                    owners[snapshot.kind] = Any()
                    p.put(KEY_LIST + snapshot.kind, next)
                    if (p.get(KEY_LIST + snapshot.kind) == next) messages.forEach(notify)
                }
            }
        } finally { runCatching { client.close() } }
    }
}
