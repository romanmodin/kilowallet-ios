package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Bip32
import com.kilombino.kilowallet.core.crypto.Bip32Priv
import com.kilombino.kilowallet.core.crypto.Bip39
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.crypto.ScriptType
import com.kilombino.kilowallet.core.kilojoin.NostrEvent
import com.kilombino.kilowallet.core.kilojoin.PoolAddresses
import com.kilombino.kilowallet.core.kilojoin.PoolPayment
import com.kilombino.kilowallet.core.kilojoin.PoolSession
import com.kilombino.kilowallet.core.kilojoin.PoolTx
import com.kilombino.kilowallet.core.kilojoin.PoolType
import com.kilombino.kilowallet.core.kilojoin.PooledCoins
import com.kilombino.kilowallet.core.kilojoin.Protocol
import com.kilombino.kilowallet.core.kilojoin.RelayClient
import com.kilombino.kilowallet.core.platform.ioDispatcher
import com.kilombino.kilowallet.core.wallet.SpendableUtxo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.resume

internal fun findBuriedConflict(
    coins: List<PoolTx.Coin>, expectedTxid: String, isUnspent: (PoolTx.Coin, String) -> Boolean,
    history: (String) -> List<ElectrumClient.HistoryItem>, transaction: (String) -> String, height: () -> Int
): String? {
    for (coin in coins) {
        val sh = Address.electrumScriptHash(coin.script)
        fun unspent() = isUnspent(coin, sh)
        if (unspent()) continue
        val first = history(sh)
        if (first.any { it.txid == expectedTxid }) continue
        val tip = height()
        for (entry in first) {
            if (entry.txid == expectedTxid || entry.txid == coin.txid ||
                entry.height !in 1..(tip - PoolSession.REQUIRED_CONFIRMATIONS + 1)) continue
            val raw = transaction(entry.txid)
            if (!matchesConflict(raw, entry.txid, coin, expectedTxid)) continue
            // Re-read after fetching the bytes. A disappeared, moved or shallow
            // history entry or a restored output invalidates the observation.
            val latest = history(sh)
            if (entry in latest && latest.none { it.txid == expectedTxid } && !unspent() &&
                height() - entry.height + 1 >= PoolSession.REQUIRED_CONFIRMATIONS)
                return entry.txid
        }
    }
    return null
}

internal fun matchesConflict(raw: String, listedId: String, coin: PoolTx.Coin, expectedId: String): Boolean {
    if (listedId == expectedId || listedId == coin.txid) return false
    return runCatching {
        val tx = com.kilombino.kilowallet.core.crypto.TxParse.parse(raw)
        com.kilombino.kilowallet.core.crypto.TxParse.txid(tx) == listedId &&
            tx.inputs.any { it.txid == coin.txid && it.vout == coin.vout }
    }.getOrDefault(false)
}

/** Where a seat's equal outputs go: this wallet's fresh addresses, a watch-only key's, or (a payment) the recipients'. */
enum class PoolDest { HOT, WATCH, PAY }

/** A payment typed in SEND, to be paid through a new pool: each recipient's address and amount. */
data class PoolPayRequest(val recipients: List<Pair<String, Long>>, val feeRate: Double)

/** What the KILOJOIN screens show. [rev] moves on every change of a round (the states change in place). */
data class PoolsUi(
    val enabled: Boolean = false,
    val rounds: List<PoolSession.State> = emptyList(),
    val rev: Long = 0,
    val open: List<Protocol.Terms>? = null,
    val loading: Boolean = false,
    val relayError: String? = null,
    /** Something long is being done (keys, a pool's announcement): its description. */
    val busy: String? = null,
    val message: String? = null,
    /** The watch-only key equal outputs may go to (a zpub of native SegWit addresses), if set. */
    val watchKey: String? = null,
    val pay: PoolPayRequest? = null,
)

/**
 * The app's side of Kilojoin, after the Android app's `coinjoin/CoinjoinHub.kt`: keeps every round
 * this wallet is in (saved, so a round survives the app being closed), runs their sessions while
 * the app runs, lists the open pools on the relay, and joins or opens pools with the user's coins.
 *
 * iOS has no long-running background service: rounds run while the app is open, and keep going
 * for the short time iOS lets an app finish its work after it leaves the screen. Each round is
 * signed by the user, after the app has checked the transaction ([PoolSession.checkPlan]).
 */
