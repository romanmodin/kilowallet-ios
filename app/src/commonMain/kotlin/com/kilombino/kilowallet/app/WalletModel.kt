package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import com.kilombino.kilowallet.core.chain.NodeRpcBackend
import com.kilombino.kilowallet.core.chain.RpcConn
import com.kilombino.kilowallet.core.chain.RpcNode
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Bip32
import com.kilombino.kilowallet.core.crypto.Bip39
import com.kilombino.kilowallet.core.crypto.ScriptType
import com.kilombino.kilowallet.core.market.Fiat
import com.kilombino.kilowallet.core.market.MarketData
import com.kilombino.kilowallet.core.market.MarketFeed
import com.kilombino.kilowallet.core.wallet.AddressRow
import com.kilombino.kilowallet.core.wallet.ReplacePlanner
import com.kilombino.kilowallet.core.wallet.ScanEvent
import com.kilombino.kilowallet.core.wallet.Scanner
import com.kilombino.kilowallet.core.wallet.SendDraft
import com.kilombino.kilowallet.core.wallet.SendPlanner
import com.kilombino.kilowallet.core.wallet.Signer
import com.kilombino.kilowallet.core.wallet.SpendableUtxo
import com.kilombino.kilowallet.core.wallet.TxConf
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import com.kilombino.kilowallet.core.crypto.TxParse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Terminal result for the throwaway Ark screenshot. A create error can leave the intro visible. */
internal fun arkDemoActivationReady(view: ArkModel.View, message: String?): Boolean? = when {
    view is ArkModel.View.Failed || view == ArkModel.View.RecoveryNeeded -> false
    view == ArkModel.View.Intro && message?.startsWith("Error: ") == true -> false
    view == ArkModel.View.Ready -> true
    else -> null
}

enum class WalletKind { HOT, WATCH }

/** The main screen's tabs, as on Android: BTC · LIGHTNING · KILOJOIN (Android: COINJOIN) · ARK. */
enum class Tab { BTC, LIGHTNING, POOLS, ARK }

sealed interface Screen {
    data object Welcome : Screen
    data class CreateShow(val words: List<String>) : Screen
    data class CreateConfirm(val words: List<String>, val positions: List<Int>) : Screen
    data object Restore : Screen
    /** Make the words from physical dice (SeedSigner's way): 50 rolls for 12 words, 99 for 24. */
    data object Dice : Screen
    /** A backup file (.kab) picked to restore from: ask its password. */
    data class RestoreFile(val bytes: ByteArray) : Screen
    /** Write a backup file (.kab) of this wallet: a password, then where to save it. */
    data object Backup : Screen
    data object ArkRecoveryBackup : Screen
    data object Watch : Screen
    data object Wallets : Screen
    data object Home : Screen
    data object Receive : Screen
    data object Send : Screen
    data object BackupCheck : Screen
    data object Settings : Screen
    /** Speed up ([cancel] false) or cancel an unconfirmed send of this wallet by replacing it (RBF). */
    data class Replace(val txid: String, val cancel: Boolean) : Screen
    /** Speed up an incoming transaction that is stuck by spending our output of it (child pays for parent). */
    data class Cpfp(val txid: String) : Screen
    data class ShowWords(val words: List<String>) : Screen
    /** KILOJOIN: open pools, your rounds, and how it works. */
    data object Pools : Screen
    /** Open a pool of your own (with [Screen.PoolPay]'s payment when it comes from SEND). */
    data object PoolCreate : Screen
    data class PoolJoin(val poolId: String) : Screen
    /** A payment from SEND, to be paid through a new pool: its recipients. */
    data object PoolPay : Screen
    /** The end of Tor's log, to read and copy (Android: SHOW TOR'S LOG). */
    data object TorLog : Screen
    /** PAY THROUGH JOINBLAKET: the round going, its plan to confirm, its outcome. */
    data object JoinBlaket : Screen
}

sealed interface ScanPhase {
    data object Idle : ScanPhase
    data class Scanning(val path: String, val chainIndex: Int, val gap: Int, val gapLimit: Int, val found: Int) : ScanPhase
    data object Done : ScanPhase
    data class Error(val message: String) : ScanPhase
}

sealed interface SendPhase {
    data object Editing : SendPhase
    data object Preparing : SendPhase
    data class Review(val draft: SendDraft, val concern: String?, val changeIndex: Int? = null) : SendPhase
    data object Signing : SendPhase
    data class Pending(val txid: String, val message: String) : SendPhase
    /**
     * Watch-only: the transaction waits for a signer elsewhere (SeedSigner, Sparrow…). [exported] is
     * the PSBT handed out, kept to check that what comes back is the very same transaction.
     */
    class Psbt(val draft: SendDraft, val exported: ByteArray, val coins: List<com.kilombino.kilowallet.core.crypto.Psbt.Coin>, val changeIndex: Int? = null) : SendPhase
    /** [replaced]/[cancelled]: it was a speed-up or a cancellation of an earlier send. */
    data class Sent(val txid: String, val replaced: Boolean = false, val cancelled: Boolean = false) : SendPhase
    data class Failed(val message: String) : SendPhase
}

data class UiState(
    val screen: Screen = Screen.Welcome,
    val wallets: List<WalletInfo> = emptyList(),
    val walletId: String? = null,
    val newWalletName: String = "Wallet 1",
    val settingUp: Boolean = false,
    val hideAmounts: Boolean = false,
    val amountUnit: AmountUnit = AmountUnit.SATS,
    val recipients: List<Recipient> = emptyList(),
    val recipientError: String? = null,
    val backupCheckedAt: Long? = null,
    val checkingBackup: Boolean = false,
    val notes: Map<String, TransactionNote> = emptyMap(),
    val lastSyncedAt: Long? = null,
    val kind: WalletKind? = null,
    val zpub: String? = null,
    val endpoint: NodeEndpoint = NodeEndpoint.DEFAULT,
    val pinned: String? = null,
    val scan: ScanPhase = ScanPhase.Idle,
    val refreshing: Boolean = false,
    val rows: List<AddressRow> = emptyList(),
    val txs: List<TxConf> = emptyList(),
    val height: Int = 0,
    val serverVersion: String? = null,
    /** The server showed a certificate other than the pinned one: its fingerprint, for the user to check. */
    val certChanged: String? = null,
    val send: SendPhase = SendPhase.Editing,
    val suggestedRate: Double? = null,
    val spendable: List<SpendableUtxo>? = null,
    val frozenCoins: Set<String> = emptySet(),
    val selectedCoins: Set<String>? = null,
    val coinPolicyError: String? = null,
    val message: String? = null,
    /** The currency values are shown in ([Fiat.OFF]: none, and the price feed is never asked). */
    val fiat: String = "USD",
    val market: MarketData? = null,
    /** Which tab the main screen shows. */
    val tab: Tab = Tab.BTC,
    /** Simple mode (Android's "simple"): the balance and RECEIVE / SEND, nothing else. */
    val simple: Boolean = false,
    /** Balances and amounts masked (Android's street mode eye). */
    val hidden: Boolean = false,
    /** The balance's big figure in BTC instead of sats (Android 1.7.0's sats ↔ BTC switch). */
    val balanceBtc: Boolean = false,
    /** Street mode: masked every time the app opens. */
    val streetMode: Boolean = false,
    /** Locked with ⏻: nothing is shown until Face ID / Touch ID / the passcode opens it again. */
    val locked: Boolean = false,
    /** Seconds between refreshes while the app is open; 0: by hand only. */
    val refreshSeconds: Int = 300,
    /** When the next refresh is due (epoch ms), for the countdown on the balance. */
    val nextRefreshAt: Long = 0L,
    /** Empty addresses in a row checked before a scan stops. */
    val gapLimit: Int = 20,
    /** The hot wallet's account (its zpub), when there is one (Android: both wallets side by side). */
    val hotZpub: String? = null,
    /** The watch-only key, when there is one, and its type when the key's prefix does not say it (Taproot). */
    val watchKey: String? = null,
    val watchType: ScriptType? = null,
    /** Hot wallet: its Taproot account (BIP-86), derived with the words; scanned and spent once set. */
    val taprootXpub: String? = null,
    /** Hot wallet: new receive and change addresses are Taproot (bc1p) instead of native SegWit. */
    val receiveTaproot: Boolean = false,
    /** 🤖 ROBLO (the Roblosats client) is on screen; never kept across starts (Face ID opens it). */
    val roblo: Boolean = false,
    /** 🫙 JM (the JoinMarket wallet, read-only) is on screen. */
    val jam: Boolean = false,
) {
    val walletName: String get() = wallets.firstOrNull { it.id == walletId }?.name ?: "Wallet"
    /** One XBT in [fiat], or null (off, or no price yet). */
    val perCoin: Double? get() = if (fiat == Fiat.OFF) null else market?.xbtIn(fiat)

    val confirmed: Long get() = rows.sumOf { it.confirmed }
    val unconfirmed: Long get() = rows.sumOf { it.unconfirmed }
    val total: Long get() = confirmed + unconfirmed
    val scriptType: ScriptType get() = (if (kind == WalletKind.WATCH) watchType else null)
        ?: zpub?.let { runCatching { Bip32.parseExtendedPubKey(it).scriptType }.getOrNull() } ?: ScriptType.P2WPKH
    /** The type a scan reads the active key as (only a Taproot watch-only key needs it said). */
    val keyType: ScriptType? get() = if (kind == WalletKind.WATCH) watchType else null
    /** The Taproot account scanned and spent with the hot wallet's (null for the watch-only one). */
    val activeTaproot: String? get() = if (kind == WalletKind.HOT) taprootXpub else null
    /** Both wallets exist, so the switch moves between them. */
    val hasBoth: Boolean get() = hotZpub != null && watchKey != null
}

/**
 * The app's state and actions — a trimmed port of the Android app's `ui/WalletViewModel.kt` to
 * multiple independent wallets (hot from words, or watch-only from a zpub), the BLAKE2b chain,
 * Electrum only.
 */
class WalletModel(private val platform: AppPlatform, private val cryptoDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
    networkDispatcher: kotlinx.coroutines.CoroutineDispatcher = com.kilombino.kilowallet.core.platform.ioDispatcher) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val scanner = Scanner(platform.transports, dispatcher = networkDispatcher)
    private val prefs = platform.prefs
    private val addresses = AddressBook(prefs)
    private val transactionNotes = TransactionNotes(prefs)
    private val frozenStore = FrozenCoins(prefs)
    private val recipientsStore = Recipients(prefs)
    private var exporting = false
    private var receiveSession: Pair<String, Int>? = null
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state
    fun close() { walletEpoch++; cancelAction(); joinBlaket.close(); pools.detach(); scope.cancel() }

    private var scanJob: Job? = null
    private var sendJob: Job? = null
    private var actionEpoch = 0L
    private val epochState = MutableStateFlow(0L)
    private var walletEpoch: Long
        get() = epochState.value
        set(value) {
            epochState.value = value
            com.kilombino.kilowallet.core.roblo.RobloWallet.request.value?.let {
                com.kilombino.kilowallet.core.roblo.RobloWallet.finish(it, false, "Wallet session changed.")
            }
            swapSession?.third?.close()
            swapSession = null
        }
    private var setupBusy = false
    private var catalog: WalletCatalog? = null

    private fun cancelAction() { actionEpoch++; sendJob?.cancel(); sendJob = null }
    private fun isCurrent(epoch: Long, snapshot: UiState) =
        epoch == actionEpoch && state.value.walletId == snapshot.walletId && state.value.zpub == snapshot.zpub && state.value.endpoint == snapshot.endpoint
    private fun pendingKey(zpub: String) = "pending.$zpub"
    private fun reserveChange(s: UiState, index: Int) {
        val key = receivingKey(s)
        addresses.reserve(key, 1, index)
        check(addresses.next(key, 1) == index + 1) { "Could not save the change address. Nothing was sent." }
    }

    // Require the wallet's exact signed bytes before allowing any relay attempt.
    private fun savePending(zpub: String, raw: String) {
        check(prefs.get(pendingKey(zpub)) == null) { "Resolve the pending payment first." }
        prefs.put(pendingKey(zpub), raw)
        verifyPending(zpub, raw)
    }

    private fun verifyPending(zpub: String, raw: String) {
        prefs.flush()
        check(prefs.get(pendingKey(zpub)) == raw) { "Could not verify the saved payment. Nothing was sent." }
    }

    // The relay call suspends. Its response belongs only to the bytes it received.
    private fun clearAcknowledgedPayment(zpub: String, acknowledged: String) {
        val key = pendingKey(zpub)
        if (prefs.get(key) == acknowledged) prefs.put(key, null)
    }

    private fun pending(zpub: String): SendPhase.Pending? = prefs.get(pendingKey(zpub))?.let { raw ->
        runCatching { SendPhase.Pending(TxParse.txid(TxParse.parse(raw)), "Delivery is unconfirmed. Check or resend this same transaction before making a new payment.") }
            .getOrElse { SendPhase.Pending("unavailable", "The saved pending transaction is unreadable. Do not create another payment until its status is resolved.") }
    }

    /** Clear secret screens and invalidate outstanding unlock callbacks when backgrounded. */
    fun onBackground() {
        val traceRestore = platform.demoScreen == "restore" && state.value.screen == Screen.Restore
        joinBlaket.cancel()
        cancelAction()
        scanJob?.cancel()
        walletEpoch++
        _state.update { it.copy(screen = if (it.kind == null) Screen.Welcome else Screen.Home,
            send = SendPhase.Editing, checkingBackup = false, selectedCoins = null, spendable = null, scan = ScanPhase.Idle, refreshing = false, message = null) }
        if (traceRestore) platform.markReady("trace-restore-background")
    }


    /** Kilojoin: the pools and this wallet's rounds in them. */
    val pools: PoolsModel = PoolsModel(platform, { _state.value },
        gatherCoins = {
            val s = _state.value; val zpub = s.zpub ?: error("No wallet.")
            require(pending(zpub) == null) { "Resolve the pending payment before joining a pool." }
            eligibleCoins(scanner.gatherUtxos(s.rows.filter { it.isUsed }, s.endpoint, s.pinned), frozenStore.read(zpub), null)
        },
        verifyCoins = { coins ->
            val s = _state.value; val zpub = s.zpub ?: error("No wallet.")
            require(pending(zpub) == null) { "Resolve the pending payment before joining a pool." }
            require(eligibleCoins(coins, frozenStore.read(zpub), null).size == coins.size) { "A selected pool coin is frozen." }
            scanner.verifyCoins(zpub, coins, s.endpoint, s.pinned, taprootXpub = s.activeTaproot)
        },
        onRoundDone = { refresh() },
        checkPolicy = { ids ->
            val zpub = state.value.zpub ?: error("No wallet.")
            require(pending(zpub) == null) { "Resolve the pending payment before using a pool." }
            require(ids.none { it in frozenStore.read(zpub) }) { "A pool input is frozen. Nothing was signed." }
            require(ids.none { it in joinBlaket.lockedOutpoints() }) { "A pool input is in a JoinBlaket payment. Nothing was signed." }
        },
        externalLocked = { joinBlaket.lockedOutpoints() },
        externalScripts = { joinBlaket.heldChangeScripts() })

    /** PAY THROUGH JOINBLAKET (Android 1.6.0): this wallet as a JoinMarket taker, one payment at a time. */
    val joinBlaket: JoinBlaketModel = JoinBlaketModel(platform, { _state.value },
        gatherCoins = { s ->
            val zpub = requireNotNull(s.zpub)
            eligibleCoins(scanner.gatherUtxos(s.rows.filter { it.isUsed && (it.type == null || it.type == ScriptType.P2WPKH) }, s.endpoint, s.pinned),
                frozenStore.read(zpub), s.selectedCoins)
        },
        verifyCoins = { s, coins -> scanner.verifyCoins(requireNotNull(s.zpub), coins, s.endpoint, s.pinned) },
        heldByPools = { pools.lockedOutpoints() + pools.waitingOutpoints().keys },
        poolScripts = { pools.reservedScripts() },
        onSent = { refresh() },
        walletEpoch = { walletEpoch },
        checkPolicy = { s, ids ->
            val zpub = requireNotNull(s.zpub)
            require(pending(zpub) == null) { "Resolve the pending payment before using JoinBlaket." }
            require(state.value.send is SendPhase.Editing) { "Finish or edit the other payment before using JoinBlaket." }
            require(ids.none { it in frozenStore.read(zpub) }) { "A JoinBlaket input is frozen. Nothing was signed." }
            require(s.selectedCoins == null || ids.all { it in s.selectedCoins }) { "A JoinBlaket input is not selected." }
        },
        persistSigned = { s, raw ->
            val zpub = requireNotNull(s.zpub)
            check(pending(zpub) == null) { "Resolve the pending payment first." }
            TxParse.parse(raw) // Reject invalid bytes before recording a recoverable payment.
            savePending(zpub, raw)
        })

    /** Screenshot mode: what the send form starts with (address, amount). */
    var demoSend: Pair<String, Long>? = null
        private set

    /** Coins a Kilojoin round past its waiting step or a JoinBlaket payment holds: a normal send leaves them alone. */
    private fun heldOutpoints(): Set<String> = pools.lockedOutpoints() + joinBlaket.lockedOutpoints()

    /** The wallet's mined rewards still locked (shown under the balance), or null before they were looked up. */
    private val _immature = MutableStateFlow<Scanner.Immature?>(null)
    val immature: StateFlow<Scanner.Immature?> = _immature
    private var immatureAsked: String? = null

    /**
     * Looks up the mined rewards that can't be spent yet (what SEND leaves out), again only when the
     * wallet, its balance or the tip changed (Android 1.4.0 `refreshImmature`).
     */
    fun refreshImmature() {
        val s = _state.value
        val rows = s.rows.filter { it.isUsed }
        if (rows.isEmpty() || s.height <= 0) return
        val key = "${s.zpub}|${s.activeTaproot}|${s.height}|${s.total}|${rows.size}"
        if (immatureAsked == key) return
        immatureAsked = key
        if (platform.demoScreen?.substringBefore('@') == "immature") {
            // Screenshot mode: two made-up rewards mined from the long-maturity block, so the note shows.
            val a = SpendableUtxo("c0".repeat(32), 0, 312_500_000, 0, 3, s.height - 1200)
            val b = SpendableUtxo("c1".repeat(32), 0, 312_480_000, 0, 5, s.height - 40)
            _immature.value = Scanner.Immature(s.height, listOf(a, b).map { Scanner.ImmatureCoin(it, Scanner.maturesAt(it.height)) }, 540.0)
            return
        }
        scope.launch {
            runCatching { scanner.immature(rows, chainEp(s), chainPin(s)) }
                .onSuccess { im -> if (sameWallet(s)) _immature.value = im }
                .onFailure { immatureAsked = null }
        }
    }

    /**
     * The channels a channel.backup holds, read with the node's keys from the recovery words (one
     * unlock): what restoring it will close. A backup of other words is refused ([Scb.WrongSeed]).
     */
    internal fun authenticateWallet(reason: String, done: (Boolean, String?) -> Unit) =
        loadCurrentWords(reason) { secret, err -> done(secret != null, err) }

    private fun loadCurrentWords(reason: String, done: (String?, String?) -> Unit) {
        val s = state.value
        val id = s.walletId
        if (id == null || s.kind != WalletKind.HOT) { done(null, "Select a spending wallet."); return }
        val generation = walletEpoch
        platform.seeds.load(id, reason) { secret, error ->
            if (generation == walletEpoch && state.value.walletId == id) done(secret, error)
        }
    }

    fun readChannelBackup(file: ByteArray, done: (Result<List<com.kilombino.kilowallet.core.ln.Scb.Channel>>) -> Unit) {
        loadCurrentWords(I18n.tr("Read the channel backup")) load@{ secret, error ->
            if (secret == null) { done(Result.failure(IllegalStateException(error ?: "Not unlocked."))); return@load }
            scope.launch {
                done(runCatching {
                    withContext(Dispatchers.Default) {
                        val (words, pass) = decodeSecret(secret)
                        val seed = Bip39.toSeed(words, pass)
                        val root = com.kilombino.kilowallet.core.ln.LnSeed.root(seed)
                        seed.fill(0)
                        try { com.kilombino.kilowallet.core.ln.Scb.decode(file, root) } finally { root.wipe() }
                    }
                })
            }
        }
    }

    /** Lightning: the node on this phone (LND linked in), ported from Android's ln/Lightning.kt. */
    private val offlinePlatform = object : AppPlatform by platform {
        override val lightning: LightningPlatform? = null
        override val ark: ArkPlatform? = null
        override val prefs = object : Prefs {
            override fun get(key: String): String? = null
            override fun put(key: String, value: String?) {}
        }
    }
    private val offlineModels by lazy { LightningModel(offlinePlatform) to ArkModel(offlinePlatform, ::authenticateWallet) }
    private var engineModels: Pair<LightningModel, ArkModel>? = null
    private var modelsId: String? = null
    private fun engineId(): String? = if (platform.demoScreen != null) "demo"
        else state.value.takeIf { it.kind == WalletKind.HOT }?.zpub?.let(WalletCatalog::idFor)
    internal fun engineAccess() = engineId()?.let(nativeEngineLease::permits) == true
    private fun currentEngines(): Pair<LightningModel, ArkModel> {
        val id = engineId() ?: return offlineModels
        if (!nativeEngineLease.claim(id)) return offlineModels
        if (modelsId == id) engineModels?.let { return it }
        val scoped = platform.forEngineWallet(id)
        return (LightningModel(scoped) to ArkModel(scoped, ::authenticateWallet)).also {
            modelsId = id; engineModels = it
        }
    }
    val lightning get() = currentEngines().first
    val ark get() = currentEngines().second

    // No tagged source of wallet-owned ROBLO holds. Never lend a default node to this bridge.
    val robloLn: RobloLnModel? get() = null


    /** 🫙 JM: the JoinMarket (Jam) wallet, read-only, through the wallet's Electrum server. */
    val jam = JamModel(platform, scanner, { _state.value.let { it.endpoint to it.pinned } }, { _state.value.gapLimit })

    private var swapSession: Triple<String, Long, KiloswapModel>? = null
    private val swapStorageMutex = kotlinx.coroutines.sync.Mutex()
    val kiloswap: KiloswapModel?
        get() {
            val id = engineId() ?: return null
            if (!nativeEngineLease.claim(id)) return null
            val epoch = walletEpoch
            swapSession?.takeIf { it.first == id && it.second == epoch }?.let { return it.third }
            val scoped = platform.forEngineWallet(id)
            if (scoped === platform && platform.demoScreen == null) return null
            fun owner() {
                check(walletEpoch == epoch && engineId() == id && engineAccess()) { "Reopen Kiloswap in its owning wallet." }
            }
            fun current(): UiState { owner(); return state.value }
            val model = KiloswapModel(scoped, lightning, object : com.kilombino.kilowallet.core.ln.Kiloswap.Wallet {
                override suspend fun tip(): Int {
                    val s = current()
                    return scanner.electrum(s.endpoint, s.pinned) { owner(); it.blockHeight() }
                }
                override suspend fun confirmations(txid: String, script: ByteArray): Int {
                    val s = current()
                    return scanner.electrum(s.endpoint, s.pinned) { c ->
                        owner()
                        val tip = c.blockHeight()
                        val h = c.history(com.kilombino.kilowallet.core.crypto.Address.electrumScriptHash(script)).firstOrNull { it.txid == txid }?.height ?: 0
                        if (h <= 0) 0 else tip - h + 1
                    }
                }
                override suspend fun broadcast(hex: String): String {
                    val s = current()
                    return scanner.broadcast(hex, s.endpoint, s.pinned)
                }
            }, { withContext(Dispatchers.Main) { owner(); reserveReceive(fresh = true) } }, ::owner, swapStorageMutex)
            swapSession = Triple(id, epoch, model)
            return model
        }

    private companion object {
        const val K_HIDE = "privacy.hideAmounts"
        // Before 1.0 one wallet at a time (kind + key); read once and moved to the keys below.
        const val K_KIND = "wallet.kind"
        const val K_ZPUB = "wallet.zpub"
        const val K_HOT = "wallet.hot.zpub"
        const val K_WATCH = "wallet.watch.key"
        const val K_WATCH_TYPE = "wallet.watch.type"
        const val K_TPUB = "wallet.hot.tpub"
        const val K_RECV_TR = "wallet.hot.taproot"
        const val K_ACTIVE = "wallet.active"
        const val K_HOST = "server.host"
        const val K_PORT = "server.port"
        const val K_FIAT = "fiat"
        const val K_SIMPLE = "ui.simple"
        const val K_STREET = "ui.street"
        const val K_BAL_BTC = "ui.balance_btc"
        const val K_REFRESH = "refresh.seconds"
        const val K_GAP = "scan.gap"
        const val K_TOR_ONLY = "tor.only"
        const val K_TOR_ELECTRUM = "tor.electrum"
        /** Your own node by RPC (Android 1.6.0): its connections (Keychain, they carry the password) and whether it is used. */
        const val K_RPC = "rpc.conns"
        const val K_RPC_ON = "rpc.on"
        const val K_MARKET = "market.json"
        const val K_MARKET_AT = "market.fetched"
        /** Screenshot mode's price: no network, the same figures every run. */
        /** Screenshots: Jam's export of "abandon … about" (JoinMarket-NG's zpubs) with one bond (Android's JoinMarketTest). */
        const val DEMO_JAM = "kilowallet-jm:v1:{\"n\":\"mainnet\",\"x\":[" +
            "\"zpub6rFR7y4Q2AijBEqTUquhVz398htDFrtymD9xYYfG1m4wAcvPhXNfE3EfH1r1ADqtfSdVCToUG868RvUUkgDKf31mGDtKsAYz2oz2AGutZYs\"," +
            "\"zpub6rFR7y4Q2AijF6Gk1bofHLs1d66hKFamhXWdWBup1Em25wfabZqkDqvaieV63fDQFaYmaatCG7jVNUpUiM2hAMo6SAVHcrUpSnHDpNzucB7\"," +
            "\"zpub6rFR7y4Q2AijHxf5H8YD9SZ1S1hrLi3PmbR9iJeVVZSJmK8R86EPCwBhyTaycoeXEVqLigViktQUy2tt3yLnvcZ7BcXz9QxHrLjaTeJn3xL\"," +
            "\"zpub6rFR7y4Q2AijKtJ66XKz29oDCtvXLTHgJ71fjNCS5kWGi97AcTfHkPPxL9GNPzR2TaqfcJx2WrcfQEHCjx7LcJz3jwwvQm4D1fcW7aiGxfT\"," +
            "\"zpub6rFR7y4Q2AijM8GBWicX3FmPEK8juiGC1TueN7qQzGFLTKQbFrQsgBwrco3DgKidS4DwYUC12UULUux5XvPtgzmy1HoDpDhGABnnEyBQzsL\"]," +
            "\"b\":[[82,1793491200]]}"
        const val DEMO_MARKET = """{"xbtUsd":360.0,"xbtEur":321.5,"fiatPerUsd":{"EUR":0.893,"GBP":0.748,"JPY":156.8}}"""
        fun pinKey(e: NodeEndpoint) = "pin.${e.host}:${e.port}"
    }

    init {
        // Tor's two settings (Android: "Only over Tor" on by default, Electrum through Tor off).
        com.kilombino.kilowallet.core.tor.Tor.only = prefs.get(K_TOR_ONLY) != "0"
        com.kilombino.kilowallet.core.tor.Tor.electrum = prefs.get(K_TOR_ELECTRUM) == "1"
        // Back from the background: Tor's port may be gone (iOS suspends the app); it comes back
        // before the node and the pools need it again.
        platform.onForeground { scope.launch { runCatching { com.kilombino.kilowallet.core.tor.Tor.onForeground() } } }
        val host = prefs.get(K_HOST)
        val port = prefs.get(K_PORT)?.toIntOrNull()
        val endpoint = if (host != null && port != null) NodeEndpoint(host, port, true) else NodeEndpoint.DEFAULT
        try {
            val saved = WalletCatalog(prefs)
            saved.value.pending?.let {
                if (platform.seeds.hasSeed(it.id)) saved.finish(select = false) else saved.abort()
            }
            catalog = saved
            val active = saved.value.wallets.firstOrNull { it.id == saved.value.active }
            _state.value = UiState(screen = if (active == null) Screen.Welcome else Screen.Home,
                wallets = saved.value.wallets, walletId = active?.id, kind = active?.kind, zpub = active?.zpub,
                watchType = active?.let { prefs.get(K_WATCH_TYPE + it.id) }?.let(ScriptType::valueOf),
                taprootXpub = active?.let { prefs.get(K_TPUB + it.id) },
                receiveTaproot = active?.let { prefs.get(K_RECV_TR + it.id) } == "1",
                simple = prefs.get(K_SIMPLE) == "1", hidden = prefs.get(K_STREET) == "1", streetMode = prefs.get(K_STREET) == "1",
                refreshSeconds = prefs.get(K_REFRESH)?.toIntOrNull() ?: 300, gapLimit = prefs.get(K_GAP)?.toIntOrNull()?.coerceIn(5,200) ?: 20,
                endpoint = endpoint, pinned = prefs.get(pinKey(endpoint)),
                newWalletName = WalletCatalog.nextName(saved.value.wallets), hideAmounts = prefs.get(K_HIDE) == "true", amountUnit = savedUnit(), balanceBtc = prefs.get(K_BAL_BTC) == "1",
                fiat = prefs.get(K_FIAT) ?: "USD", market = prefs.get(K_MARKET)?.let { j -> runCatching { MarketFeed.parse(j, prefs.get(K_MARKET_AT)?.toLongOrNull() ?: 0L) }.getOrNull() })
            loadNotes()
            if (active != null) scan()
        } catch (e: Exception) {
            _state.value = UiState(endpoint = endpoint, pinned = prefs.get(pinKey(endpoint)),
                message = "Could not open the wallet list. Existing data was not changed. ${e.message ?: ""}")
        }
        refreshPrice()
        if (platform.demoScreen == null) pools.attach()
        if (platform.demoScreen == null && state.value.kind == WalletKind.HOT) lightning.resume()
        if (platform.demoScreen == null && state.value.kind == WalletKind.HOT) ark.resume()
    }

    // ------------------------------------------------------------------ Lightning

    /**
     * Turns Lightning on: the words are unlocked once (Face ID), the node's wallet is made from
     * them and they never reach it otherwise.
     */
    fun enableLightning() {
        val target = lightning
        val started = state.value
        if (!target.available) { say("This build has no Lightning engine."); return }
        loadCurrentWords(I18n.tr("Turn on Lightning")) load@{ secret, error ->
            if (secret == null) { say(error ?: "Not unlocked: Lightning stays off."); return@load }
            scope.launch {
                runCatching {
                    val (words, pass) = decodeSecret(secret)
                    val seed = withContext(Dispatchers.Default) { Bip39.toSeed(words, pass) }
                    if (!sameWallet(started)) { seed.fill(0); return@runCatching }
                    target.chainTip = started.height
                    withContext(Dispatchers.Default) { try { target.enable(seed) } finally { seed.fill(0) } }
                }.onFailure { say(it.message ?: "Lightning did not start.") }
            }
        }
    }

    /**
     * Unlocks the hot wallet's words once (Face ID / passcode) and hands them to [use] with their
     * passphrase, for Ark: its own words are made from them, and restoring compares against them.
     */
    fun withWords(reason: String, use: (List<String>, String) -> Unit) {
        loadCurrentWords(I18n.tr(reason)) load@{ secret, error ->
            if (secret == null) { ark.say("Error: " + (error ?: "not unlocked")); return@load }
            runCatching { decodeSecret(secret) }.onSuccess { (w, p) -> use(w, p) }.onFailure { ark.say("Error: " + (it.message ?: "$it")) }
        }
    }

    // ------------------------------------------------------------------ price (Android 1.2.3: 36 currencies)

    private var priceTriedMs = 0L

    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun nowMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    /**
     * The XBT price from mempool.kilombino.com, at most once per the feed's poll interval (5 min),
     * and after a failure not again for 10 minutes. Nothing is asked while prices are off. The
     * request carries nothing about the wallet: it is the same for everyone.
     */
    fun refreshPrice(force: Boolean = false) {
        val s = _state.value
        if (s.fiat == Fiat.OFF) return
        if (platform.demoScreen != null) {
            _state.update { it.copy(market = MarketFeed.parse(DEMO_MARKET, 0L)) }
            return
        }
        val now = nowMs()
        val m = s.market
        if (!force && m != null && now - m.fetchedMs < m.pollMinutes * 60_000L) return
        if (now - priceTriedMs < (if (force) 60_000L else 10 * 60_000L)) return
        priceTriedMs = now
        scope.launch {
            val body = suspendCancellableCoroutine<String?> { c -> platform.httpGet(MarketFeed.API) { c.resume(it) } } ?: return@launch
            val parsed = runCatching { MarketFeed.parse(body, now) }.getOrNull() ?: return@launch
            if (parsed.xbtUsd == null) return@launch
            prefs.put(K_MARKET, body); prefs.put(K_MARKET_AT, now.toString())
            _state.update { it.copy(market = parsed) }
        }
    }

    /** [code]: a [Fiat] currency, or [Fiat.OFF]. One choice for the whole app. */
    fun setFiat(code: String) {
        prefs.put(K_FIAT, code)
        _state.update { it.copy(fiat = code) }
        refreshPrice()
    }

    private fun showCatalog(scanSelected: Boolean = true) {
        val saved = catalog?.value ?: return
        pools.detach()
        cancelAction(); scanJob?.cancel(); walletEpoch++; receiveSession = null
        val active = saved.wallets.firstOrNull { it.id == saved.active }
        val previous = state.value
        _state.value = UiState(screen = if (active == null) Screen.Welcome else Screen.Home,
            wallets = saved.wallets, walletId = active?.id, kind = active?.kind, zpub = active?.zpub,
                watchType = active?.let { prefs.get(K_WATCH_TYPE + it.id) }?.let(ScriptType::valueOf),
                taprootXpub = active?.let { prefs.get(K_TPUB + it.id) },
                receiveTaproot = active?.let { prefs.get(K_RECV_TR + it.id) } == "1",
                simple = prefs.get(K_SIMPLE) == "1", hidden = prefs.get(K_STREET) == "1", streetMode = prefs.get(K_STREET) == "1",
                refreshSeconds = prefs.get(K_REFRESH)?.toIntOrNull() ?: 300, gapLimit = prefs.get(K_GAP)?.toIntOrNull()?.coerceIn(5,200) ?: 20,
            endpoint = previous.endpoint, pinned = prefs.get(pinKey(previous.endpoint)),
            newWalletName = WalletCatalog.nextName(saved.wallets), hideAmounts = prefs.get(K_HIDE) == "true", amountUnit = savedUnit(), balanceBtc = prefs.get(K_BAL_BTC) == "1",
                fiat = prefs.get(K_FIAT) ?: "USD", market = prefs.get(K_MARKET)?.let { j -> runCatching { MarketFeed.parse(j, prefs.get(K_MARKET_AT)?.toLongOrNull() ?: 0L) }.getOrNull() })
        loadNotes()
        if (scanSelected && active != null) scan()
        if (platform.demoScreen == null) pools.attach()
    }

    private fun loadNotes() {
        val zpub = state.value.zpub ?: return
        loadFrozen(zpub)
        runCatching { recipientsStore.read(zpub) }
            .onSuccess { list -> _state.update { it.copy(recipients = list, recipientError = null) } }
            .onFailure { _state.update { it.copy(recipientError = "Saved recipients could not be read. Existing data was preserved.") } }
        _state.update { it.copy(backupCheckedAt = prefs.get(backupKey(zpub))?.toLongOrNull()) }
        runCatching { transactionNotes.read(zpub) }
            .onSuccess { notes -> _state.update { it.copy(notes = notes) } }
            .onFailure { say("Could not read local notes. Existing notes were not changed.") }
    }

    private fun savedUnit() = if (prefs.get("display.unit") == "XBT") AmountUnit.XBT else AmountUnit.SATS
    fun setAmountUnit(unit: AmountUnit) {
        if (state.value.send is SendPhase.Signing) return
        runCatching { prefs.put("display.unit", unit.name) }
            .onSuccess { _state.update { it.copy(amountUnit = unit) } }
            .onFailure { say("Could not save the display unit.") }
    }

    fun saveRecipient(walletId: String, address: String, name: String): Boolean {
        val s = state.value
        if (s.walletId != walletId || s.send is SendPhase.Signing) return false
        val zpub = s.zpub ?: return false
        return runCatching {
            val list = recipientsStore.save(zpub, address, name)
            _state.update { it.copy(recipients = list, recipientError = null) }
            true
        }.getOrElse { say(it.message ?: "Could not save recipient."); false }
    }

    fun removeRecipient(walletId: String, address: String) {
        val s = state.value
        if (s.walletId != walletId || s.send is SendPhase.Signing) return
        val zpub = s.zpub ?: return
        runCatching { recipientsStore.remove(zpub, address) }
            .onSuccess { list -> _state.update { it.copy(recipients = list) } }
            .onFailure { say("Could not remove recipient. Existing data was preserved.") }
    }

    private fun backupKey(zpub: String) = "backup.checked." + WalletCatalog.idFor(zpub)
    fun startBackupCheck() {
        val s = state.value
        if (s.kind != WalletKind.HOT || s.send is SendPhase.Signing) return
        cancelAction()
        val epoch = actionEpoch
        platform.seeds.load(s.walletId ?: WalletCatalog.LEGACY_ID, "Check the written backup for ${s.walletName}") { secret, error ->
            if (!isCurrent(epoch, s)) return@load
            if (secret == null) { say(error ?: "Not unlocked."); return@load }
            go(Screen.BackupCheck)
        }
    }

    fun verifyBackup(words: List<String>, passphrase: String) {
        val s = state.value
        val zpub = s.zpub ?: return
        if (s.screen != Screen.BackupCheck || s.kind != WalletKind.HOT || s.checkingBackup) return
        val clean = words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (!Bip39.isValid(clean)) { say("Check the word count, spelling and order."); return }
        cancelAction()
        val epoch = actionEpoch
        _state.update { it.copy(checkingBackup = true) }
        sendJob = scope.launch {
            try {
                val recovered = withContext(cryptoDispatcher) { Signer.accountZpub(clean, passphrase) }
                if (!isCurrent(epoch, s)) return@launch
                require(WalletCatalog.idFor(recovered) == WalletCatalog.idFor(zpub)) {
                    "These words and passphrase do not match this wallet. Check your written backup."
                }
                val time = platform.nowMillis()
                prefs.put(backupKey(zpub), time.toString())
                _state.update { it.copy(screen = Screen.Settings, checkingBackup = false, backupCheckedAt = time,
                    message = "Backup verified for ${s.walletName}. Keep your written backup secure.") }
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) { if (isCurrent(epoch, s)) _state.update { it.copy(checkingBackup = false,
                  message = e.message ?: "Could not verify backup.") } }
        }
    }

    private fun loadFrozen(zpub: String) {
        runCatching { frozenStore.read(zpub) }
            .onSuccess { coins -> _state.update { it.copy(frozenCoins = coins, coinPolicyError = null) } }
            .onFailure { _state.update { it.copy(coinPolicyError = "Frozen coin settings could not be read. Spending is blocked until they can be recovered.") } }
    }

    fun setManualCoins(manual: Boolean) {
        if (state.value.send !is SendPhase.Editing) return
        _state.update { it.copy(selectedCoins = if (manual) emptySet() else null) }
    }

    fun selectCoin(id: String, selected: Boolean) {
        val s = state.value
        if (s.send !is SendPhase.Editing || s.selectedCoins == null || id in s.frozenCoins ||
            s.spendable?.none { it.coinId() == id } != false) return
        _state.update { it.copy(selectedCoins = if (selected) s.selectedCoins + id else s.selectedCoins - id) }
    }

    fun freezeCoin(id: String, freeze: Boolean) {
        val s = state.value
        val zpub = s.zpub ?: return
        if (s.send !is SendPhase.Editing || pending(zpub) != null ||
            (s.spendable?.none { it.coinId() == id } != false && id !in s.frozenCoins)) return
        runCatching { frozenStore.set(zpub, id, freeze) }
            .onSuccess { next -> _state.update { it.copy(frozenCoins = next, selectedCoins = it.selectedCoins?.minus(id), coinPolicyError = null) } }
            .onFailure { loadFrozen(zpub); say("Could not change the frozen coin setting. Existing settings were preserved.") }
    }

    private fun allowedCoins(s: UiState, coins: List<SpendableUtxo>): List<SpendableUtxo> {
        require(!joinBlaket.running && !joinBlaket.preparing.value) { "Finish or cancel the JoinBlaket payment first." }
        // Read durable policy every time, including the final signing boundary.
        val frozen = frozenStore.read(requireNotNull(s.zpub))
        return eligibleCoins(coins, frozen, s.selectedCoins).filter { it.coinId() !in heldOutpoints() }
    }

    fun availableCoins(): List<SpendableUtxo> = runCatching {
        allowedCoins(state.value, state.value.spendable ?: emptyList())
    }.getOrDefault(emptyList())

    fun toggleHideAmounts() {
        val hide = !state.value.hideAmounts
        runCatching { prefs.put(K_HIDE, hide.toString()) }
            .onSuccess { _state.update { it.copy(hideAmounts = hide) } }
            .onFailure { say("Could not save the privacy setting.") }
    }

    fun saveTransactionNote(walletId: String, txid: String, label: String, note: String): Boolean {
        val s = state.value
        if (s.walletId != walletId || s.txs.none { it.txid == txid }) return false
        val zpub = s.zpub ?: return false
        return runCatching {
            val notes = transactionNotes.save(zpub, txid, label, note)
            _state.update { it.copy(notes = notes) }
            true
        }.getOrElse { say(it.message ?: "Could not save the note."); false }
    }

    fun exportHistory() {
        val s = state.value
        if (exporting || s.send is SendPhase.Signing) return
        val syncedAt = s.lastSyncedAt ?: run { say("Refresh this wallet successfully before exporting its history."); return }
        val zpub = s.zpub ?: return
        // Read storage again so unreadable notes cannot silently disappear from an export.
        val csv = runCatching { transactionCsv(s.walletName, s.txs, transactionNotes.read(zpub), syncedAt) }
            .getOrElse { say("Could not read local notes for export."); return }
        exporting = true
        try {
            platform.shareCsv("kilowallet-history.csv", csv) { error ->
                exporting = false
                if (error != null && state.value.walletId == s.walletId) say(error)
            }
        } catch (e: Exception) { exporting = false; say("Could not open the share sheet.") }
    }

    private fun poolActionBlocked(): Boolean {
        if (joinBlaket.running || joinBlaket.preparing.value) {
            say("Finish or cancel the JoinBlaket payment before changing wallets, servers or making another payment.")
            return true
        }
        val active = pools.state.value
        if (active.busy != null || active.rounds.any { it.phase != com.kilombino.kilowallet.core.kilojoin.PoolSession.Phase.ABORTED &&
            it.phase != com.kilombino.kilowallet.core.kilojoin.PoolSession.Phase.CONFIRMED }) {
            say("Finish or leave the active Kilojoin round before changing wallets, servers or making another payment.")
            return true
        }
        return false
    }

    fun selectWallet(id: String) {
        if (poolActionBlocked()) return
        if (setupBusy || state.value.send is SendPhase.Signing) return
        runCatching { requireNotNull(catalog).select(id); showCatalog() }
            .onFailure { say(it.message ?: "Could not select wallet.") }
    }

    fun renameWallet(id: String, name: String) {
        if (setupBusy || state.value.send is SendPhase.Signing) return
        runCatching {
            requireNotNull(catalog).rename(id, name)
            _state.update { it.copy(wallets = catalog!!.value.wallets) }
        }.onFailure { say(it.message ?: "Could not rename wallet.") }
    }

    fun addWallet() {
        if (poolActionBlocked()) return
        if (setupBusy || state.value.send is SendPhase.Signing) return
        if (catalog == null) { say("Wallet storage is unavailable. Restart the app before adding a wallet."); return }
        if (state.value.wallets.size >= WalletCatalog.LIMIT) { say("This device supports up to 20 wallets."); return }
        go(Screen.Welcome)
        _state.update { it.copy(newWalletName = WalletCatalog.nextName(it.wallets)) }
    }

    fun setNewWalletName(name: String) {
        if (!setupBusy) _state.update { it.copy(newWalletName = name.take(40)) }
    }

    fun go(screen: Screen) {
        if ((screen in listOf(Screen.Wallets, Screen.Welcome, Screen.Restore, Screen.Watch, Screen.Send) ||
            screen is Screen.Replace || screen is Screen.CreateShow || screen is Screen.CreateConfirm) && poolActionBlocked()) return
        if (setupBusy || _state.value.send is SendPhase.Signing) return
        cancelAction()
        if (screen in listOf(Screen.Wallets, Screen.Welcome, Screen.Restore, Screen.Watch) || screen is Screen.CreateShow || screen is Screen.CreateConfirm) {
            scanJob?.cancel(); walletEpoch++
            _state.update { it.copy(scan = ScanPhase.Idle, refreshing = false, certChanged = null) }
        }
        if (screen != Screen.Receive || state.value.screen != Screen.Receive) receiveSession = null
        _state.update { it.copy(screen = screen, message = null, checkingBackup = false, selectedCoins = if (screen == Screen.Send) it.selectedCoins else null) }
        if (screen == Screen.Send) openSend()
        if (screen == Screen.Pools && platform.demoScreen == null) pools.attach()
        if (screen is Screen.Replace || screen is Screen.Cpfp) {
            _state.update { it.copy(send = SendPhase.Editing) }
            val s = _state.value
            if (platform.demoScreen == null) scope.launch {
                val rate = scanner.suggestedFeeRate(chainEp(s), chainPin(s))
                _state.update { it.copy(suggestedRate = rate) }
            }
        }
    }

    fun back() {
        val s = _state.value
        go(when {
            s.kind == null -> Screen.Welcome
            s.screen == Screen.PoolCreate || s.screen is Screen.PoolJoin -> Screen.Pools
            s.screen == Screen.PoolPay -> Screen.Send
            s.screen == Screen.TorLog -> Screen.Settings
            else -> Screen.Home
        })
    }

    // ------------------------------------------------------------------ main screen (Android 1.4.4)

    fun selectTab(tab: Tab) {
        _state.update { it.copy(tab = tab, screen = Screen.Home) }
        if (tab == Tab.POOLS && platform.demoScreen == null) pools.attach()
    }

    fun setSimple(on: Boolean) {
        prefs.put(K_SIMPLE, if (on) "1" else null)
        _state.update { it.copy(simple = on, tab = Tab.BTC, screen = Screen.Home) }
    }

    fun toggleHidden() = _state.update { it.copy(hidden = !it.hidden) }

    /** The sats ↔ BTC switch next to the balance (kept); only the balance card follows it. */
    fun setBalanceBtc(on: Boolean) {
        prefs.put(K_BAL_BTC, if (on) "1" else null)
        _state.update { it.copy(balanceBtc = on) }
    }

    fun setStreetMode(on: Boolean) {
        prefs.put(K_STREET, if (on) "1" else null)
        _state.update { it.copy(streetMode = on, hidden = on || it.hidden) }
    }

    fun setRefreshSeconds(seconds: Int) {
        prefs.put(K_REFRESH, seconds.toString())
        _state.update { it.copy(refreshSeconds = seconds, nextRefreshAt = if (seconds > 0) nowMs() + seconds * 1000L else 0L) }
    }

    /** The next refresh is due [seconds] from now (the main screen calls it after each one). */
    fun scheduleRefresh() {
        val sec = _state.value.refreshSeconds
        _state.update { it.copy(nextRefreshAt = if (sec > 0) nowMs() + sec * 1000L else 0L) }
    }

    fun setGapLimit(gap: Int) {
        val g = gap.coerceIn(5, 200)
        prefs.put(K_GAP, g.toString())
        _state.update { it.copy(gapLimit = g) }
    }

    /** ⏻: the wallet is locked on screen until it is unlocked again (iOS apps do not quit themselves). */
    fun lock() = _state.update { it.copy(locked = true, hidden = it.streetMode || it.hidden) }

    fun unlock() {
        if (_state.value.kind != WalletKind.HOT || platform.demoScreen != null) { _state.update { it.copy(locked = false) }; return }
        loadCurrentWords(I18n.tr("Unlock Kilowallet")) load@{ secret, error ->
            if (secret == null) { say(error ?: "Not unlocked."); return@load }
            _state.update { it.copy(locked = false) }
        }
    }

    /** 🤖 ROBLO: Face ID first, as for the wallets (Android: the fingerprint). */
    fun openRoblo() {
        if (platform.roblo == null) return
        if (platform.demoScreen != null) { _state.update { it.copy(roblo = true, jam = false) }; return }
        val selected = state.value
        if (selected.kind != WalletKind.HOT || selected.walletId == null) {
            say("Select and unlock a spending wallet before opening Roblosats.")
            return
        }
        authenticateWallet("Open Roblosats") { ok, error ->
            if (!ok) { say(error ?: "Not unlocked."); return@authenticateWallet }
            _state.update { it.copy(roblo = true, jam = false) }
        }
    }

    /** 🫙 JM on screen (the import dialog first when no JoinMarket wallet is watched yet). */
    fun openJam() { _state.update { it.copy(jam = true, roblo = false) }; jam.refresh() }

    fun closeJam(kind: WalletKind? = null) {
        _state.update { it.copy(jam = false) }
        if (kind != null && kind != _state.value.kind) switchWallet(kind)
    }

    /** Back from ROBLO to a wallet ([kind]; the one under it when null). */
    fun closeRoblo(kind: WalletKind? = null) {
        _state.update { it.copy(roblo = false) }
        if (kind != null && kind != _state.value.kind) switchWallet(kind)
    }

    /** Screenshot mode (a throwaway demo wallet, nothing sent anywhere). */
    val isDemo: Boolean get() = platform.demoScreen != null
    /** The screenshot run's screen, without its language suffix; null in a real run. */
    val demoName: String? get() = platform.demoScreen?.substringBefore('@')
    val unlockName: String get() = platform.unlockName

    fun dismissMessage() = _state.update { it.copy(message = null) }
    private fun say(msg: String) = _state.update { it.copy(message = msg) }

    // ------------------------------------------------------------------ setting up a wallet

    fun startCreate(words: Int) = go(Screen.CreateShow(Bip39.generate(words)))

    fun wroteDown(words: List<String>) {
        val positions = words.indices.shuffled().take(3).sorted()
        go(Screen.CreateConfirm(words, positions))
    }

    /** The user typed back the words at [positions]: store the seed and open the wallet. */
    fun confirmCreate(words: List<String>, answers: Map<Int, String>): Boolean {
        val confirmation = _state.value.screen as? Screen.CreateConfirm ?: return false
        val ok = words == confirmation.words && answers.keys == confirmation.positions.toSet() &&
            answers.all { (i, w) -> words.getOrNull(i) == w.trim().lowercase() }
        if (!ok) { say("That is not the word written at that position. Check your paper and try again."); return false }
        storeHot(words, "")
        return true
    }

    fun restore(words: List<String>, passphrase: String) {
        val clean = words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (clean.size !in setOf(12, 15, 18, 21, 24)) { say("Enter 12, 15, 18, 21 or 24 words."); return }
        clean.firstOrNull { !Bip39.isWord(it) }?.let { say("\"$it\" is not a recovery word."); return }
        if (!Bip39.isValid(clean)) { say("These words do not form a valid backup (the checksum does not match). Check their order."); return }
        storeHot(clean, passphrase)
    }

    private fun storeHot(words: List<String>, passphrase: String, then: () -> Unit = {}) {
        if (setupBusy || state.value.send is SendPhase.Signing) return
        val saved = catalog ?: run { say("Wallet storage is unavailable. Restart the app."); return }
        val name = runCatching { WalletCatalog.cleanName(state.value.newWalletName) }
            .getOrElse { say(it.message ?: "Invalid wallet name."); return }
        setupBusy = true
        _state.update { it.copy(settingUp = true) }
        val epoch = walletEpoch
        scope.launch {
            var seedStored = false
            var staged = false
            try {
                val zpub = withContext(cryptoDispatcher) { Signer.accountZpub(words, passphrase) }
                if (epoch != walletEpoch) return@launch
                val candidate = saved.candidate(name, WalletKind.HOT, zpub)
                // Journal the public identity before saving words. A restart can finish the
                // commit without copying, replacing or revealing any existing seed.
                saved.begin(candidate); staged = true
                val err = suspendCancellableCoroutine { c ->
                    platform.seeds.save(candidate.id, encodeSecret(words, passphrase)) { if (c.isActive) c.resume(it) }
                }
                if (err != null) { saved.abort(); staged = false; say("Could not store the words: $err"); return@launch }
                seedStored = true
                saved.finish(select = epoch == walletEpoch); staged = false
                showCatalog(scanSelected = epoch == walletEpoch)
                if (state.value.walletId == candidate.id) then()
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) {
                if (staged && !seedStored) runCatching { saved.abort() }
                say(if (seedStored) "Words were saved safely. Restart the app to finish adding this wallet."
                    else e.message ?: "Could not create the wallet")
            } finally { setupBusy = false; _state.update { it.copy(settingUp = false) } }
        }
    }

    fun watch(xpub: String, type: ScriptType? = null) {
        if (setupBusy || state.value.send is SendPhase.Signing) return
        val saved = catalog ?: run { say("Wallet storage is unavailable. Restart the app."); return }
        val raw = xpub.filterNot { it.isWhitespace() }
        val parsed = runCatching { Bip32.parseExtendedPubKey(raw) }.getOrElse { say(it.message ?: "Not a valid key."); return }
        val key = if (parsed.scriptType == ScriptType.P2PKH && type != null && type != ScriptType.P2PKH) Bip32.withScriptType(raw, type) else raw
        runCatching {
            val w = saved.candidate(state.value.newWalletName, WalletKind.WATCH, key)
            prefs.put(K_WATCH_TYPE + w.id, if (type == ScriptType.P2TR) type.name else null)
            saved.addWatch(w)
            showCatalog()
            if (parsed.depth != 3) say("Note: this key is not at account depth (m/purpose'/0'/0').")
        }.onFailure { say(it.message ?: "Could not add watch-only wallet.") }
    }

    /**
     * 🔥 HOT | 👁 WATCH: show the other wallet. Both live side by side (Android 1.4.4): switching
     * changes what is on screen, nothing is deleted.
     */
    fun switchWallet(kind: WalletKind) {
        state.value.wallets.firstOrNull { it.kind == kind }?.let { selectWallet(it.id) }
    }

    /** Remove the wallet on screen (its words too, for the hot one); the other one, if any, stays and is shown. */
    fun deleteWallet() {
        if (poolActionBlocked()) return
        if (setupBusy || state.value.send is SendPhase.Signing) return
        val s = state.value
        val id = s.walletId ?: WalletCatalog.LEGACY_ID
        if (s.zpub?.let { pending(it) } != null) { say("Resolve the pending payment before removing this wallet."); return }
        if (s.kind != WalletKind.HOT) {
            removeSelectedWallet(s, id)
            return
        }
        // Use the same engine identity as Kiloswap, even with a legacy seed slot.
        val owner = s.zpub?.let(WalletCatalog::idFor)
        val records = owner?.let { KiloswapRecords.forWallet(platform.forEngineWallet(it), {}, swapStorageMutex) {} }
        if (records?.tryRemoveIfSettled { removeSelectedWallet(s, id) } != true) {
            say("This wallet was kept. Check for pending Kiloswaps and unlock this device before trying again.")
        }
    }

    private fun removeSelectedWallet(s: UiState, id: String) {
        cancelAction(); scanJob?.cancel(); walletEpoch++
        // Watch-only removal must never touch a hot wallet's Keychain item.
        if (s.kind == WalletKind.HOT) platform.seeds.delete(id)?.let { say("Could not remove the wallet: $it"); return }
        runCatching {
            requireNotNull(catalog).remove(id)
            BalanceWatch.forget(prefs, id)
            val cleared = runCatching { s.zpub?.let { transactionNotes.clear(it); frozenStore.clear(it); recipientsStore.clear(it); prefs.put(backupKey(it), null) } }
            showCatalog()
            if (cleared.isFailure) say("Wallet removed, but some local annotations or settings could not be cleared.")
        }
            .onFailure { say("Could not finish removing the wallet: ${it.message ?: "storage error"}") }
    }

    // ------------------------------------------------------------------ Taproot (Android 1.2.4)

    /**
     * Hot wallet: hand out Taproot (bc1p, BIP-86) or native SegWit (bc1q, BIP-84) addresses for new
     * payments and change. Both accounts are scanned and spent from once Taproot exists, so switching
     * back and forth never hides a coin. A wallet made before 1.0 has no BIP-86 account yet: turning
     * Taproot on then needs the words once.
     */
    fun setReceiveTaproot(on: Boolean) {
        val s = _state.value
        if (s.kind != WalletKind.HOT) return
        fun apply() {
            prefs.put(K_RECV_TR + s.walletId, if (on) "1" else null)
            _state.update { it.copy(receiveTaproot = on) }
            refresh()
        }
        if (!on || s.taprootXpub != null || platform.demoScreen != null) { apply(); return }
        loadCurrentWords(I18n.tr("Turn on Taproot addresses")) load@{ secret, error ->
            if (secret == null) { say(error ?: "Not unlocked: Taproot stays off."); return@load }
            scope.launch {
                val (words, pass) = decodeSecret(secret)
                val tpub = withContext(Dispatchers.Default) { Signer.accountTpub(words, pass) }
                if (!sameWallet(s)) return@launch
                prefs.put(K_TPUB + s.walletId, tpub)
                _state.update { it.copy(taprootXpub = tpub, rows = emptyList()) }
                apply()
                scan()
            }
        }
    }

    /** Show the recovery words after Face ID / Touch ID / passcode. */
    fun revealWords() {
        if (state.value.kind != WalletKind.HOT) return
        cancelAction()
        val epoch = actionEpoch
        val snapshot = state.value
        platform.seeds.load(snapshot.walletId ?: WalletCatalog.LEGACY_ID, "Show recovery words for ${snapshot.walletName}") { secret, error ->
            if (!isCurrent(epoch, snapshot)) return@load
            if (secret == null) { say(error ?: "Not unlocked."); return@load }
            go(Screen.ShowWords(decodeSecret(secret).first))
        }
    }

    // ------------------------------------------------------------------ scanning

    fun scan() {
        val s = _state.value
        val zpub = s.zpub ?: return
        scanJob?.cancel()
        val scanEpoch = walletEpoch
        scanJob = scope.launch {
            _state.update { it.copy(scan = ScanPhase.Scanning("", 0, 0, s.gapLimit, 0), certChanged = null) }
            var found = 0
            val progress = runCatching { addresses.read(zpub) }.getOrElse {
                _state.update { st -> st.copy(scan = ScanPhase.Error(it.message ?: "Invalid address progress"), refreshing = false) }
                return@launch
            }
            scanner.scan(zpub, chainEp(s), chainPin(s), gap = s.gapLimit, type = s.keyType, taprootXpub = s.activeTaproot, knownReceiveCount = progress.receive,
                knownChangeCount = progress.change, walkTo = { account -> addresses.read(account).let { mapOf(0 to it.receive, 1 to it.change) } }).collect { ev ->
                if (scanEpoch != walletEpoch) return@collect
                if (ev is ScanEvent.Found) {
                    runCatching { addresses.observe(if (ev.row.type == ScriptType.P2TR) s.activeTaproot ?: zpub else zpub, listOf(ev.row)) }.exceptionOrNull()?.let { error ->
                        _state.update { it.copy(scan = ScanPhase.Error(error.message ?: "Could not save address progress"), refreshing = false) }
                        throw CancellationException("Address progress could not be saved")
                    }
                }
                when (ev) {
                    is ScanEvent.Connecting -> Unit
                    is ScanEvent.Connected -> { lightning.chainTip = ev.height; _state.update { it.copy(height = ev.height, serverVersion = ev.server) } }
                    is ScanEvent.Deriving -> _state.update {
                        val p = it.scan as? ScanPhase.Scanning
                        it.copy(scan = ScanPhase.Scanning(ev.path, ev.chainIndex, p?.gap ?: 0, p?.gapLimit ?: s.gapLimit, found))
                    }
                    is ScanEvent.Found -> { found++; _state.update { st -> st.copy(scan = (st.scan as? ScanPhase.Scanning)?.copy(gap = 0, found = found) ?: st.scan) } }
                    is ScanEvent.GapProgress -> _state.update { st ->
                        st.copy(scan = (st.scan as? ScanPhase.Scanning)?.copy(gap = ev.consecutiveEmpty, gapLimit = ev.gapLimit) ?: st.scan)
                    }
                    is ScanEvent.Done -> {
                        pinIfFirst(s.endpoint, ev.fingerprint)
                        if (!sameWallet(s)) return@collect
                        _state.update { it.copy(scan = ScanPhase.Done, rows = ev.rows, txs = ev.txs, height = ev.height, lastSyncedAt = platform.nowMillis()) }
                        s.walletId?.let { BalanceWatch.remember(prefs, it, ev.rows) }
                        platform.demoScreen?.substringBefore('@')?.takeIf { it == "home" || it == "simple" || it == "immature" }?.let { platform.markReady(it) }
                    }
                    is ScanEvent.Failed -> _state.update { it.copy(scan = ScanPhase.Error(ev.message)) }
                    is ScanEvent.CertificateChanged -> _state.update { it.copy(scan = ScanPhase.Error(ev.message), certChanged = ev.fingerprint) }
                }
            }
            if (_state.value.scan is ScanPhase.Error) platform.demoScreen?.substringBefore('@')?.takeIf { it == "home" || it == "simple" || it == "immature" }?.let { platform.markReady(it) }
        }
    }

    /**
     * Pull-to-refresh and the minute timer: the same gap-limit walk, but quiet (the balance stays on
     * screen) — so a payment to the next unused address is found too, not only to known ones.
     */
    fun refresh() {
        refreshPrice()
        // Preview screens must not start live scans while their synthetic pool state is prepared.
        if (isDemo) return
        val s = _state.value
        if (s.scan is ScanPhase.Scanning || s.refreshing) return
        if (s.rows.isEmpty() && s.scan !is ScanPhase.Done) { scan(); return }
        val zpub = s.zpub ?: return
        val scanEpoch = walletEpoch
        scanJob = scope.launch {
            _state.update { it.copy(refreshing = true) }
            val progress = runCatching { addresses.read(zpub) }.getOrElse {
                _state.update { st -> st.copy(scan = ScanPhase.Error(it.message ?: "Invalid address progress"), refreshing = false) }
                return@launch
            }
            scanner.scan(zpub, chainEp(s), chainPin(s), gap = s.gapLimit, type = s.keyType, taprootXpub = s.activeTaproot, knownReceiveCount = progress.receive,
                knownChangeCount = progress.change, walkTo = { account -> addresses.read(account).let { mapOf(0 to it.receive, 1 to it.change) } }).collect { ev ->
                if (scanEpoch != walletEpoch) return@collect
                if (ev is ScanEvent.Found) {
                    runCatching { addresses.observe(if (ev.row.type == ScriptType.P2TR) s.activeTaproot ?: zpub else zpub, listOf(ev.row)) }.exceptionOrNull()?.let { error ->
                        _state.update { it.copy(scan = ScanPhase.Error(error.message ?: "Could not save address progress"), refreshing = false) }
                        throw CancellationException("Address progress could not be saved")
                    }
                }
                when (ev) {
                    is ScanEvent.Done -> {
                        pinIfFirst(s.endpoint, ev.fingerprint)
                        if (!sameWallet(s)) return@collect
                        _state.update { it.copy(rows = ev.rows, txs = ev.txs, height = ev.height, refreshing = false, scan = ScanPhase.Done, lastSyncedAt = platform.nowMillis()) }
                        s.walletId?.let { BalanceWatch.remember(prefs, it, ev.rows) }
                    }
                    is ScanEvent.Failed -> _state.update { it.copy(refreshing = false, scan = ScanPhase.Error(ev.message), message = ev.message) }
                    is ScanEvent.CertificateChanged -> _state.update {
                        it.copy(refreshing = false, scan = ScanPhase.Error(ev.message), certChanged = ev.fingerprint)
                    }
                    else -> Unit
                }
            }
            if (scanEpoch == walletEpoch) _state.update { it.copy(refreshing = false) }
        }
    }

    /** Whether the wallet and server on screen are still those of [started]. */
    private fun sameWallet(started: UiState): Boolean =
        _state.value.zpub == started.zpub && _state.value.endpoint == started.endpoint && _state.value.activeTaproot == started.activeTaproot

    private fun pinIfFirst(endpoint: NodeEndpoint, fp: String?) {
        if (fp == null || prefs.get(pinKey(endpoint)) != null) return
        prefs.put(pinKey(endpoint), fp)
        _state.update { it.copy(pinned = fp) }
    }

    /** Leave the old pin in place (nothing is sent to the server until the user decides). */
    fun dismissCertificate() = _state.update { it.copy(certChanged = null) }

    /** The user checked the new fingerprint and trusts it. */
    fun trustNewCertificate() {
        val s = _state.value
        val fp = s.certChanged ?: return
        prefs.put(pinKey(s.endpoint), fp)
        _state.update { it.copy(pinned = fp, certChanged = null) }
        scan()
    }

    /**
     * "Tell me when the balance changes" with the app closed: the addresses are kept after each
     * scan, and iOS's background refresh checks them (BalanceWatch). Asks for permission to notify.
     */
    fun setWatchNotify(on: Boolean) {
        prefs.put(BalanceWatch.KEY_ON, if (on) "1" else null)
        if (on) _state.value.kind?.let { state.value.walletId?.let { id -> BalanceWatch.remember(prefs, id, _state.value.rows) } }
        else state.value.wallets.forEach { BalanceWatch.forget(prefs, it.id) }
        platform.scheduleBalanceWatch(on)
    }
    fun watchNotify(): Boolean = BalanceWatch.enabled(prefs)

    /** "Only over Tor": what goes over Tor never goes without it (Lightning waits for Tor). */
    fun setTorOnly(on: Boolean) {
        com.kilombino.kilowallet.core.tor.Tor.only = on
        prefs.put(K_TOR_ONLY, if (on) null else "0")
    }

    /** "Connect to the server through Tor": every Electrum server through Tor; scans again that way. */
    fun setElectrumThroughTor(on: Boolean) {
        com.kilombino.kilowallet.core.tor.Tor.electrum = on
        prefs.put(K_TOR_ELECTRUM, if (on) "1" else null)
        if (_state.value.zpub != null) scan()
    }

    // ------------------------------------------------------------------ your own node by RPC

    private var rpcCache: List<RpcConn>? = null
    /** The node's RPC connections, in the order they are tried (Android 1.6.0: Store.rpcConns). */
    fun rpcConns(): List<RpcConn> = rpcCache ?: RpcConn.listFromJson(platform.secretGet(K_RPC)).also { rpcCache = it }
    /** Read BTC from the node by RPC (true) or from the Electrum server (false). */
    fun useRpc(): Boolean = prefs.get(K_RPC_ON) == "1" && rpcConns().isNotEmpty()

    private fun nodeChangeBlocked(): Boolean {
        val s = state.value
        return setupBusy || s.send is SendPhase.Signing || s.send is SendPhase.Pending ||
            s.zpub?.let { prefs.get(pendingKey(it)) } != null || poolActionBlocked()
    }

    fun setRpcConns(list: List<RpcConn>) {
        if (nodeChangeBlocked()) return
        platform.secretPut(K_RPC, if (list.isEmpty()) null else RpcConn.listToJson(list))
        rpcCache = list
        resetChainSelection()
        if (list.isEmpty()) prefs.put(K_RPC_ON, null)
        if (_state.value.zpub != null) { _state.update { it.copy(rows = emptyList(), txs = emptyList()) }; scan() }
    }

    fun setUseRpc(on: Boolean) {
        if (nodeChangeBlocked()) return
        applyUseRpc(on)
    }

    private fun applyUseRpc(on: Boolean) {
        resetChainSelection()
        prefs.put(K_RPC_ON, if (on && rpcConns().isNotEmpty()) "1" else null)
        if (_state.value.zpub != null) { _state.update { it.copy(rows = emptyList(), txs = emptyList()) }; scan() }
    }

    private fun resetChainSelection() {
        cancelAction(); scanJob?.cancel(); walletEpoch++
        _state.update { it.copy(rows = emptyList(), txs = emptyList(), lastSyncedAt = null,
            spendable = null, selectedCoins = null, send = SendPhase.Editing) }
    }

    /** Logs in to [c] and says what is there, or why not (a tick or a cross first). */
    suspend fun testRpc(c: RpcConn): String = withContext(Dispatchers.Default) {
        runCatching { NodeRpcBackend.test(c, platform.transports) }.fold({ "✓ $it" }, { "✗ " + (it.message ?: "no answer") })
    }

    /** The certificate an https node shows (TLS handshake only, nothing sent), for the user to compare. */
    suspend fun probeRpcCertificate(c: RpcConn): Result<String> = withContext(Dispatchers.Default) {
        runCatching { NodeRpcBackend.probeCertificate(c, platform.transports) }
    }

    /**
     * Where the wallet reads the chain and sends: the user's node by RPC when it is on (the
     * account's key gets a watch-only wallet there), else the Electrum server. Kilojoin and
     * JoinBlaket keep the Electrum server: they ask about other people's coins and need merkle proofs.
     */
    private fun chainEp(s: UiState): NodeEndpoint {
        val key = s.zpub ?: return s.endpoint
        if (!useRpc()) return s.endpoint
        val type = s.keyType ?: runCatching { Bip32.parseExtendedPubKey(key).scriptType }.getOrDefault(ScriptType.P2WPKH)
        return NodeEndpoint("node", 0, isCustom = true, rpc = RpcNode(rpcConns(), key, type))
    }
    private fun chainPin(s: UiState): String? = if (useRpc() && s.zpub != null) null else s.pinned

    /**
     * What is at an Electrum server [host]:[port] (Android 1.6.6): its software and height, checked to
     * follow BLAKE2b (164-byte headers), or why it failed. A certificate pinned before for it still counts.
     */
    suspend fun testElectrum(host: String, port: Int): Result<String> = withContext(Dispatchers.Default) {
        runCatching {
            val ep = NodeEndpoint(host, port, true)
            val c = com.kilombino.kilowallet.core.chain.ElectrumClient(ep, prefs.get(pinKey(ep)), platform.transports)
            try {
                c.connect()
                val h = c.blockHeight()
                if (c.tipHeaderHex().length != 328) throw IllegalStateException("not on BLAKE2b")
                "${c.serverVersion ?: "Electrum"} · block $h · BLAKE2b ✓"
            } finally { runCatching { c.close() } }
        }
    }

    /** "Your node" as an Electrum server: RPC reading off, the server saved, rescanned. */
    fun useElectrumNode(host: String, port: Int): Boolean = applyElectrumNode(host, port)

    private fun applyElectrumNode(host: String, port: Int?): Boolean {
        if (nodeChangeBlocked()) return false
        prefs.put(K_RPC_ON, null)
        applyServer(host, port)
        return true
    }

    /** "Your node" by RPC: [c] first (others kept after it), reading by RPC on. */
    fun useRpcNode(c: RpcConn): Boolean {
        if (nodeChangeBlocked()) return false
        val next = try {
            (listOf(c) + rpcConns().filter { it.url != c.url }).also {
                platform.secretPut(K_RPC, RpcConn.listToJson(it))
            }
        } catch (_: Exception) { return false }
        rpcCache = next
        applyUseRpc(true)
        return true
    }

    /** Back to the default server: RPC reading off (its connections kept), no Electrum server of one's own. */
    fun removeOwnNode(): Boolean = applyElectrumNode("", null)

    fun setServer(host: String, port: Int?) {
        if (!nodeChangeBlocked()) applyServer(host, port)
    }

    private fun applyServer(host: String, port: Int?) {
        cancelAction(); scanJob?.cancel(); walletEpoch++
        val e = if (host.isBlank() || port == null) NodeEndpoint.DEFAULT
                else NodeEndpoint(host.trim(), port, !(host.trim() == NodeEndpoint.DEFAULT.host && port == NodeEndpoint.DEFAULT.port))
        prefs.put(K_HOST, if (e.isCustom) e.host else null)
        prefs.put(K_PORT, if (e.isCustom) e.port.toString() else null)
        _state.update { it.copy(endpoint = e, pinned = prefs.get(pinKey(e)), rows = emptyList(), txs = emptyList(), lastSyncedAt = null, spendable = null, selectedCoins = null, send = SendPhase.Editing) }
        if (_state.value.zpub != null) scan()
    }

    // ------------------------------------------------------------------ receive

    /** The account new addresses come from: the Taproot one when the hot wallet hands out bc1p. */
    private fun receivingKey(s: UiState): String = requireNotNull(if (receivesTaproot(s)) s.activeTaproot else s.zpub)
    private fun changeScript(s: UiState, index: Int) = SendPlanner.changeScript(receivingKey(s), index, if (receivesTaproot(s)) ScriptType.P2TR else s.keyType)
    private fun receivesTaproot(s: UiState = _state.value) = s.kind == WalletKind.HOT && s.receiveTaproot && s.taprootXpub != null

    /** Rows of the receiving account (the BIP-86 one when Taproot is on, else the wallet's own). */
    private fun receiveRows(s: UiState = _state.value) = s.rows.filter { (it.type == ScriptType.P2TR) == receivesTaproot(s) }

    /** The receiving account's key, read as its type. */
    private fun receiveAccount(s: UiState = _state.value): Bip32.ExtendedPubKey? = if (receivesTaproot(s))
        Bip32.parseExtendedPubKey(s.taprootXpub!!).withType(ScriptType.P2TR)
        else s.zpub?.let { z -> Bip32.parseExtendedPubKey(z).let { p -> s.keyType?.let { p.withType(it) } ?: p } }

    /** One address per Receive visit, stable across recomposition and reserved before display. */
    fun receiveAddress(): Pair<String, String>? = reserveReceive(fresh = false)

    internal fun reserveRobloReceive(request: com.kilombino.kilowallet.core.roblo.RobloWallet.Request.Address,
                                     walletId: String?): Pair<String, String>? {
        if (walletId == null || walletId != state.value.walletId ||
            com.kilombino.kilowallet.core.roblo.RobloWallet.request.value !== request) return null
        return reserveReceive(fresh = true)
    }

    private fun reserveReceive(fresh: Boolean): Pair<String, String>? {
        val s = _state.value
        val zpub = (if (receivesTaproot(s)) s.taprootXpub else s.zpub) ?: return null
        return runCatching {
            addresses.observe(zpub, receiveRows(s))
            val cached = receiveSession?.takeIf { !fresh && it.first == zpub }
            val progress = addresses.read(zpub)
            val reuseLatest = !fresh && cached == null && progress.receive - progress.usedReceive >= AddressBook.GAP
            val index = cached?.second ?: if (reuseLatest) progress.receive - 1 else progress.receive
            val parsed = receiveAccount(s) ?: return null
            val pub = Bip32.derivePath(parsed, 0, index).pubkey()
            val address = Address.encode(pub, parsed.scriptType)
            require(Address.scriptPubKey(pub, parsed.scriptType).toList() !in (pools.reservedScripts() + joinBlaket.heldChangeScripts())) { "Address progress changed. Refresh and try again." }
            if (cached == null) {
                if (reuseLatest) say("Showing your latest unused address. 20 unused addresses are already reserved; refresh after a payment to create another.")
                else addresses.reserve(zpub, 0, index)
                if (!fresh) receiveSession = zpub to index
            }
            address to "m/${Scanner.purposeFor(parsed.scriptType)}'/0'/0'/0/$index"
        }.onFailure { say(it.message ?: "Could not reserve a receive address.") }.getOrNull()
    }

    // ------------------------------------------------------------------ send

    private fun openSend() {
        val s = _state.value
        s.zpub?.let { z -> pending(z)?.let { p -> _state.update { it.copy(send = p) }; return } }
        val epoch = actionEpoch
        s.zpub?.let(::loadFrozen)
        _state.update { it.copy(send = SendPhase.Editing, spendable = null, selectedCoins = null) }
        scope.launch {
            val rate = scanner.suggestedFeeRate(chainEp(s), chainPin(s))
            if (isCurrent(epoch, s)) _state.update { it.copy(suggestedRate = rate) }
        }
        scope.launch {
            runCatching { scanner.gatherUtxos(s.rows.filter { it.isUsed }, chainEp(s), chainPin(s)) }
                .onSuccess { u -> if (isCurrent(epoch, s)) _state.update { it.copy(spendable = u) } }
                .onFailure { if (isCurrent(epoch, s)) say("Could not load coins: ${it.message}") }
        }
    }

    fun maxSendable(rate: Double): Long = runCatching { SendPlanner.maxSendable(rate, allowedCoins(state.value, state.value.spendable ?: emptyList())) }.getOrDefault(0)

    /** Choose coins and the fee and show the review; nothing secret is touched yet. */
    fun prepareSend(to: String, amountSats: Long, rate: Double, sendAll: Boolean) {
        val s = _state.value
        val zpub = s.zpub ?: return
        if (s.send !is SendPhase.Editing || s.kind == null || (s.kind == WalletKind.WATCH && s.scriptType == ScriptType.P2PKH) || pending(zpub) != null) return
        cancelAction()
        val epoch = actionEpoch
        _state.update { it.copy(send = SendPhase.Preparing) }
        sendJob = scope.launch {
            runCatching {
                val utxos = allowedCoins(s, s.spendable ?: scanner.gatherUtxos(s.rows.filter { it.isUsed }, chainEp(s), chainPin(s))).map { if (s.kind == WalletKind.WATCH) it.copy(type = s.scriptType) else it }
                addresses.observe(receivingKey(s), receiveRows(s))
                val changeIndex = addresses.next(receivingKey(s), 1)
                val draft = withContext(cryptoDispatcher) {
                    SendPlanner.plan(to, amountSats, rate, utxos, changeScript(s, changeIndex), sendAll, useAllInputs = s.selectedCoins != null)
                }
                scanner.verifyCoins(zpub, draft.inputs, chainEp(s), chainPin(s), s.keyType, s.activeTaproot)
                if (draft.change > 0) addresses.checkAvailable(receivingKey(s), 1, changeIndex)
                draft to changeIndex.takeIf { draft.change > 0 }
            }.onSuccess { (d, index) -> if (isCurrent(epoch, s)) _state.update { it.copy(send = SendPhase.Review(d, SendPlanner.feeConcern(d), index)) } }
             .onFailure { e -> if (e is CancellationException) throw e; if (isCurrent(epoch, s)) _state.update { it.copy(send = SendPhase.Failed(e.message ?: "Could not prepare the send.")) } }
        }
    }

    // ------------------------------------------------------------------ watch-only: sign elsewhere (PSBT)

    /** The account key's child number (bytes 9–12 of the serialised key), for the origin a signer looks for. */
    private fun childNumber(key: String): Long {
        val raw = com.kilombino.kilowallet.core.crypto.Base58.decodeChecked(key.trim())
        return (9..12).fold(0L) { a, i -> (a shl 8) or (raw[i].toLong() and 0xff) }
    }

    /**
     * Hand the reviewed send to a signer as a PSBT (Android 1.1, watch-only): every input asks for the
     * unified sighash 0x21; the change output is marked as ours so the signer can tell it apart.
     */
    fun exportPsbt() {
        val s = _state.value
        val review = s.send as? SendPhase.Review ?: return
        val draft = review.draft
        val key = s.zpub ?: return
        if (s.kind != WalletKind.WATCH || pending(key) != null) return
        runCatching {
            val acct = Bip32.parseExtendedPubKey(key).let { p -> s.keyType?.let { p.withType(it) } ?: p }
            val type = acct.scriptType
            require(type != ScriptType.P2PKH) { "Signing elsewhere works for bc1q, nested SegWit (3…) and Taproot (bc1p) wallets." }
            val origin = com.kilombino.kilowallet.core.crypto.Psbt.Origin.guess(type, acct.depth, childNumber(key))
            val coins = draft.inputs.map { u ->
                com.kilombino.kilowallet.core.crypto.Psbt.Coin(u.txid, u.vout, u.value, type,
                    Bip32.derivePath(acct, u.chainIndex, u.index).pubkey(), origin?.child(u.chainIndex, u.index))
            }
            // Our change: the output paying one of this wallet's change addresses, found by deriving them.
            val firstChange = s.rows.filter { it.chainIndex == 1 }.maxOfOrNull { it.index }?.plus(1) ?: 0
            val change = draft.outputs.withIndex().mapNotNull { (n, o) ->
                (maxOf(0, firstChange - 5) until firstChange + 25).firstOrNull { i ->
                    Address.scriptPubKey(Bip32.derivePath(acct, 1, i).pubkey(), type).contentEquals(o.scriptPubKey)
                }?.let { i -> n to com.kilombino.kilowallet.core.crypto.Psbt.Change(Bip32.derivePath(acct, 1, i).pubkey(), type, origin?.child(1, i)) }
            }.toMap()
            SendPhase.Psbt(draft, com.kilombino.kilowallet.core.crypto.Psbt.create(coins, draft.outputs, change), coins, review.changeIndex)
        }.onSuccess { p -> _state.update { it.copy(send = p) } }
         .onFailure { e -> _state.update { it.copy(send = SendPhase.Failed(e.message ?: "Could not make the PSBT.")) } }
    }

    /**
     * What the signer returned (a PSBT as base64, hex or bytes): checked to be the very transaction
     * handed out, every signature verified against our own copy of the coins and required to be a
     * unified (0x21) one, then broadcast.
     */
    fun finishPsbt(returned: ByteArray) {
        val s = _state.value
        val p = s.send as? SendPhase.Psbt ?: return
        val zpub = s.zpub ?: return
        if (s.kind != WalletKind.WATCH || pending(zpub) != null) return
        cancelAction()
        val epoch = actionEpoch
        _state.update { it.copy(send = SendPhase.Signing) }
        sendJob = scope.launch {
            try {
                val tx = withContext(cryptoDispatcher) { com.kilombino.kilowallet.core.crypto.Psbt.finish(p.exported, returned, p.coins, p.draft.outputs) }
                if (!isCurrent(epoch, s)) return@launch
                require(allowedCoins(s, p.draft.inputs).size == p.draft.inputs.size) { "A reviewed coin is frozen. Edit the payment." }
                p.changeIndex?.let { reserveChange(s, it) }
                savePending(zpub, tx.rawHex)
                val id = scanner.broadcast(tx.rawHex, chainEp(s), chainPin(s))
                clearAcknowledgedPayment(zpub, tx.rawHex)
                if (isCurrent(epoch, s)) { _state.update { it.copy(send = SendPhase.Sent(id)) }; refresh() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (isCurrent(epoch, s)) _state.update { it.copy(send = pending(zpub) ?: SendPhase.Failed(e.message ?: "The signed PSBT could not be used.")) }
            }
        }
    }

    /** [finishPsbt] from text: base64, hex, or a single-part ur:crypto-psbt. */
    fun finishPsbtText(text: String) {
        runCatching {
            val t = text.trim()
            if (t.lowercase().startsWith("ur:")) com.kilombino.kilowallet.core.crypto.Ur.Decoder().also { d ->
                require(d.receive(t)) { "That is one part of an animated QR: scan it with the camera." }
            }.psbt() else com.kilombino.kilowallet.core.crypto.Psbt.decodeText(t)
        }.onSuccess { finishPsbt(it) }.onFailure { say(it.message ?: "That is not a PSBT.") }
    }

    /** Read the signer's animated QR with the camera, part by part, then [finishPsbt]. */
    fun scanSignedPsbt() {
        val decoder = com.kilombino.kilowallet.core.crypto.Ur.Decoder()
        var single: String? = null
        platform.scanQrParts(onPart = { text ->
            if (!text.lowercase().startsWith("ur:")) { single = text; true }
            else runCatching { decoder.receive(text) }.getOrDefault(false)
        }, onEnd = {
            val one = single
            when {
                one != null -> finishPsbtText(one)
                runCatching { decoder.psbt() }.isSuccess -> finishPsbt(decoder.psbt())
            }
        })
    }

    /** Unlock the words, sign with the unified sighash (0x21) and broadcast. */
    fun confirmSend() {
        val s = _state.value
        val review = s.send as? SendPhase.Review ?: return
        val draft = review.draft
        val zpub = s.zpub ?: return
        if (s.kind != WalletKind.HOT || pending(zpub) != null) return
        try {
            require(allowedCoins(s, draft.inputs).size == draft.inputs.size) { "A reviewed coin is frozen. Edit the payment." }
        } catch (e: Exception) {
            _state.update { it.copy(send = SendPhase.Failed(e.message ?: "Coin policy could not be checked.")) }
            return
        }
        cancelAction()
        val epoch = actionEpoch
        // Set busy BEFORE authentication: rapid taps cannot queue multiple unlocks or broadcasts.
        _state.update { it.copy(send = SendPhase.Signing) }
        platform.seeds.load(s.walletId ?: WalletCatalog.LEGACY_ID, "Sign and send ${com.kilombino.kilowallet.core.wallet.formatSats(draft.amount)} sats from ${s.walletName}") { secret, error ->
            if (!isCurrent(epoch, s)) return@load
            if (secret == null) {
                _state.update { it.copy(send = review) }
                say(error ?: "Not unlocked: nothing was sent.")
                return@load
            }
            sendJob = scope.launch {
                try {
                    // A storage change or corrupt policy must block signing, not unlock frozen coins.
                    val approved = allowedCoins(s, draft.inputs)
                    require(approved.size == draft.inputs.size) { "A reviewed coin is now frozen. Edit the payment." }
                    coroutineContext.ensureActive()
                    if (!isCurrent(epoch, s)) return@launch
                    val (words, pass) = decodeSecret(secret)
                    val signed = withContext(cryptoDispatcher) { Signer.sign(draft, words, pass, zpub, s.activeTaproot) }
                    coroutineContext.ensureActive()
                    if (!isCurrent(epoch, s)) return@launch
                    // Keep the exact signed transaction before the first send. A lost receipt
                    // must not invite a second, different payment.
                    review.changeIndex?.let { reserveChange(s, it) }
                    savePending(zpub, signed.rawHex)
                    val txid = scanner.broadcast(signed.rawHex, chainEp(s), chainPin(s))
                    clearAcknowledgedPayment(zpub, signed.rawHex)
                    if (isCurrent(epoch, s)) {
                        pools.leaveFor(draft.inputs.map { it.coinId() })
                        _state.update { it.copy(send = SendPhase.Sent(txid, replaced = draft.replaces != null, cancelled = draft.cancels)) }
                    }
                    refresh()
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) {
                    if (isCurrent(epoch, s)) _state.update { it.copy(send = pending(zpub) ?: SendPhase.Failed(e.message ?: "Could not sign the transaction.")) }
                }
            }
        }
    }

    /** Retry only the already signed transaction, preserving its transaction ID and outputs. */
    fun retryPendingSend() {
        val s = state.value
        if (s.send !is SendPhase.Pending) return
        val zpub = s.zpub ?: return
        val raw = prefs.get(pendingKey(zpub)) ?: return
        cancelAction()
        val epoch = actionEpoch
        _state.update { it.copy(send = SendPhase.Signing) }
        sendJob = scope.launch {
            try {
                check(TxParse.txid(TxParse.parse(raw)) == s.send.txid) { "Pending payment changed." }
                verifyPending(zpub, raw)
                val id = scanner.resolveBroadcast(raw, chainEp(s), chainPin(s))
                clearAcknowledgedPayment(zpub, raw)
                if (isCurrent(epoch, s)) _state.update { it.copy(send = SendPhase.Sent(id)) }
                refresh()
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) { if (isCurrent(epoch, s)) _state.update { it.copy(send = s.send) } }
        }
    }

    fun editSend() {
        if (state.value.send is SendPhase.Signing) return
        cancelAction()
        _state.update { it.copy(send = SendPhase.Editing) }
    }

    // ------------------------------------------------------------------ speed up / cancel (RBF)

    /** The next unused change address's script (one past the highest change address seen, none a pool's seat holds). */
    /** Open a pool for the payment typed in SEND (1 to 5 recipients). */
    fun payThroughPool(recipients: List<Pair<String, Long>>, rate: Double) {
        pools.startPayment(PoolPayRequest(recipients, rate))
        go(Screen.PoolPay)
    }

    /**
     * Draft a replacement of unconfirmed send [txid] (Android: `prepareBump` / `prepareCancel`):
     * the same coins, at [rate] or the least the network takes for a replacement; a speed-up keeps
     * the payment and takes the extra fee from the change, a cancellation sends everything back
     * to a fresh address of this wallet. The review and the signing are a normal send's.
     */
    fun prepareReplace(txid: String, cancel: Boolean, rate: Double) {
        val s = state.value
        val zpub = s.zpub ?: return
        if (s.kind != WalletKind.HOT || s.send !is SendPhase.Editing || pending(zpub) != null || poolActionBlocked()) return
        cancelAction()
        val epoch = actionEpoch
        _state.update { it.copy(send = SendPhase.Preparing) }
        sendJob = scope.launch {
            try {
                val (tx, coins) = scanner.replacementCoins(txid, s.rows, chainEp(s), chainPin(s))
                require(allowedCoins(s, coins).size == coins.size) { "A replacement input is frozen or reserved." }
                addresses.observe(receivingKey(s), receiveRows(s))
                val index = addresses.next(receivingKey(s), 1)
                val d = withContext(cryptoDispatcher) {
                    if (cancel) ReplacePlanner.cancel(txid, tx, coins, changeScript(s, index), rate)
                    else ReplacePlanner.bump(txid, tx, coins, { spk ->
                        Address.electrumScriptHash(spk) in s.rows.filter { it.chainIndex == 1 }.map { it.scriptHash }.toSet()
                    }, rate)
                }
                scanner.verifyCoins(zpub, d.inputs, chainEp(s), chainPin(s), s.keyType, s.activeTaproot)
                if (cancel) addresses.checkAvailable(receivingKey(s), 1, index)
                if (isCurrent(epoch, s)) _state.update { it.copy(send = SendPhase.Review(d, SendPlanner.feeConcern(d), index.takeIf { cancel })) }
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) { if (isCurrent(epoch, s)) _state.update { it.copy(send = SendPhase.Failed(e.message ?: "Could not prepare the replacement.")) } }
        }
    }

    // ------------------------------------------------------------------ speed up an incoming payment (CPFP)

    /**
     * Pull a stuck unconfirmed transaction that paid this wallet along (child pays for parent,
     * Android `prepareCpfp`): our outputs of it go back to a fresh address of ours with a fee big
     * enough that parent and child together pay [rate]. The review and the signing are a send's.
     */
    fun prepareCpfp(txid: String, rate: Double) {
        val s = _state.value
        val zpub = s.zpub ?: return
        if (s.kind != WalletKind.HOT || s.send !is SendPhase.Editing || pending(zpub) != null || poolActionBlocked()) return
        cancelAction()
        val epoch = actionEpoch
        _state.update { it.copy(send = SendPhase.Preparing) }
        sendJob = scope.launch {
            try {
                val (fee, vsize, ours) = scanner.cpfpParent(txid, s.rows, chainEp(s), chainPin(s))
                if (!isCurrent(epoch, s)) return@launch
                require(allowedCoins(s, ours).size == ours.size) { "A reviewed coin is frozen. Edit the payment." }
                val key = receivingKey(s)
                addresses.observe(key, receiveRows(s))
                val index = addresses.next(key, 1)
                addresses.checkAvailable(key, 1, index)
                val spk = changeScript(s, index)
                require(spk.toList() !in (pools.reservedScripts() + joinBlaket.heldChangeScripts())) { "Address progress changed. Refresh and try again." }
                val d = withContext(cryptoDispatcher) { com.kilombino.kilowallet.core.wallet.CpfpPlanner.plan(txid, fee, vsize, ours, spk, rate) }
                scanner.verifyCoins(zpub, d.inputs, chainEp(s), chainPin(s), s.keyType, s.activeTaproot)
                if (isCurrent(epoch, s)) _state.update { it.copy(send = SendPhase.Review(d, SendPlanner.feeConcern(d), index)) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isCurrent(epoch, s)) _state.update { it.copy(send = SendPhase.Failed(e.message ?: "Could not prepare the speed-up.")) } }
        }
    }

    // ------------------------------------------------------------------ dice (Android 1.2: SeedSigner's way)

    fun startDice() = go(Screen.Dice)

    /** The words for [rolls] (50 → 12 words, 99 → 24), shown to be written down like any new wallet's. */
    fun diceWords(rolls: String) {
        runCatching {
            val bits = if (rolls.length == 50) 128 else 256
            Bip39.fromEntropy(Bip39.entropyFromDiceRolls(rolls, bits))
        }.onSuccess { go(Screen.CreateShow(it)) }.onFailure { say(it.message ?: "Those rolls can't make a seed.") }
    }

    // ------------------------------------------------------------------ backup file (.kab, Android 0.20)

    /**
     * The settings that travel in the backup file, in the Android app's typed format and under its
     * key names, so a file restores the same way on either phone. Never a server: a file one did not
     * make must not point the wallet at someone else's (Android `AppBackup.isServerKey`).
     */
    // Device-wide ROBLO records cannot be attributed to a particular publisher wallet.
    private fun robloBackupBlocked(app: kotlinx.serialization.json.JsonObject? = null): Boolean =
        RobloBackupBoundary.blocks(app, platform::hasUnscopedRobloData)

    private fun settingsJson(): kotlinx.serialization.json.JsonObject {
        val s = _state.value
        fun typed(t: String, v: kotlinx.serialization.json.JsonPrimitive) = kotlinx.serialization.json.buildJsonObject { put("t", kotlinx.serialization.json.JsonPrimitive(t)); put("v", v) }
        return kotlinx.serialization.json.buildJsonObject {
            put("store", kotlinx.serialization.json.buildJsonObject {
                put("fiat", typed("s", kotlinx.serialization.json.JsonPrimitive(s.fiat)))
                put("refresh_open_s", typed("i", kotlinx.serialization.json.JsonPrimitive(s.refreshSeconds)))
                put("coinjoin_enabled", typed("b", kotlinx.serialization.json.JsonPrimitive(pools.state.value.enabled)))
                put("ios_gap_limit", typed("i", kotlinx.serialization.json.JsonPrimitive(s.gapLimit)))
                put("ios_street_mode", typed("b", kotlinx.serialization.json.JsonPrimitive(s.streetMode)))
            })
            // Lightning's birthday and channel backup, under Android's key (AppBackup "lightning").
            lightning.exportBackup()?.let { put("lightning", it) }
            // JoinBlaket: PoDLE commitments already shown to makers, so a restored wallet never reuses one (Android 1.6.0).
            s.zpub?.let { key -> walletJoinBlaketCommitments(prefs, key).export() }?.let {
                put("joinblaket_commitments", kotlinx.serialization.json.Json.parseToJsonElement(it))
            }
        }
    }

    private fun applySettings(app: kotlinx.serialization.json.JsonObject?) =
        restoreAppSections(app, ::applyStoreSettings) { runCatching { lightning.stageRestore(it) } }

    private fun applyStoreSettings(store: kotlinx.serialization.json.JsonObject) {
        fun v(k: String) = ((store[k] as? kotlinx.serialization.json.JsonObject)?.get("v") as? kotlinx.serialization.json.JsonPrimitive)
        v("fiat")?.content?.let { if (it == Fiat.OFF || Fiat.ALL.any { f -> f.code == it }) setFiat(it) }
        v("refresh_open_s")?.content?.toIntOrNull()?.let { if (it in listOf(0, 30, 60, 300)) setRefreshSeconds(it) }
        v("ios_gap_limit")?.content?.toIntOrNull()?.let { setGapLimit(it) }
        v("ios_street_mode")?.content?.toBooleanStrictOrNull()?.let { setStreetMode(it) }
        v("coinjoin_enabled")?.content?.toBooleanStrictOrNull()?.let { pools.setEnabled(it) }
    }

    /** Make the backup file (words, passphrase and settings, sealed with [password]) and ask where to save it. */
    fun exportBackup(password: String, requireArk: Boolean = false) {
        if (!engineAccess()) { say("Reopen Kilowallet with this wallet selected before backing it up."); return }
        if (robloBackupBlocked()) { say("Could not verify a complete wallet backup with this device’s ROBLO data. No file was written."); return }
        val backupState = state.value
        val epoch = walletEpoch
        if (password.length < com.kilombino.kilowallet.core.backup.Kab.MIN_PASSWORD) { say("Use a password of at least ${com.kilombino.kilowallet.core.backup.Kab.MIN_PASSWORD} characters."); return }
        loadCurrentWords(I18n.tr("Unlock to write the backup file")) load@{ secret, error ->
            if (secret == null) { say(error ?: "Not unlocked: no file was written."); return@load }
            scope.launch {
                val (words, pass) = decodeSecret(secret)
                // Ark's wallet goes in when it runs on the wallet's words or on words derived from them
                // (Android's fullSnapshot); an Ark of other words keeps its own backup.
                val arkFiles = try {
                    ark.backupFiles(words, pass, requireArk)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (epoch == walletEpoch && sameWallet(backupState)) say("Could not back up Ark. No backup file was written.")
                    return@launch
                }
                if (epoch != walletEpoch || !sameWallet(backupState)) return@launch
                val settings = try {
                    settingsJson()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (epoch == walletEpoch && sameWallet(backupState)) say("Could not read wallet backup data. No backup file was written.")
                    return@launch
                }
                val file = withContext(Dispatchers.Default) {
                    com.kilombino.kilowallet.core.backup.Kab.encode(
                        com.kilombino.kilowallet.core.backup.Kab.Snapshot(words, pass, nowMs(), backupState.txs.size, settings,
                            config = arkFiles?.first?.config, db = arkFiles?.first?.db, dbWal = arkFiles?.first?.dbWal,
                            arkDerived = arkFiles?.second == true), password)
                }
                val day = kotlin.time.Clock.System.now().toString().take(10).replace("-", "")
                if (epoch != walletEpoch || !sameWallet(backupState)) return@launch
                val id = engineId() ?: return@launch
                val records = KiloswapRecords.forWallet(platform.forEngineWallet(id), {}, swapStorageMutex) {}
                val safe = records.handOffBackupIfSettled {
                    if (epoch != walletEpoch || !sameWallet(backupState)) return@handOffBackupIfSettled
                    if (robloBackupBlocked()) {
                        say("Could not verify a complete wallet backup with this device’s ROBLO data. No file was written.")
                        return@handOffBackupIfSettled
                    }
                    platform.saveFile("kilowallet-$day.kab", file) { err ->
                        when (err) {
                            null -> { say("Backup file saved. Keep it and its password apart: together they open the wallet."); go(Screen.Settings) }
                            "cancelled" -> Unit
                            else -> say("Could not save the file: $err")
                        }
                    }
                }
                if (!safe && epoch == walletEpoch && sameWallet(backupState)) say("Could not verify that this wallet’s Kiloswaps are settled. No backup file was written. Keep this device.")
            }
        }
    }

    /** Pick a backup file to restore a wallet from. */
    fun pickBackupFile() {
        platform.openFile { bytes ->
            if (bytes == null) return@openFile
            if (!com.kilombino.kilowallet.core.backup.Kab.isBackup(bytes)) { say("That is not a Kilowallet backup file (.kab)."); return@openFile }
            go(Screen.RestoreFile(bytes))
        }
    }

    /** Open [bytes] with [password]: the words become the hot wallet, and the settings come back. */
    fun restoreBackup(bytes: ByteArray, password: String) {
        scope.launch {
            runCatching { withContext(Dispatchers.Default) { com.kilombino.kilowallet.core.backup.Kab.decode(bytes, password) } }
                .onSuccess { snap ->
                    if (!Bip39.isValid(snap.words)) { say("The words in this file are not a valid backup."); return@onSuccess }
                    val restoredKey = withContext(cryptoDispatcher) { Signer.accountZpub(snap.words, snap.passphrase) }
                    val id = WalletCatalog.idFor(restoredKey)
                    if ((snap.hasArk || snap.app?.get("lightning") != null) && !nativeEngineLease.permits(id)) {
                        say("Close and reopen the app without another active node before restoring this backup."); return@onSuccess
                    }
                    if (robloBackupBlocked(snap.app)) {
                        say("Cannot verify which wallet owns the ROBLO data. Existing wallets were kept.")
                        return@onSuccess
                    }
                    // Validate and persist the union for the restored account BEFORE changing any wallet/seed.
                    try {
                        mergeJoinBlaketBackup(prefs, restoredKey, snap.app?.get("joinblaket_commitments"))
                    } catch (e: Exception) {
                        say("Could not restore JoinBlaket history. Existing wallets were kept. " + (e.message ?: ""))
                        return@onSuccess
                    }
                    storeHot(snap.words, snap.passphrase) {
                        applySettings(snap.app)
                        if (snap.hasArk) ark.restoreFromBackup(snap)
                        else if (lightning.hasStagedChannels()) say("Wallet restored. The file has a channel backup: turning Lightning on hands it to the node, which asks each peer to close.")
                    }
                }
                .onFailure { e ->
                    say(if (e is com.kilombino.kilowallet.core.backup.Kab.WrongPassword) "Wrong password." else e.message ?: "Could not read the file.")
                }
        }
    }

    // ------------------------------------------------------------------ demo (CI screenshots only)

    /**
     * Screenshot run, real node: Lightning over Tor end to end. Waits for the watchtower to be added
     * (through Tor) and for a peer, then reaches Kilombino's node by its onion (after dropping the
     * clearnet link), and logs what LND says. Nothing moves money.
     */
    private suspend fun lightningOverTorCheck() {
        val ln = com.kilombino.kilowallet.core.ln.Lnd
        val k = com.kilombino.kilowallet.core.ln.Kilombino
        println("KW ln-live: node running, Tor in LND: ${lightning.torOn}, SOCKS ${com.kilombino.kilowallet.core.tor.Tor.port}")
        if (!lightning.torOn) return
        // GetInfo can answer while the full server is still starting. The demo's
        // checks require the tower RPC and peer startup to finish, not just GetInfo.
        // A clean activation-date recovery can outlast ten minutes over Tor.
        // Run 41792640577 finished recovery two minutes after that old deadline.
        // Keep actual tower/peer/backup success required, within the runner's
        // 2600-second readiness budget; this changes only the CI demo wait.
        withTimeoutOrNull(1_200_000) {
            while (runCatching { ln.towers() }.getOrDefault(emptyList()).isEmpty()) {
                println("KW ln-live: waiting for native server/tower; info: " +
                    runCatching { ln.info().toString() }.getOrElse { it.message ?: "unavailable" })
                runCatching { lightning.refresh() }
                delay(5_000)
            }
        }
        val towers = runCatching { ln.towers().toString() }.getOrElse { it.message ?: it.toString() }
        println("KW ln-live: towers $towers")
        // A transient onion circuit failure must remain a failure unless a later
        // bounded attempt really connects. Do not accept an IP peer as onion proof.
        var how = "ONION_NOT_VERIFIED"
        var peers = "{}"
        for (attempt in 1..3) {
            val existing = runCatching { ln.peerAddresses() }.getOrDefault(emptyMap())
            if (existing[k.NODE] == k.ONION) { peers = existing.toString(); how = "OK"; break }
            if (existing.containsKey(k.NODE)) runCatching { ln.disconnect(k.NODE) }
            delay(5_000)
            val result = withTimeoutOrNull(90_000) {
                val connected = runCatching { ln.connect(k.NODE, k.ONION) }
                val addresses = runCatching { ln.peerAddresses() }.getOrDefault(emptyMap())
                peers = addresses.toString()
                connected.isSuccess && addresses[k.NODE] == k.ONION
            } ?: false
            if (result) { how = "OK"; break }
            println("KW ln-live: onion attempt $attempt not verified; peers $peers")
            if (attempt < 3) delay(10_000)
        }
        println("KW ln-live: connect Kilombino by onion: $how; peers $peers")
        // RestoreChannelBackups by RPC (fixed in Lightning Fork 21.2: up to 21.1 it took every backup
        // for another chain's). The node's own backup has no channel, so this only shows the call goes through.
        val scb = runCatching { ln.channelBackup() }
        val restored = scb.mapCatching { ln.restoreChannelBackups(it); "OK" }.getOrElse { it.message ?: it.toString() }
        val scbSize = scb.getOrNull()?.size ?: 0
        println("KW ln-live: own channel backup $scbSize bytes; RestoreChannelBackups by RPC: $restored")
        runCatching { lightning.refresh() }
    }

    /**
     * Screenshot run, real Ark engine: the whole-wallet backup file end to end on iPhone. Ark's
     * files are taken with the engine stopped, sealed in a .kab, opened again, put back and the
     * engine started on them; the CI log says what came back.
     */
    private suspend fun arkBackupRoundTrip(words: List<String>) {
        val kab = com.kilombino.kilowallet.core.backup.Kab
        val r = runCatching {
            val (files, derived) = ark.backupFiles(words, "") ?: error("no Ark files to back up")
            val file = withContext(Dispatchers.Default) {
                kab.encode(com.kilombino.kilowallet.core.backup.Kab.Snapshot(words, "", nowMs(), 0, settingsJson(), config = files.config, db = files.db, dbWal = files.dbWal, arkDerived = derived), "demo password")
            }
            val back = withContext(Dispatchers.Default) { kab.decode(file, "demo password") }
            check(back.hasArk && back.db!!.contentEquals(files.db)) { "the Ark database did not come back" }
            ark.restoreFromBackup(back)
            delay(3_000)
            val v = withTimeoutOrNull(120_000) { ark.view.first { it == ArkModel.View.Ready || it is ArkModel.View.Failed } }
            "file ${file.size} bytes, db ${files.db.size} bytes, wal ${files.dbWal?.size ?: 0}, derived $derived; after restore: $v"
        }
        val how = r.getOrElse { "FAILED: " + (it.message ?: it.toString()) }
        println("KW ark-live: backup round trip: $how")
    }

    private fun installDemoIdentity(): String {
        // Official public BIP84 fixture, independently derived by CoreTest.bip84OfficialVector.
        val zpub = "zpub6rFR7y4Q2AijBEqTUquhVz398htDFrtymD9xYYfG1m4wAcvPhXNfE3EfH1r1ADqtfSdVCToUG868RvUUkgDKf31mGDtKsAYz2oz2AGutZYs"
        _state.update { it.copy(kind = WalletKind.HOT, zpub = zpub, walletId = WalletCatalog.LEGACY_ID,
            wallets = listOf(WalletInfo(WalletCatalog.LEGACY_ID, "Everyday", WalletKind.HOT, zpub)), screen = Screen.Home) }
        return zpub
    }

    private fun installDemoMovements(screen: String, zpub: String) {
        val txid = "ab".repeat(32)
        val note = TransactionNote("Mining payout", "October test payout")
        val notes = if (platform.demoScreen == "history") mapOf(txid to note) else transactionNotes.save(zpub, txid, note.label, note.note)
        _state.update { it.copy(
            rows = listOf(AddressRow(0, 0, "demo", "demo", "demo", confirmed = 250_000)),
            txs = listOf(TxConf(txid, 12, false, 250_000, height = 970_000),
                TxConf("cd".repeat(32), 0, true, -25_000)),
            height = 970_011, scan = ScanPhase.Done, lastSyncedAt = platform.nowMillis(),
            notes = notes, simple = screen == "simple", hideAmounts = screen == "private", amountUnit = if (screen == "units") AmountUnit.XBT else AmountUnit.SATS) }
        if (screen != "history") platform.markReady(screen) // History signals after its rows are laid out.
    }

    /** Throwaway state for the screenshot run in CI: the well-known "abandon … about" test wallet. */
    @OptIn(kotlin.time.ExperimentalTime::class)
    fun setUpDemo(screen: String) {
        val words = List(11) { "abandon" } + "about"
        when (screen) {
            "history" -> installDemoMovements(screen, installDemoIdentity())
            "welcome" -> platform.markReady(screen)
            "create" -> { go(Screen.CreateShow(Bip39.generate(12))); platform.markReady(screen) }
            // App marks this fixture ready only after the actual restore UI draws.
            "restore" -> go(Screen.Restore)
            "watch" -> { go(Screen.Watch); platform.markReady(screen) }
            else -> scope.launch {
                val zpub = installDemoIdentity()
                when (screen) {
                    "wallets" -> {
                        val savings = withContext(cryptoDispatcher) { Signer.accountZpub(words, "demo-savings") }
                        val watch = withContext(cryptoDispatcher) { Signer.accountZpub(words, "demo-watch") }
                        _state.update { it.copy(wallets = it.wallets + listOf(
                            WalletInfo(WalletCatalog.idFor(savings), "Savings", WalletKind.HOT, savings),
                            WalletInfo(WalletCatalog.idFor(watch), "Watch-only", WalletKind.WATCH, watch))) }
                        go(Screen.Wallets); platform.markReady(screen)
                    }
                    "simple", "private", "note", "export", "filters", "units" -> {
                        installDemoMovements(screen, zpub)
                    }
                    "home" -> scan()
                    "immature" -> scan()
                    "receive", "request" -> { go(Screen.Receive); platform.markReady(screen) }
                    "settings" -> { go(Screen.Settings); platform.markReady(screen) }
                    "lightning" -> { selectTab(Tab.LIGHTNING); platform.markReady(screen) }
                    "ln-bridge" -> {
                        // A made-up SHA-256 invoice of 1,000 sats and a price, only so the bridge's dialog shows.
                        lightning.chainTip = 979_937
                        lightning.demoBridge = com.kilombino.kilowallet.core.ln.Lnd.PayReq("02cd566293ad8c8fd55bf5c5be38df5fc0af2b445333b10cbbd8b8a7d4c7ed7fe3",
                            "a0".repeat(32), 1000, "coffee", 86400, 1_791_978_000L, blake2b = false) to
                            com.kilombino.kilowallet.core.ln.Bridge.Estimate(1000, 118_493, 0.008622, 0.0216, 0)
                        lightning.setDemo(demoLightning("ln-running"))
                        selectTab(Tab.LIGHTNING); platform.markReady(screen)
                    }
                    "ln-move" -> { selectTab(Tab.LIGHTNING); platform.markReady(screen) }
                    "ln-kiloswap" -> {
                        // Kiloswap's figures as it answers them, and a made-up swap under way (nothing is asked or paid).
                        lightning.chainTip = 979_937
                        val demoSwap = requireNotNull(kiloswap)
                        demoSwap.demoPair = com.kilombino.kilowallet.core.ln.Kiloswap.Pair("demo", 25_000, 4_000_000, 0.5, 623, 152)
                        demoSwap.setDemo(listOf(com.kilombino.kilowallet.core.ln.Kiloswap.Swap("demo-swap", 120_000, "11".repeat(32), "22".repeat(32),
                            "lnbc…", "02" + "33".repeat(32), "bc1p…", 980_081, 118_777, "0014" + "44".repeat(20), "bc1q…", 1_791_978_000L,
                            phase = com.kilombino.kilowallet.core.ln.Kiloswap.Phase.PAID, lockupTxid = "55".repeat(32),
                            note = "waiting for the lockup to confirm")))
                        lightning.setDemo(demoLightning("ln-running"))
                        selectTab(Tab.LIGHTNING); platform.markReady(screen)
                    }
                    "jam-lab" -> {
                        // A real JoinMarket wallet on the regtest JoinMarket lab (KW_LAB, Debug builds only): its export,
                        // read through the lab's Electrum (an onion, through Tor); the CI log says what the look found.
                        val l = platform.labConfig ?: return@launch
                        setServer(l["onion"] ?: return@launch, l["electrum"]?.toIntOrNull() ?: 50002)
                        com.kilombino.kilowallet.core.tor.Tor.startAndWait(240_000)
                        println("KW jam-lab: import " + (jam.import(l["jm"] ?: "") ?: "ok"))
                        openJam()
                        val st = withTimeoutOrNull(600_000) { jam.state.first { it.look != null || (it.error != null && !it.refreshing) } }
                        val look = st?.look
                        if (look == null) println("KW jam-lab: no look: ${st?.error}") else {
                            println("KW jam-lab: height ${look.height}, total ${look.total}, bonds ${look.bondsTotal}, rows ${look.rows.size}, coins ${look.coins.size} complete ${look.coinsComplete}")
                            for (j in 0..4) println("KW jam-lab: jar $j ${look.jarTotal(j)}")
                            look.bonds.forEach { println("KW jam-lab: bond ${it.bond.timenumber} ${it.value} ${it.status(kotlin.time.Clock.System.now().epochSeconds)} conf ${it.confirmationTime}") }
                            println("KW jam-lab: earned ${look.earnings.total} in ${look.earnings.count}: " + look.earnings.joins.joinToString(" ") { "${it.txid.take(12)}:${it.earned}:${it.jar}" })
                            println("KW jam-lab: movements ${look.movements.size}")
                        }
                        delay(3_000); platform.markReady(screen)
                    }
                    "jam", "jam-import" -> {
                        // A made-up JoinMarket wallet ("abandon … about"'s jars, the bond of Android's test, two rounds as a maker): nothing is read.
                        if (screen == "jam") {
                            val e = com.kilombino.kilowallet.core.jam.JoinMarket.parse(DEMO_JAM)
                            val s = com.kilombino.kilowallet.core.jam.JoinMarket.bondScripts(e).first()
                            fun row(jar: Int, ch: Int, i: Int, c: Long) = com.kilombino.kilowallet.core.jam.JamWallet.Row(jar, ch, i, "bc1q" + "x".repeat(38), "m/84'/0'/$jar'/$ch/$i", "aa$jar$ch$i", c, 0, 1)
                            val rows = listOf(row(0, 0, 0, 1_250_000), row(0, 1, 3, 48_310), row(1, 0, 2, 2_000_000), row(2, 0, 0, 500_000))
                            val coins = rows.map { com.kilombino.kilowallet.core.jam.JamWallet.Coin("ab".repeat(32), it.index, it.confirmed, it.address, it.path, it.jar, it.chainIndex, 120, false) }
                            val earn = com.kilombino.kilowallet.core.jam.JamWallet.Earnings(listOf(
                                com.kilombino.kilowallet.core.jam.JamWallet.MakerJoin("cd".repeat(32), 412, 0, 2_000_000, 6, 40, false),
                                com.kilombino.kilowallet.core.jam.JamWallet.MakerJoin("ef".repeat(32), 188, 1, 500_000, 4, 12, false)))
                            val moves = listOf(com.kilombino.kilowallet.core.jam.JamWallet.Movement("cd".repeat(32), 985_000, 40, mapOf(0 to 412L - 2_000_000, 1 to 2_000_000L)),
                                com.kilombino.kilowallet.core.jam.JamWallet.Movement("12".repeat(32), 984_000, 1040, mapOf(0 to 3_298_310L)))
                            val bond = com.kilombino.kilowallet.core.jam.JoinMarket.BondState(s, value = 5_000_000, txid = "34".repeat(32) + ":0", height = 980_000,
                                confirmationTime = 1_780_000_000L, everUsed = true)
                            jam.setDemo(com.kilombino.kilowallet.core.jam.JamWallet.Look(985_039, rows, moves, listOf(bond), coins, true, earn), e)
                        }
                        openJam()
                        delay(2_000); platform.markReady(screen)
                    }
                    "roblo-lab" -> {
                        // A whole trade on the Roblosats regtest lab (KW_LAB, Debug builds only): the node on
                        // regtest from the throwaway words, ROBLO open, then the lab's control drives each step.
                        launch {
                            runCatching {
                                val seed = withContext(Dispatchers.Default) { Bip39.toSeed(words, "") }
                                withContext(Dispatchers.Default) { lightning.enable(seed) }
                            }.onFailure { println("KW roblo-lab: node: ${it.message}") }
                            openRoblo()
                            delay(5_000)
                            runCatching { RobloLab(this@WalletModel, platform).run() }.onFailure { println("KW roblo-lab: ${it.message}") }
                        }
                    }
                    "roblo", "roblo-live" -> openRoblo() // the platform marks it ready once the client has loaded
                    "roblo-escrow", "roblo-escrow-hand", "roblo-pay", "roblo-address" -> {
                        // The page's wallet requests as the client makes them (made up: nothing is paid or handed out).
                        val u = "0f8fad5b-d9cb-469f-a165-70867728950e"
                        openRoblo()
                        if (screen == "roblo-address") scan()
                        delay(1_500)
                        com.kilombino.kilowallet.core.roblo.RobloWallet.offer(when (screen) {
                            "roblo-pay" -> com.kilombino.kilowallet.core.roblo.RobloWallet.Request.Pay(u, "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", 250_000, "kilobot/24", 3.0)
                            "roblo-address" -> com.kilombino.kilowallet.core.roblo.RobloWallet.Request.Address(u, "payout", "kilobot/24")
                            else -> com.kilombino.kilowallet.core.roblo.RobloWallet.Request.PayInvoice(u, "lnbc1200u1pdemoescrowinvoicexxxxxxxxxxxxxxxx", "kilobot/24")
                        })
                        delay(if (screen == "roblo-address") 30_000 else 3_000)
                        platform.markReady(screen)
                    }
                    "settings-notify" -> { prefs.put(BalanceWatch.KEY_ON, "1"); go(Screen.Settings); platform.markReady(screen) }
                    "ln-starting", "ln-running", "ln-failed" -> {
                        lightning.chainTip = 979_937
                        lightning.setDemo(demoLightning(screen))
                        selectTab(Tab.LIGHTNING); platform.markReady(screen)
                    }
                    "ln-live" -> {
                        // The real engine, a throwaway wallet ("abandon … about") and the password in
                        // memory: LND starts, makes its wallet and syncs against the chain's peers.
                        selectTab(Tab.LIGHTNING)
                        lightning.chainTip = 979_937
                        launch {
                            // A transient startup failure can precede the poller's recovery.
                            // Do not mark the native demo ready before its engine checks run.
                            // One deadline covers initial sync plus all tower/onion checks;
                            // missing results still fail the independent runtime verifier.
                            // Run42014957376 spent 28m44s reaching the full server after
                            // cold header sync and activation-date recovery. Keep a bounded
                            // 40-minute probe so the real onion/tower/SCB checks can finish.
                            // No real wallet birthday, trust rule or success gate changes.
                            val completed = withTimeoutOrNull(2_400_000) {
                                lightning.status.first { it is LightningModel.Status.Running }
                                lightningOverTorCheck()
                                true
                            } == true
                            println("KW ln-live: native qualification completed: $completed")
                            platform.markReady(screen)
                        }
                        runCatching {
                            val seed = withContext(Dispatchers.Default) { Bip39.toSeed(words, "") }
                            withContext(Dispatchers.Default) { lightning.enable(seed) }
                        }
                    }
                    "tor-live", "tor-log" -> {
                        // The real Tor (Arti in the app): it starts and bootstraps, and with "Connect to
                        // the server through Tor" the wallet's Electrum server is reached through it.
                        launch {
                            val p = com.kilombino.kilowallet.core.tor.Tor.startAndWait(240_000)
                            val torSays = com.kilombino.kilowallet.core.tor.Tor.lastLine
                            println("KW $screen: Tor SOCKS port $p (null: not up), last line: $torSays")
                            if (screen == "tor-live" && p != null) {
                                setElectrumThroughTor(true)
                                val end = withTimeoutOrNull(180_000) { _state.first { it.scan is ScanPhase.Done || it.scan is ScanPhase.Error }.scan }
                                val height = _state.value.height
                                println("KW tor-live: Electrum through Tor: $end (null: no answer in 3 min); height $height")
                                // Record the real TLS outcome, then choose Not now for
                                // this synthetic demo. Never approve or persist a new pin.
                                dismissCertificate()
                                // The pools' relay through Tor: its onion first (RelayRoute).
                                val pools = runCatching { withContext(Dispatchers.Default) { pools.countPoolsNow() } }
                                val route = (platform.sockets as? RelayRoute)?.last
                                val got = pools.getOrElse { "failed: " + (it.message ?: it.toString()) }
                                println("KW tor-live: pool list through Tor via $route: $got")
                            }
                            go(if (screen == "tor-log") Screen.TorLog else Screen.Settings)
                            delay(2_500); platform.markReady(screen)
                        }
                    }
                    "ark" -> { selectTab(Tab.ARK); platform.markReady(screen) }
                    "ark-ready" -> {
                        ark.setDemo(ArkModel.View.Ready, demoArk())
                        selectTab(Tab.ARK); platform.markReady(screen)
                    }
                    "ark-live" -> {
                        // The real engine and the real server, a throwaway Ark wallet made from the
                        // "abandon … about" words: it starts, creates its wallet and hands out an
                        // address. No funds move.
                        selectTab(Tab.ARK)
                        launch {
                            val ready = combine(ark.view, ark.message, ::arkDemoActivationReady).filterNotNull().first()
                            if (ready) {
                                arkBackupRoundTrip(words)
                                delay(4_000); platform.markReady(screen)
                            } else {
                                platform.markReady("failure-ark-activation")
                            }
                        }
                        ark.activate(words, "")
                    }
                    "locked" -> { _state.update { it.copy(locked = true) }; platform.markReady(screen) }
                    "replace" -> {
                        // A made-up pending send, only so the cancel screen has something to show.
                        go(Screen.Replace("4f".repeat(32), cancel = true)); platform.markReady(screen)
                    }
                    "send" -> { go(Screen.Send); platform.markReady(screen) }
                    "backup-check" -> { go(Screen.BackupCheck); platform.markReady(screen) }
                    "recipients" -> {
                        val list = recipientsStore.save(zpub, "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", "Mining account")
                        _state.update { it.copy(recipients = list) }
                        go(Screen.Settings); platform.markReady(screen)
                    }
                    "coins" -> {
                        val coins = listOf(SpendableUtxo("ab".repeat(32), 0, 250_000, 0, 0, 970000),
                            SpendableUtxo("cd".repeat(32), 1, 100_000, 0, 1, 970001))
                        val frozen = frozenStore.set(zpub, coins.last().coinId(), true)
                        _state.update { it.copy(screen = Screen.Send, spendable = coins, frozenCoins = frozen, selectedCoins = setOf(coins.first().coinId())) }
                        platform.markReady(screen)
                    }
                    "jb-send", "jb-plan", "jb-progress", "jb-sent", "jb-failed" -> {
                        // Made-up JoinBlaket figures (the market as start10's watcher publishes it, a plan, an outcome):
                        // nothing is connected, unlocked or signed.
                        val to = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq"
                        val market = com.kilombino.kilowallet.core.joinblaket.JoinBlaketMarket.parse(com.kilombino.kilowallet.core.joinblaket.JoinBlaketMarket.SAMPLE)
                        val plan = com.kilombino.kilowallet.core.joinblaket.TakerPlan(1_000_000, to,
                            listOf(com.kilombino.kilowallet.core.joinblaket.TakerPlan.PlanMaker(20, 27_738),
                                com.kilombino.kilowallet.core.joinblaket.TakerPlan.PlanMaker(300, 100)),
                            1, 2_400_000, 2.17, 879, 2_349)
                        val view = when (screen) {
                            "jb-plan" -> JoinBlaketModel.View(1_000_000, to, com.kilombino.kilowallet.core.joinblaket.TakerStep.Confirm(plan), plan)
                            "jb-progress" -> JoinBlaketModel.View(1_000_000, to, com.kilombino.kilowallet.core.joinblaket.TakerStep.WaitingForMakers(1, 2))
                            "jb-sent" -> JoinBlaketModel.View(1_000_000, to, com.kilombino.kilowallet.core.joinblaket.TakerStep.Broadcasting, result =
                                com.kilombino.kilowallet.core.joinblaket.TakerResult.Sent("6d".repeat(32), "", 2, 320, 879, 1_029, 1_399_701, viaMaker = true, seen = true))
                            "jb-failed" -> JoinBlaketModel.View(1_000_000, to, com.kilombino.kilowallet.core.joinblaket.TakerStep.CheckingBonds(2), result =
                                com.kilombino.kilowallet.core.joinblaket.TakerResult.Failed(com.kilombino.kilowallet.core.joinblaket.TakerText.fill(
                                    com.kilombino.kilowallet.core.joinblaket.TakerText.NO_PODLE_COIN, 5, 200_000L)))
                            else -> null
                        }
                        joinBlaket.setDemo(view, market)
                        if (screen == "jb-send") { demoSend = to to 1_000_000L; go(Screen.Send) } else go(Screen.JoinBlaket)
                        delay(1_500); platform.markReady(screen)
                    }
                    "jb-live" -> {
                        // The real Tor, the real JoinBlaket directory (by its onion, nick authentication), the
                        // orderbook as a watcher asks for it and the bonds valued on the wallet's server with SPV.
                        // No keys: nothing is unlocked, signed or sent.
                        launch {
                            val line = joinBlaket.liveCheck()
                            say(line); platform.markReady(screen)
                        }
                    }
                    "dice" -> { go(Screen.Dice); platform.markReady(screen) }
                    "psbt" -> {
                        // The same made-up coin as "review", from the demo wallet watched: the PSBT to sign elsewhere.
                        val coin = SpendableUtxo("4f".repeat(32), 0, 250_000, 0, 0, 970_000)
                        val draft = SendPlanner.plan("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", 120_000, 2.0,
                            listOf(coin), SendPlanner.changeScript(zpub, 0))
                        _state.update { it.copy(kind = WalletKind.WATCH, watchKey = zpub, screen = Screen.Send,
                            send = SendPhase.Review(draft, null)) }
                        exportPsbt(); platform.markReady(screen)
                    }
                    "backup" -> { go(Screen.Backup); platform.markReady(screen) }
                    "cpfp" -> {
                        // A made-up incoming payment, only so the speed-up screen has something to show.
                        go(Screen.Cpfp("6b".repeat(32))); platform.markReady(screen)
                    }
                    "receive-taproot", "settings-taproot" -> {
                        val tpub = withContext(Dispatchers.Default) { Signer.accountTpub(words, "") }
                        _state.update { it.copy(taprootXpub = tpub, receiveTaproot = true) }
                        go(if (screen == "receive-taproot") Screen.Receive else Screen.Settings); platform.markReady(screen)
                    }
                    "pool-intro" -> {
                        // Disabled onboarding has no pool roster or cryptographic round to prepare.
                        pools.setEnabled(false)
                        go(Screen.Pools); platform.markReady(screen)
                    }
                    "pools", "pool-round", "pool-history", "pool-v6" -> {
                        withContext(Dispatchers.Default) { pools.setUpDemo(screen, words) }
                        go(Screen.Pools); platform.markReady(screen)
                    }
                    "pool-create", "pool-create-v6" -> { withContext(Dispatchers.Default) { pools.setUpDemo(screen, words) }; go(Screen.PoolCreate); platform.markReady(screen) }
                    "pool-join" -> {
                        withContext(Dispatchers.Default) { pools.setUpDemo(screen, words) }
                        pools.state.value.open?.firstOrNull()?.let { go(Screen.PoolJoin(it.id)) }; platform.markReady(screen)
                    }
                    "pool-pay" -> { withContext(Dispatchers.Default) { pools.setUpDemo(screen, words) }; go(Screen.PoolPay); platform.markReady(screen) }
                    "review" -> {
                        // A made-up coin, only so the review screen has something to show.
                        val coin = SpendableUtxo("4f".repeat(32), 0, 250_000, 0, 0, 970_000)
                        val draft = SendPlanner.plan("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", 120_000, 2.0,
                            listOf(coin), SendPlanner.changeScript(zpub, 0))
                        _state.update { it.copy(screen = Screen.Send, send = SendPhase.Review(draft, SendPlanner.feeConcern(draft), 0)) }
                        platform.markReady(screen)
                    }
                }
            }
        }
    }
    init {
        // The cold simulator may spend its first frames measuring Welcome. Start this offline
        // case directly in History; only the laid-out rows may emit its capture marker.
        if (platform.demoScreen == "history") setUpDemo("history")
    }

}