class PoolsModel(
    private val platform: AppPlatform,
    private val wallet: () -> UiState,
    /** The wallet's spendable coins, read from its server. */
    private val gatherCoins: suspend () -> List<SpendableUtxo>,
    /** Check coins against the transactions that made them before anything is signed for them. */
    private val verifyCoins: suspend (List<SpendableUtxo>) -> Unit,
    private val onRoundDone: () -> Unit,
    private val checkPolicy: (List<String>) -> Unit = {},
    /** Coins a JoinBlaket payment holds: not offered to a pool while it runs. */
    private val externalLocked: () -> Set<String> = { emptySet() },
    /** A JoinBlaket payment's change address: never handed to a seat. */
    private val externalScripts: () -> Set<List<Byte>> = { emptySet() },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = platform.prefs
    private val addresses = AddressBook(prefs)
    private val _state = MutableStateFlow(PoolsUi())
    val state: StateFlow<PoolsUi> = _state

    /** Replaced whole on every change, so the sessions' threads always read a complete map. */
    private var sessions: Map<String, PoolSession> = emptyMap()
    private var loadedFor: String? = null
    // Saves from different round coroutines must not overwrite a newer storage snapshot.
    private val checkpointLock = Mutex()
    private fun <T> withCheckpoint(block: () -> T): T {
        check(checkpointLock.tryLock()) { "Pool storage is busy. Try again." }
        return try { block() } finally { checkpointLock.unlock() }
    }
    private var discovery: kotlinx.coroutines.Job? = null
    private var watchEpoch = 0L
    private var discoveryEpoch = 0L

    // A wallet can be left and reopened while an old relay is still answering.
    private fun invalidateDiscovery() {
        discoveryEpoch++
        discovery?.cancel()
        discovery = null
        _state.update { it.copy(loading = false, open = null, relayError = null) }
    }


    private fun walletKey(zpub: String) = Hashes.sha256(zpub.encodeToByteArray()).toHex().take(12)
    private fun kSessions(zpub: String) = "kilojoin.sessions.${walletKey(zpub)}"
    private fun kWatch(zpub: String) = "kilojoin.watch.${walletKey(zpub)}"
    private fun kPooled(zpub: String) = "kilojoin.pooled.${walletKey(zpub)}"
    /** Where a seat's outputs go, under its key ([PoolSession.State.key]: the pool's id for its first seat). */
    private fun kDest(key: String) = "kilojoin.dest.$key"

    private val demo get() = platform.demoScreen != null

    // ------------------------------------------------------------------ loading and running

    /** Load this wallet's saved rounds (once per wallet) and start the ones still going. */
    fun attach() {
        val s = wallet()
        val zpub = s.zpub
        if (s.kind != WalletKind.HOT || zpub == null) { detach(); return }
        _state.update { it.copy(enabled = prefs.get(K_ENABLED) == "1" || demo, watchKey = prefs.get(kWatch(zpub))) }
        if (loadedFor == zpub) { startAll(); return }
        detach()
        val raw = prefs.get(kSessions(zpub))
        val weekAgo = NostrEvent.nowSeconds() - 7 * 86400
        val loaded = LinkedHashMap<String, PoolSession>()
        val disclosed = mutableListOf<ByteArray>()
        raw?.let { r ->
            runCatching { Json.parseToJsonElement(r).jsonArray }.getOrNull()?.forEach { e ->
                val st = runCatching { PoolSession.State.parse(e.jsonObject) }.getOrNull() ?: return@forEach
                st.restoreSignedReservation()
                disclosed += st.disclosedMixScripts
                if (st.done && st.created < weekAgo) return@forEach
                loaded[st.key] = PoolSession(env(st), st, platform.sockets)
            }
        }
        // Keep legacy disclosures before dropping old history.
        withCheckpoint {
            check(wallet().zpub == zpub) { "Wallet changed during pool attachment." }
            rememberDisclosed(zpub, disclosed)
            loadedFor = zpub
            sessions = loaded
        }
        publish()
        startAll()
    }

    /** Another wallet (or none) is open now: stop this one's rounds. Nothing is lost: they are saved. */
    fun detach() {
        invalidatePoolAction()
        invalidateDiscovery()
        sessions.values.forEach { runCatching { it.dispose() } }
        sessions = emptyMap(); loadedFor = null
        _state.update { PoolsUi(enabled = it.enabled) }
    }

    private fun startAll() {
        if (demo) return
        sessions.values.filter { !it.done || it.state.phase == PoolSession.Phase.BROADCAST }.forEach { runCatching { it.start() } }
    }

    /** The app came back to the screen: rounds whose relay connection iOS cut reconnect on their next tick. */
    fun resume() {
        startAll()
        if (!demo) sessions.values.forEach { it.refreshConfirmed() }
    }

    private val disclosureHistory = PoolDisclosureHistory(prefs)
    private val privacyBackup = WalletPrivacyBackup(prefs)

    private fun readDisclosed(zpub: String): Set<String> = disclosureHistory.read(zpub)

    /** Called under checkpointLock; do not confuse a privacy reservation with a paid-pool label. */
    private fun rememberDisclosed(zpub: String, scripts: List<ByteArray>) {
        if (scripts.isNotEmpty()) disclosureHistory.merge(zpub, scripts.map { it.toHex() })
    }

    internal fun exportPrivacyBackup(owner: String, taproot: String?): JsonObject = withCheckpoint {
        check(wallet().zpub == owner && wallet().activeTaproot == taproot) { "Wallet changed during backup." }
        if (loadedFor == owner) rememberDisclosed(owner, sessions.values.flatMap { it.state.disclosedMixScripts })
        else check(prefs.get(kSessions(owner)) == null) { "Open this wallet before backing up its pool history." }
        privacyBackup.export(owner, taproot)
    }

    internal fun mergePrivacyBackup(owner: String, derivedTaproot: String?, raw: kotlinx.serialization.json.JsonElement?) =
        withCheckpoint { privacyBackup.merge(owner, derivedTaproot, raw) }

    private fun persist(requiredState: PoolSession.State? = null) = withCheckpoint {
        persistLocked(requiredState)
    }

    private fun persistLocked(requiredState: PoolSession.State? = null) {
        val zpub = loadedFor
        if (zpub == null) {
            check(requiredState == null) { "Pool checkpoint has no attached wallet." }
            return
        }
        val current = sessions
        check(loadedFor == zpub) { "Wallet changed during pool checkpoint." }
        check(requiredState == null || current[requiredState.key]?.state === requiredState) {
            "Pool checkpoint belongs to a detached session."
        }
        val states = current.values.map { it.state }
        rememberDisclosed(zpub, states.flatMap { it.disclosedMixScripts })
        val key = kSessions(zpub)
        val encoded = JsonArray(states.map { it.toJson() }).toString()
        prefs.put(key, encoded)
        // Persist creator acknowledgments and member signing state before either can leave the app.
        if (requiredState != null || states.any { it.disclosedMixScripts.isNotEmpty() ||
                (!it.done && (it.terms.v6 || it.postedSig || it.seat.coins.any { coin -> coin.outpoint in it.sigs })) }) {
            prefs.flush()
            check(prefs.get(key) == encoded) { "Pool checkpoint could not be verified." }
            if (requiredState != null) check(loadedFor == zpub && sessions[requiredState.key]?.state === requiredState) {
                "Wallet changed during pool checkpoint."
            }
        }
        keepPooledScripts(zpub, states)
    }

    private fun publish() {
        _state.update { it.copy(rounds = sessions.values.map { s -> s.state }.sortedByDescending { s -> s.created }, rev = it.rev + 1) }
    }

    /** The equal outputs of rounds that went out, kept for good: a coin from a pool is marked as such. */
    private fun keepPooledScripts(zpub: String, states: List<PoolSession.State>) {
        val kept = prefs.get(kPooled(zpub))?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        val live = states
            .filter { it.phase == PoolSession.Phase.BROADCAST || it.phase == PoolSession.Phase.CONFIRMED }
            .filter { prefs.get(kDest(it.key))?.startsWith("PAY") != true }
            .flatMap { st -> st.mixScripts.map { it.toHex() } }
        val all = kept + live
        if (all.size != kept.size) prefs.put(kPooled(zpub), all.joinToString(","))
    }

    /** Whether [u] came out of a round of this wallet, or its transaction has a round's shape (asked once). */
    fun isPooled(u: SpendableUtxo): Boolean {
        val zpub = loadedFor ?: return false
        val script = runCatching { coinScript(zpub, u).toHex() }.getOrNull() ?: return false
        if (prefs.get(kPooled(zpub))?.split(',')?.contains(script) == true) return true
        return prefs.get("kilojoin.tx.${u.txid}:${u.vout}") == "1"
    }

    /** Asks the server about coins not yet known as from a pool or not (once per coin). */
    suspend fun learnPooled(coins: List<SpendableUtxo>) {
        val ask = coins.filter { !isPooled(it) && prefs.get("kilojoin.tx.${it.txid}:${it.vout}") == null }
        if (ask.isEmpty()) return
        withContext(ioDispatcher) {
            runCatching {
                electrum { c -> for (u in ask) runCatching { prefs.put("kilojoin.tx.${u.txid}:${u.vout}", if (PooledCoins.looksPooled(c.transaction(u.txid), u.vout)) "1" else "0") } }
            }
        }
    }

    // ------------------------------------------------------------------ the environment of a round

    private fun <T> electrum(f: (ElectrumClient) -> T): T {
        val s = wallet()
        val c = ElectrumClient(s.endpoint, s.pinned, platform.transports)
        try { c.connect(); return f(c) } finally { c.close() }
    }

    private fun env(st: PoolSession.State): PoolSession.Env = object : PoolSession.Env {
        override fun coinUnspent(coin: PoolTx.Coin): Boolean = electrum { c ->
            c.listUnspent(Address.electrumScriptHash(coin.script)).any { it.txid == coin.txid && it.vout == coin.vout && it.value == coin.value }
        }
        override fun buriedConflict(coins: List<PoolTx.Coin>, expectedTxid: String): String? = electrum { c ->
            findBuriedConflict(coins, expectedTxid,
                { coin, sh -> c.listUnspent(sh).any { it.txid == coin.txid && it.vout == coin.vout } },
                c::history, c::transaction, c::blockHeight)
        }
        override fun broadcast(rawHex: String): String = electrum { it.broadcast(rawHex) }
        override fun confirmations(txid: String): Int? = electrum { c ->
            // Our first output's address sees the transaction (the recipient's, for a payment's creator).
            val h = c.history(Address.electrumScriptHash(st.mixScript)).firstOrNull { it.txid == txid } ?: return@electrum null
            if (h.height <= 0) 0 else c.blockHeight() - h.height + 1
        }
        override fun conflictDepth(coin: PoolTx.Coin, roundTxid: String): Int? =
            // Use the same hash-checked, re-read history proof as legacy rounds. A missing
            // funding transaction or a stale/shallow conflict is not permission to release coins.
            if (buriedConflict(listOf(coin), roundTxid) != null) PoolSession.DEPTH else null
        override fun save(state: PoolSession.State): Unit = withCheckpoint {
            // A stale callback must never remove a different wallet's seat using the same key.
            check(state === st && sessions[state.key]?.state === state) { "Pool session is detached." }
            persistLocked(state)
            // Leaving deliberately removes history only after the checkpoint, retaining disclosure.
            if (state.phase == PoolSession.Phase.ABORTED && state.reason == PoolSession.LEFT_BY_CHOICE) {
                val gone = sessions[state.key]
                if (gone != null && gone.state === state) {
                    sessions = sessions - state.key
                    persistLocked()
                    scope.launch { runCatching { gone.dispose() } }
                }
            }
        }
        // This phone's seats in the pool are one person: read from the map, never through a session's lock.
        override fun ownSeats(poolId: String): Set<String> =
            sessions.values.map { it.state }.filter { it.poolId == poolId }.mapNotNull { it.token?.let { t -> Protocol.tokenHash(t) } }.toSet()
        override fun event(e: PoolSession.Event) {
            scope.launch {
                publish()
                if (e is PoolSession.Event.Broadcast || e is PoolSession.Event.Confirmed || e is PoolSession.Event.Aborted) onRoundDone()
            }
        }
    }

    // ------------------------------------------------------------------ the open pools

    fun setEnabled(on: Boolean) {
        if (!on) invalidatePoolAction()
        prefs.put(K_ENABLED, if (on) "1" else null)
        _state.update { it.copy(enabled = on) }
        if (on) refreshPools() else invalidateDiscovery()
    }

    /** Open pools on the relay right now: this chain's, of a type this wallet holds, not test pools, not expired, newest first. */
    fun refreshPools() = refreshPoolsUsing { taproot ->
        withContext(ioDispatcher) { fetchPools(taproot) }
    }

    internal fun refreshPoolsUsing(
        query: suspend (Boolean) -> List<Protocol.Terms>,
    ) {
        val owner = loadedFor ?: return
        val selected = wallet()
        if (demo || !_state.value.enabled || _state.value.loading ||
            selected.zpub != owner || selected.kind != WalletKind.HOT) return
        val walletId = selected.walletId
        val taproot = selected.taprootXpub != null
        val epoch = ++discoveryEpoch
        _state.update { it.copy(loading = true) }
        discovery = scope.launch {
            try {
                val result = runCatching { query(taproot) }
                if (epoch != discoveryEpoch || loadedFor != owner) return@launch
                val live = wallet()
                if (live.zpub != owner || live.walletId != walletId || live.kind != WalletKind.HOT ||
                    (live.taprootXpub != null) != taproot || !_state.value.enabled) return@launch
                val failure = result.exceptionOrNull()
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                _state.update { s ->
                    s.copy(open = result.getOrNull() ?: s.open,
                        relayError = failure?.let { I18n.tr("Could not reach the relay: ") + (it.message ?: "") })
                }
            } finally {
                if (epoch == discoveryEpoch) _state.update { it.copy(loading = false) }
            }
        }
    }

    // Only the pools heard from lately: an open pool is re-announced every 10 minutes and listed for 35, so
    // twice that is every pool there is. Three days' worth (hundreds of announcements, each signature
    // checked here) only made the list slow.
    /** Screenshot runs: the open pools the relay lists now (how many). */
    suspend fun countPoolsNow(): String = fetchPools(wallet().taprootXpub != null).size.toString() + " pool(s)"

    private suspend fun fetchPools(taproot: Boolean, sinceSeconds: Long = 2 * Protocol.STALE_AFTER): List<Protocol.Terms> {
        val found = HashMap<String, Protocol.Terms>()
        val lock = kotlinx.coroutines.sync.Mutex()
        val r = RelayClient(Protocol.RELAY, platform.sockets, { _, ev ->
            Protocol.Terms.parse(ev)?.let { t ->
                lock.lock()
                try {
                    val old = found[t.id]
                    if (old == null || old.createdAt < t.createdAt) found[t.id] = t
                } finally { lock.unlock() }
            }
        })
        try {
            r.connect()
            r.subscribe("pools", listOf(com.kilombino.kilowallet.core.kilojoin.poolsFilter(NostrEvent.nowSeconds() - sinceSeconds)))
        } finally { r.close() }
        val now = NostrEvent.nowSeconds()
        lock.lock()
        val all = try { found.values.toList() } finally { lock.unlock() }
        return all.filter {
            it.state == "open" && it.expiresAt > now && it.peers < it.maxPeers && now - it.createdAt < Protocol.STALE_AFTER &&
                (it.script == PoolType.P2WPKH || (it.script == PoolType.P2TR && taproot)) && !Protocol.isTest(it)
        }.sortedByDescending { it.createdAt }
    }

    // ------------------------------------------------------------------ coins and addresses

    /**
     * Outpoints of rounds being built (outputs handed in, signatures asked): a normal send must leave them alone. A round
     * sent but not seen (its broadcast failed, or it was reorged out) holds them too until it confirms 6 deep or is given up.
     */
    fun lockedOutpoints(): Set<String> = sessions.values.filter { !it.done && it.state.phase in
        setOf(PoolSession.Phase.CLOSING, PoolSession.Phase.SIGNING, PoolSession.Phase.BROADCAST) }
        .flatMap { s -> s.state.seat.coins.map { it.outpoint } }.toSet()

    /** Coins seated in a pool that has not started its round, outpoint → seat key: spendable, at the cost of the seat. */
    fun waitingOutpoints(): Map<String, String> = sessions.values
        .filter { !it.done && it.state.phase in setOf(PoolSession.Phase.JOINING, PoolSession.Phase.OPEN, PoolSession.Phase.VOTING) }
        .flatMap { s -> s.state.seat.coins.map { it.outpoint to s.state.key } }.toMap()

    /** A normal send spent these coins: give up their seats (the others are told). */
    fun leaveFor(outpoints: Collection<String>) {
        val w = waitingOutpoints()
        val ids = outpoints.mapNotNull { w[it] }.toSet()
        for (id in ids) sessions[id]?.let { s -> scope.launch { runCatching { s.leave() } } }
    }

    /** Scripts every seat still counts on (equal outputs and change), so no payment hands them out. */
    fun reservedScripts(): Set<List<Byte>> =
        sessions.values.map { it.state }.filter { it.keepsMixScripts }
            .flatMap { st -> st.mixScripts + listOfNotNull(st.seat.changeScript) }.map { it.toList() }.toSet() +
            (wallet().zpub?.let { readDisclosed(it).map { hex -> Hashes.hexToBytes(hex).toList() }.toSet() } ?: emptySet())

    /** The pool type of a coin of this wallet: its Taproot account's, or native SegWit. */
    private fun typeOf(u: SpendableUtxo): PoolType = if (u.type == ScriptType.P2TR) PoolType.P2TR else PoolType.P2WPKH

    /** This wallet's account for pools of [type]: the zpub, or the Taproot account's key. */
    private fun account(zpub: String, type: PoolType) =
        if (type == PoolType.P2TR) Bip32.parseExtendedPubKey(wallet().taprootXpub ?: error("Taproot is not turned on in this wallet."))
        else Bip32.parseExtendedPubKey(zpub)

    private fun coinScript(zpub: String, u: SpendableUtxo): ByteArray =
        Address.scriptPubKey(Bip32.derivePath(account(zpub, typeOf(u)), u.chainIndex, u.index).pubkey(), PoolTx.scriptType(typeOf(u)))

    /** Confirmed coins not seated in another round, biggest first: of [type] only, or all with null. */
    suspend fun poolCoins(type: PoolType? = null): List<SpendableUtxo> {
        val seated = waitingOutpoints().keys + lockedOutpoints() + externalLocked()
        val coins = gatherCoins().filter { it.height > 0 && "${it.txid}:${it.vout}" !in seated && (type == null || typeOf(it) == type) }
            .sortedByDescending { it.value }
        runCatching { learnPooled(coins) }
        return coins
    }

    /** Reserve each address durably before a round can announce it. */
    private fun freshReceive(zpub: String, n: Int, type: PoolType = PoolType.P2WPKH): List<ByteArray> =
        List(n) { reserveAddress(zpub, 0, type) }

    private fun freshChange(zpub: String, type: PoolType = PoolType.P2WPKH): ByteArray =
        reserveAddress(zpub, 1, type)

    private fun reserveAddress(zpub: String, chain: Int, type: PoolType): ByteArray {
        val key = if (type == PoolType.P2TR) wallet().taprootXpub ?: error("Taproot is not enabled.") else zpub
        val rows = wallet().rows.filter { (it.type == ScriptType.P2TR) == (type == PoolType.P2TR) }
        addresses.observe(key, rows)
        val acct = account(zpub, type)
        val held = reservedScripts() + externalScripts()
        while (true) {
            val i = addresses.next(key, chain)
            addresses.checkAvailable(key, chain, i)
            val sp = Address.scriptPubKey(Bip32.derivePath(acct, chain, i).pubkey(), PoolTx.scriptType(type))
            addresses.reserve(key, chain, i)
            if (sp.toList() !in held) return sp
        }
    }

    /** [n] unused receive addresses of the watch-only key, asked to the server (network). */
    private suspend fun watchScripts(owner: String, n: Int): List<ByteArray> {
        val snapshot = wallet()
        check(loadedFor == owner && snapshot.zpub == owner && !snapshot.locked)
        val epoch = watchEpoch
        val key = _state.value.watchKey ?: error("There is no watch-only key set for equal outputs.")
        val acct = Bip32.parseExtendedPubKey(key)
        require(acct.scriptType == ScriptType.P2WPKH) { "The watch-only key must be of native SegWit (bc1q) addresses." }
        val derive = { i: Int -> require(i in 0 until AddressBook.LIMIT); Address.scriptPubKey(Bip32.derivePath(acct, 0, i).pubkey(), ScriptType.P2WPKH) }
        val held = reservedScripts()
        val progress = addresses.read(key)
        val plan = withContext(ioDispatcher) {
            electrum { c ->
                PoolAddresses.planUnused(n, 0, progress.receive, held, derive) { sp ->
                    c.history(Address.electrumScriptHash(sp)).isNotEmpty()
                }
            }
        }
        val current = wallet()
        check(epoch == watchEpoch && loadedFor == owner && current.zpub == owner &&
            current.walletId == snapshot.walletId && current.endpoint == snapshot.endpoint &&
            !current.locked && _state.value.watchKey == key) { "Wallet changed. Try again." }
        val scripts = plan.indexes.map(derive)
        check(scripts.none { it.toList() in reservedScripts() })
        addresses.reservePoolReceive(key, progress, plan.usedThroughExclusive, plan.indexes.last() + 1)
        return scripts
    }

    /** Set (or clear, with null) the watch-only key equal outputs may go to. Returns an error message, or null. */
    fun setWatchKey(key: String?): String? {
        watchEpoch++
        val zpub = loadedFor ?: wallet().zpub ?: return "No wallet."
        if (key == null) { prefs.put(kWatch(zpub), null); _state.update { it.copy(watchKey = null) }; return null }
        val k = key.filterNot { it.isWhitespace() }
        val parsed = runCatching { Bip32.parseExtendedPubKey(k) }.getOrElse { return it.message ?: "Not a valid key." }
        if (parsed.scriptType != ScriptType.P2WPKH) return "The watch-only key must be a zpub (native SegWit, bc1q): a pool's outputs are all of one type."
        if (k == zpub) return "That is this wallet's own key: its equal outputs come here anyway."
        prefs.put(kWatch(zpub), k)
        _state.update { it.copy(watchKey = k) }
        return null
    }

    /** Where [poolId]'s equal outputs go, as noted on this phone when it began. */
    fun destOf(key: String): PoolDest = prefs.get(kDest(key))?.substringBefore('|')?.let { n -> PoolDest.entries.firstOrNull { it.name == n } } ?: PoolDest.HOT

    /** The addresses of [st]'s own outputs, for its card. */
    fun outputAddresses(st: PoolSession.State): List<String> = st.mixScripts.map { Address.fromScriptPubKey(it) ?: it.toHex() }

    // ------------------------------------------------------------------ keys

    private suspend fun unlock(reason: String): Pair<List<String>, String> {
        val (secret, err) = suspendCancellableCoroutine<Pair<String?, String?>> { c -> platform.seeds.load(wallet().walletId ?: WalletCatalog.LEGACY_ID, reason) { s, e -> c.resume(s to e) } }
        if (secret == null) error(err ?: "Not unlocked.")
        return decodeSecret(secret)
    }

    /** The private keys of [paths] from the words, each checked against this wallet's public key. */
    private fun keysFor(words: Pair<List<String>, String>, zpub: String, paths: List<String>, pubs: List<ByteArray>): List<ByteArray> {
        val seed = Bip39.toSeed(words.first, words.second)
        val master = try { Bip32Priv.fromSeed(seed) } finally { seed.fill(0) }
        val keys = mutableListOf<ByteArray>()
        try {
            paths.forEachIndexed { i, p ->
                val node = Bip32Priv.derivePath(master, p)
                try {
                    check(node.publicKey().contentEquals(pubs[i])) { "These recovery words do not belong to this wallet. Nothing was signed." }
                    keys.add(node.keyBytes())
                } finally { node.wipe() }
            }
            return keys
        } catch (failure: Throwable) {
            keys.forEach { it.fill(0) }
            throw failure
        } finally { master.wipe() }
    }

    private fun pathOf(u: SpendableUtxo) = (if (typeOf(u) == PoolType.P2TR) "m/86'" else "m/84'") + "/0'/0'/${u.chainIndex}/${u.index}"

    /** For Taproot the coin's key is its BIP-86 internal key; the pool sees the tweaked one in its script. */
    private fun poolCoin(zpub: String, u: SpendableUtxo): PoolTx.Coin =
        PoolTx.Coin(u.txid, u.vout, u.value, Bip32.derivePath(account(zpub, typeOf(u)), u.chainIndex, u.index).pubkey(), typeOf(u))

    /** The one pool type of [coins] (a round never mixes types: it would point at their owner). */
    private fun typeOfAll(coins: List<SpendableUtxo>): PoolType {
        val types = coins.map(::typeOf).toSet()
        require(types.size == 1) { "all the coins of a seat must be of one address type" }
        return types.first()
    }

    private fun add(st: PoolSession.State, dest: PoolDest, note: String = "") {
        val s = PoolSession(env(st), st, platform.sockets)
        withCheckpoint {
            check(loadedFor == wallet().zpub) { "Wallet changed. Start again." }
            sessions = sessions + (st.key to s)
            prefs.put(kDest(st.key), dest.name + "|" + note)
            persistLocked(st)
        }
        publish()
        if (!demo) s.start()
    }

    private var operation: Any? = null

    internal fun invalidatePoolAction() {
        watchEpoch++
        operation = null
        _state.update { it.copy(busy = null) }
    }

    private fun run(busy: String, reason: String, done: (Boolean) -> Unit = {},
                    work: suspend (Pair<List<String>, String>, () -> Unit) -> Unit) {
        if (_state.value.busy != null) return
        val snapshot = wallet()
        val epoch = watchEpoch
        val token = Any()
        operation = token
        fun requireOwner() {
            val current = wallet()
            check(operation === token && epoch == watchEpoch && !current.locked &&
                current.walletId == snapshot.walletId && current.zpub == snapshot.zpub &&
                current.endpoint == snapshot.endpoint && current.pinned == snapshot.pinned &&
                loadedFor == snapshot.zpub) { "Wallet changed. Start again." }
        }
        _state.update { it.copy(busy = busy) }
        scope.launch {
            val r = runCatching {
                requireOwner()
                val words = unlock(reason)
                requireOwner()
                work(words, ::requireOwner)
            }
            // An earlier unlock must not clear another wallet's progress or navigate its UI.
            if (operation !== token) return@launch
            operation = null
            _state.update { it.copy(busy = null, message = r.exceptionOrNull()?.message) }
            done(r.isSuccess)
        }
    }

    private fun requireSeatInputs(coins: List<SpendableUtxo>, requireOwner: () -> Unit) {
        requireOwner()
        val seated = sessions.values.filter { !it.done }.flatMap { it.state.seat.coins.map { c -> c.outpoint } }.toSet()
        val ids = coins.map { "${it.txid}:${it.vout}" }
        require(ids.none { it in seated }) { "That coin already has a seat." }
        checkPolicy(ids)
    }

    /** Join [t] with [coins]: one unlock proves we own them; nothing is signed for the round yet. */
    fun join(t: Protocol.Terms, coins: List<SpendableUtxo>, dest: PoolDest, password: String?, done: (Boolean) -> Unit) {
        val zpub = wallet().zpub ?: return
        run(I18n.tr("Proving you own the coins and asking to join…"), I18n.tr("Unlock to join the pool with your coins"), done) { words, requireOwner ->
            require(typeOfAll(coins) == t.script) { "these coins are not of the pool's address type" }
            require(dest != PoolDest.WATCH || t.script == PoolType.P2WPKH) { "A Taproot pool's outputs go to this wallet: the watch-only key is native SegWit." }
            requireSeatInputs(coins, requireOwner)
            verifyCoins(coins)
            requireSeatInputs(coins, requireOwner)
            val mix = if (dest == PoolDest.WATCH) watchScripts(zpub, t.outputs) else freshReceive(zpub, t.outputs, t.script)
            val pcs = coins.map { poolCoin(zpub, it) }
            requireSeatInputs(coins, requireOwner)
            // A pool this phone already has a seat in gets another one: one more member, with its own join key
            // and connection, joining after a random wait so the two don't show up together (Android 1.3.3).
            val seatId = newSeatId(t.id)
            val wait = if (seatId.isEmpty()) 0L else NostrEvent.nowSeconds() + extraSeatDelay()
            val change = freshChange(zpub, t.script)
            val st = withContext(Dispatchers.Default) {
                val keys = keysFor(words, zpub, coins.map(::pathOf), pcs.map { it.pubkey })
                try {
                    PoolSession.newState(t, false, null, pcs, keys, coins.map(::pathOf), mix, change, password?.ifEmpty { null },
                        seatId = seatId, joinAfter = wait)
                } finally { keys.forEach { it.fill(0) } }
            }
            requireSeatInputs(coins, requireOwner)
            add(st, dest, if (dest == PoolDest.WATCH) (_state.value.watchKey?.take(12) ?: "") else "")
        }
    }

    /**
     * Open a pool with [coins] as the first seat: [amount] per equal output, [outputs] each. With
     * [pay], a payment: its recipients get the outputs (equal amounts, v4) or their own amounts (v5).
     */
    fun create(amount: Long, rate: Double, minPeers: Int, maxPeers: Int, hours: Int, maxInputs: Int, outputs: Int, password: String?,
               coins: List<SpendableUtxo>, dest: PoolDest, pay: PoolPayRequest?,
               /** Kilojoin v6: asynchronous rounds (longer windows, every answer acknowledged); this phone runs it. */
               async: Boolean = false, done: (Boolean) -> Unit) {
        val zpub = wallet().zpub ?: return
        run(I18n.tr("Making the pool's keys and announcing it…"), I18n.tr("Unlock to put your coins in the pool"), done) { words, requireOwner ->
            requireSeatInputs(coins, requireOwner)
            val type = typeOfAll(coins)
            require(dest != PoolDest.WATCH || type == PoolType.P2WPKH) { "A Taproot pool's outputs go to this wallet: the watch-only key is native SegWit." }
            verifyCoins(coins)
            requireSeatInputs(coins, requireOwner)
            val check = pay?.let { PoolPayment.check(it.recipients, taprootOk = wallet().taprootXpub != null) }
            require(check == null || check.any) { check?.reason ?: "" }
            require(check == null || check.type == type) { "The coins and the recipients' addresses must be of the same type." }
            val payments = if (check != null && !check.ok) check.amounts else emptyList()
            val mix = when {
                check != null -> check.scripts
                dest == PoolDest.WATCH -> watchScripts(zpub, outputs)
                else -> freshReceive(zpub, outputs, type)
            }
            val pcs = coins.map { poolCoin(zpub, it) }
            requireSeatInputs(coins, requireOwner)
            val change = freshChange(zpub, type)
            val st = withContext(Dispatchers.Default) {
                val keys = keysFor(words, zpub, coins.map(::pathOf), pcs.map { it.pubkey })
                try {
                    val np = PoolSession.newPool(amount, rate, maxPeers, hours, minPeers, !password.isNullOrEmpty(), type,
                        maxInputs, v3 = true, outputs = outputs, payments = payments, async = async)
                    PoolSession.newState(np.terms, true, np.secret, pcs, keys, coins.map(::pathOf), mix, change,
                        password?.ifEmpty { null }, np.creatorSecret, np.blindPriv)
                } finally { keys.forEach { it.fill(0) } }
            }
            requireSeatInputs(coins, requireOwner)
            add(st, if (check != null) PoolDest.PAY else dest, when {
                check != null -> pay!!.recipients.joinToString(",") { it.first }
                dest == PoolDest.WATCH -> _state.value.watchKey?.take(12) ?: ""
                else -> ""
            })
            if (pay != null) _state.update { it.copy(pay = null) }
        }
    }

    /** A round by its seat's key ([PoolSession.State.key]). */
    fun session(key: String): PoolSession? = sessions[key]

    /** The people in [st]'s pool as this phone sees them: its own seats count as one. */
    fun people(st: PoolSession.State): Int {
        val list = if (st.round.isNotEmpty() && st.phase !in setOf(PoolSession.Phase.OPEN, PoolSession.Phase.VOTING)) st.round else st.seats
        val own = sessions.values.map { it.state }.filter { it.poolId == st.poolId }.mapNotNull { it.token?.let { t -> Protocol.tokenHash(t) } }.toSet()
        return PoolSession.distinctPeople(list.map { it.tokenHash }, own)
    }

    /** Pools a live seat of this phone is in. */
    fun busyPools(): Set<String> = sessions.values.filter { !it.done }.map { it.state.poolId }.toSet()

    /** The seat id of a new seat in [poolId]: "" while this phone has no live seat in it, a fresh random one otherwise. */
    private fun newSeatId(poolId: String): String {
        val taken = sessions.filter { !it.value.done }.keys
        if (poolId !in taken) return ""
        while (true) {
            val id = com.kilombino.kilowallet.core.platform.secureRandomBytes(4).toHex()
            if (PoolSession.State.keyOf(poolId, id) !in taken) return id
        }
    }

    /** The random wait before another seat joins a pool this phone is already in: 20 to 90 seconds. */
    private fun extraSeatDelay(): Long = 20L + (com.kilombino.kilowallet.core.platform.secureRandomBytes(1)[0].toInt() and 0xFF) % 71

    /** The user looked at what was checked and signs: one unlock for the keys of our coins in the round. */
    fun sign(s: PoolSession, approval: PoolSession.SigningReview) {
        val key = approval.seatKey
        if (sessions[key] !== s) return
        val zpub = wallet().zpub ?: return
        run(I18n.tr("Signing your inputs…"), I18n.tr("Unlock to sign your coins in the round")) { words, requireOwner ->
            val st = s.state
            fun authorize() {
                requireOwner()
                check(sessions[key] === s) { "This round changed." }
                checkPolicy(st.seat.coins.map { "${it.txid}:${it.vout}" })
            }
            authorize()
            withContext(Dispatchers.Default) {
                val keys = keysFor(words, zpub, approval.coinPaths, st.seat.coins.map { it.pubkey })
                try {
                    // The same guard runs again inside PoolSession's mutex, including after relay waits.
                    s.sign(keys, approval, ::authorize)
                } finally { keys.forEach { it.fill(0) } }
            }
        }
    }

    private fun act(key: String, f: suspend (PoolSession) -> Unit) {
        val s = sessions[key] ?: return
        scope.launch {
            val r = runCatching { withContext(ioDispatcher) { f(s) } }
            r.exceptionOrNull()?.let { e -> _state.update { it.copy(message = e.message ?: "failed") } }
            publish()
        }
    }

    fun requestClose(key: String) = act(key) { it.requestClose() }
    fun vote(key: String, yes: Boolean) = act(key) { it.vote(yes) }
    fun leave(key: String) = act(key) { it.leave() }

    /** Forget a finished round. */
    fun remove(key: String) {
        val phase = sessions[key]?.state?.phase ?: return
        if (phase != PoolSession.Phase.ABORTED && phase != PoolSession.Phase.CONFIRMED) {
            _state.update { it.copy(message = "Finish or leave this round before removing it.") }
            return
        }
        val removed = withCheckpoint {
            val current = sessions[key] ?: return@withCheckpoint null
            check(current.state.phase == phase) { "Round changed. Try again." }
            persistLocked(current.state)
            sessions = sessions - key
            persistLocked()
            current
        }
        removed?.dispose()
        publish()
    }

    fun removeFinished() = _state.value.rounds.filter { it.phase == PoolSession.Phase.ABORTED || it.phase == PoolSession.Phase.CONFIRMED }.forEach { remove(it.key) }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    /** A payment from SEND, waiting for its pool to be opened. */
    fun startPayment(p: PoolPayRequest?) = _state.update { it.copy(pay = p) }

    // ------------------------------------------------------------------ demo (CI screenshots only)

    /** Throwaway pools and rounds for the screenshot run: nothing goes to the relay or the server. */
    internal fun setUpDemo(screen: String, words: List<String>) {
        val zpub = wallet().zpub ?: return
        loadedFor = zpub
        _state.update { it.copy(enabled = true) }
        val now = NostrEvent.nowSeconds()
        // One pool's keys for all of them (made-up pools: only their terms are shown).
        val base = ScreenshotPoolFixture.create(now - 1800)
        fun terms(amount: Long, outputs: Int, peers: Int, rate: Double, payments: List<Long> = emptyList(), private: Boolean = false) =
            base.terms.copy(id = Hashes.sha256("demo$amount$outputs".encodeToByteArray()).toHex().take(16), amount = amount, outputs = outputs,
                peers = peers, feeRate = rate, payments = payments, private = private, createdAt = now - 600,
                version = if (payments.isNotEmpty()) Protocol.V5 else if (outputs > 1) Protocol.V4 else Protocol.V3)
        // A Kilojoin v6 pool (asynchronous rounds), with the longest windows.
        val v6 = terms(200_000, 1, 2, 2.0).let { it.copy(id = it.id.reversed(), version = Protocol.V6, async = Protocol.Async.longest(it.expiresAt)) }
        val open = listOf(terms(100_000, 1, 2, 2.0), v6, terms(50_000, 2, 3, 1.0), terms(25_000, 2, 1, 3.0, listOf(20_000, 30_000)),
            terms(1_000_000, 1, 1, 1.0, private = true))
        _state.update { it.copy(open = open) }
        if (screen == "pool-round" || screen == "pools" || screen == "pool-history" || screen == "pool-v6") {
            val seed = Bip39.toSeed(words, "")
            val master = Bip32Priv.fromSeed(seed)
            fun k(c: Int, i: Int) = Bip32Priv.derivePath(master, "m/84'/0'/0'/$c/$i").keyBytes()
            val np = base
            val ours = PoolTx.Coin("4f".repeat(32), 0, 61_234, com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(0, 0)))
            val st = PoolSession.newState(np.terms, false, null, listOf(ours), listOf(k(0, 0)), listOf("m/84'/0'/0'/0/0"),
                listOf(Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(0, 3)), ScriptType.P2WPKH)),
                Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(1, 2)), ScriptType.P2WPKH))
            st.token = "demo"; st.poolSecret = np.secret
            val me = st.seat.copy(tokenHash = Protocol.tokenHash("demo"))
            val other = Protocol.Seat(Protocol.tokenHash("x"), listOf(PoolTx.Coin("6a".repeat(32), 1, 50_000 + PoolTx.feeShare(2.0, false),
                com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-other".encodeToByteArray())))), null, 0)
            val third = Protocol.Seat(Protocol.tokenHash("y"), listOf(PoolTx.Coin("7b".repeat(32), 2, 80_000,
                com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-third".encodeToByteArray())))),
                Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-third-change".encodeToByteArray())), ScriptType.P2WPKH),
                PoolTx.change(80_000, 50_000, 2.0)!!)
            st.seats = mutableListOf(me, other, third); st.round = mutableListOf(me, other, third)
            if (screen == "pool-round") {
                st.outputs.add(st.mixScript.toHex())
                st.outputs.add(Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-o1".encodeToByteArray())), ScriptType.P2WPKH).toHex())
                st.outputs.add(Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(Hashes.sha256("demo-o2".encodeToByteArray())), ScriptType.P2WPKH).toHex())
                st.phase = PoolSession.Phase.SIGNING; st.phaseDeadline = now + 17 * 60
            } else if (screen == "pool-history") {
                // A round that went out and confirmed, as HISTORY shows it.
                st.phase = PoolSession.Phase.CONFIRMED; st.txid = "ab".repeat(32)
                st.sentAt = now - 5400; st.endedAt = now - 4800
            } else st.phase = PoolSession.Phase.OPEN
            val all = mutableListOf(st)
            if (screen == "pool-v6") {
                // Kilojoin v6: a vote whose yes the creator recorded, a round signed and held past its time, and a v3
                // round sent and 3 blocks deep (confirmed only at 6).
                st.phase = PoolSession.Phase.CONFIRMED; all.clear()
                fun v6State(c: Int, i: Int, coin: String, at: Long, pool: Protocol.Terms = v6): PoolSession.State {
                    val t = pool.copy(id = Hashes.sha256("demo-v6-$coin".encodeToByteArray()).toHex().take(16))
                    val key = k(c, i)
                    val mine = PoolTx.Coin(coin.repeat(32), 0, 230_000, com.kilombino.kilowallet.core.crypto.Ec.publicKey(key))
                    return PoolSession.newState(t, false, null, listOf(mine), listOf(key), listOf("m/84'/0'/0'/$c/$i"),
                        listOf(Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(0, i + 7)), ScriptType.P2WPKH)),
                        Address.scriptPubKey(com.kilombino.kilowallet.core.crypto.Ec.publicKey(k(1, i + 7)), ScriptType.P2WPKH)).also { x ->
                        x.token = "demo$coin"; x.poolSecret = np.secret
                        val me = x.seat.copy(tokenHash = Protocol.tokenHash("demo$coin"))
                        x.seats = mutableListOf(me, other, third); x.round = mutableListOf(me, other, third)
                        x.voteDeadline = at
                    }
                }
                val voting = v6State(0, 1, "8c", now + 41 * 60).apply {
                    phase = PoolSession.Phase.VOTING; round.clear(); voteId = "v6demo"; voteBy = Protocol.tokenHash("x")
                    votedOn = "v6demo"; voteAcked = "v6demo"; voteN = 1
                }
                val held = v6State(0, 2, "9d", 0).apply {
                    phase = PoolSession.Phase.SIGNING; phaseDeadline = now - 25 * 60; signedAt = now - 2 * 3600
                    sigs[seat.coin.outpoint] = "30".repeat(36); postedSig = true
                    reason = "signed, waiting: the others' signatures, or a coin moving"
                }
                val sent = v6State(0, 3, "ae", 0, base.terms).apply { phase = PoolSession.Phase.BROADCAST; txid = "cd".repeat(32); sentAt = now - 1800; confs = 3 }
                all += listOf(voting, held, sent)
            }
            master.wipe()
            sessions = all.associate { it.key to PoolSession(env(it), it, platform.sockets) }
            publish()
        }
        if (screen == "pool-pay") _state.update { it.copy(pay = PoolPayRequest(listOf(
            "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq" to 30_000L,
            "bc1qnjg0jd8228aq7egyzacy8cys3knf9xvrerkf9g" to 45_000L), 2.0)) }
    }

    private companion object {
        const val K_ENABLED = "kilojoin.enabled"
    }
}