/** Screenshot demos of the LIGHTNING tab: made-up figures, never a real node. */
/** Made-up Ark figures for the "ark-ready" screenshot. */
private fun demoArk(): ArkModel.Figures = ArkModel.Figures(
    balance = com.kilombino.kilowallet.core.ark.Ark.Balance(
        spendable = 184_250, pendingBoard = 40_000, pendingRound = 0, needsRefresh = 0, pendingExit = 0,
        onchainConfirmed = 12_500, onchainPending = 0, lightningPending = 0,
    ),
    expiry = 3_870,
    activity = listOf(
        com.kilombino.kilowallet.core.ark.Ark.Movement("demo-1", "pending", "move into Ark", 40_000, "2026-11-01T10:12:00", 2_000,
            onchainTxid = "6b".repeat(32), confirmations = 1),
        com.kilombino.kilowallet.core.ark.Ark.Movement("demo-2", "successful", "Lightning payment", -12_480, "2026-10-31T18:40:00", 4_120),
        com.kilombino.kilowallet.core.ark.Ark.Movement("demo-3", "successful", "Ark received", 25_000, "2026-10-30T09:05:00"),
        com.kilombino.kilowallet.core.ark.Ark.Movement("demo-4", "successful", "renewal", -1_056, "2026-10-28T21:00:00", 1_056),
    ),
)

private fun demoLightning(screen: String): LightningModel.Status = when (screen) {
    "ln-starting" -> LightningModel.Status.Starting("catching up with the chain", 812_450)
    "ln-failed" -> LightningModel.Status.Failed("The node stopped: unable to connect to any peer")
    else -> {
        val k = com.kilombino.kilowallet.core.ln.Kilombino.NODE
        LightningModel.Status.Running(
            com.kilombino.kilowallet.core.ln.Lnd.Info("02" + "7a".repeat(32), "Kilowallet-demo", 979_937, true, true, 1, 1, 0, 1_793_480_000L),
            com.kilombino.kilowallet.core.ln.Lnd.Balances(48_200, 0, 412_350, 0),
            listOf(com.kilombino.kilowallet.core.ln.Lnd.Channel(true, k, "4f".repeat(32) + ":0", 1_000_000, 412_350, 584_650, "Kilombino", 1L)),
            emptyList(), 979_937,
            invoices = listOf(com.kilombino.kilowallet.core.ln.Lnd.Invoice("coffee", 2_100, 2_100, 1_793_470_000L, 1_793_470_060L, 1)),
            payments = listOf(com.kilombino.kilowallet.core.ln.Lnd.Payment(15_000, 3, 1_793_475_000L, 2, "ab".repeat(32))),
        )
    }
}

/** Words and passphrase in one Keychain item: "word word …\npassphrase". */
internal fun encodeSecret(words: List<String>, passphrase: String) = words.joinToString(" ") + "\n" + passphrase
internal fun decodeSecret(s: String): Pair<List<String>, String> {
    val nl = s.indexOf('\n')
    val w = if (nl < 0) s else s.substring(0, nl)
    return w.split(' ').filter { it.isNotEmpty() } to (if (nl < 0) "" else s.substring(nl + 1))
}

/** A payment URI or bare address. Throws for incompatible/ambiguous requests. */
fun parsePaymentText(text: String) = com.kilombino.kilowallet.core.wallet.PaymentRequest.parse(text)
fun btcToSats(s: String) = com.kilombino.kilowallet.core.wallet.PaymentRequest.toSats(s)

internal fun restoreAppSections(
    app: kotlinx.serialization.json.JsonObject?,
    applyStore: (kotlinx.serialization.json.JsonObject) -> Unit,
    stageLightning: (kotlinx.serialization.json.JsonObject) -> Unit,
) {
    (app?.get("store") as? kotlinx.serialization.json.JsonObject)?.let(applyStore)
    (app?.get("lightning") as? kotlinx.serialization.json.JsonObject)?.let(stageLightning)
}
