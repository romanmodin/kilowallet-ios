package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Ec
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.ln.Kiloswap
import com.kilombino.kilowallet.core.ln.Lnd
import com.kilombino.kilowallet.core.platform.ioDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Kiloswap swaps on the iPhone (Android 1.7.0's KiloswapRunner): saved in the settings without
 * their secrets, the preimage and the claim key in the Keychain (this device only), followed while
 * the app is open, every step through [Kiloswap.step] with the wallet's Electrum server. A swap
 * left open is picked up again when the Lightning tab opens. iOS does not let the app run in the
 * background: a swap goes on the next time the app is opened, well before its timeout block.
 */
class KiloswapModel(
    private val platform: AppPlatform,
    private val ln: LightningModel,
    /** The wallet's own server: tip, confirmations of a script's transaction, broadcast. */
    private val wallet: Kiloswap.Wallet,
    /** A fresh receive address of the on-chain wallet (address, path), or null. */
    private val receive: suspend () -> Pair<String, String>?,
    private val owner: () -> Unit,
    private val storageMutex: kotlinx.coroutines.sync.Mutex,
) {
    private val prefs = platform.prefs
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var loop: Job? = null
    private val _swaps = MutableStateFlow<List<Kiloswap.Swap>>(emptyList())
    val swaps: StateFlow<List<Kiloswap.Swap>> = _swaps.asStateFlow()

    /** swap.kilombino.com over https through the platform's request (the same way as Kilombino's bridge). */
    val api: Kiloswap.Api = Kiloswap.Http { m, u, b ->
        val lp = platform.lightning ?: error("no network here")
        withContext(ioDispatcher) { owner(); lp.request(m, u, b, null) }
    }

    // ------------------------------------------------------------------ storage

    private fun secretName(id: String) = "kiloswap.$id"

    private val records = KiloswapRecords(
        { owner(); prefs.get(K_LIST) }, { owner(); prefs.put(K_LIST, it) },
        { owner(); platform.secretGet(secretName(it)) }, { id, secret -> owner(); platform.secretPut(secretName(id), secret) },
        { _swaps.value = it }, storageMutex,
    )
    fun close() = scope.cancel()
    private val _storageError = MutableStateFlow<String?>(null)
    val storageError = _storageError.asStateFlow()

    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun nowSeconds(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds() / 1000

    // ------------------------------------------------------------------ a new swap

    /** Screenshot mode: Kiloswap's limits and fees without asking it, and the panel open. */
    var demoPair: Kiloswap.Pair? = null

    /** Screenshot mode: swaps shown as if saved (nothing is followed or paid). */
    fun setDemo(list: List<Kiloswap.Swap>) { _swaps.value = list }

    suspend fun pair(): Kiloswap.Pair = demoPair ?: Kiloswap.pair(api)

    /**
     * Creates the swap and checks it (nothing paid yet): fresh secrets, a fresh address of the
     * on-chain wallet, the service's answer against what is rebuilt here. Saved before it is shown,
     * so the app can still claim once it has been paid.
     */
    suspend fun prepare(p: Kiloswap.Pair, amount: Long): Kiloswap.Swap {
        records.load()
        val (toAddress, _) = receive() ?: throw IllegalStateException("no on-chain address to pay to")
        val toScript = Address.decodeToScriptPubKey(toAddress)
        val (pre, key) = Kiloswap.newSecrets()
        val claimPub = Ec.publicKey(key)
        val hash = Hashes.sha256(pre)
        val c = Kiloswap.create(api, amount, hash, claimPub, p.hash)
        owner()
        val d = Lnd.decode(c.invoice)
        val tip = wallet.tip()
        Kiloswap.mismatch(c, amount, hash, claimPub, p, Kiloswap.Invoice(d.hash, d.sats, d.blake2b), tip)?.let {
            throw IllegalStateException("Not paid: $it.")
        }
        val w = Kiloswap.Swap(c.id, amount, pre.toHex(), key.toHex(), c.invoice, c.refundPublicKey, c.lockupAddress,
            c.timeoutBlockHeight, c.onchainAmount, toScript.toHex(), toAddress, nowSeconds(),
            claimFeeRate = Kiloswap.claimFeeRate(p, toScript.size))
        records.save(null, w)
        return w
    }

    /**
     * Pays [s]'s hold invoice from the app's own node, in the background: it stays held until the
     * claim reveals the preimage, so the call only returns then (or fails, and the money stays).
     */
    suspend fun pay(s: Kiloswap.Swap) {
        check(s.phase == Kiloswap.Phase.CREATED)
        records.save(s, s.copy(phase = Kiloswap.Phase.PAID, note = null))
        scope.launch {
            runCatching { owner(); Lnd.pay(s.invoice, ln.feeLimit(s.amount), 120) }.onFailure { e ->
                // A lost RPC response or wallet switch is not proof the HTLC failed. Keep tracking it.
                if (e is kotlinx.coroutines.CancellationException) throw e
                _storageError.value = "Payment outcome is unknown. Reopen Kiloswap to check the pending swap."
            }
        }
        follow()
    }

    // ------------------------------------------------------------------ following

    /** Follows the open swaps every 20 s while any is open (started by the Lightning tab and after paying). */
    fun follow() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            try {
                records.prune(nowSeconds())
                _storageError.value = null
                while (isActive && _swaps.value.any { it.open }) {
                    for (s in _swaps.value.filter { it.open }) {
                        owner()
                        val next = runCatching { Kiloswap.step(s, api, wallet) }.getOrElse { s.copy(note = it.message) }
                        if (next != s) records.save(s, next)
                    }
                    delay(20_000)
                }
            } catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
            catch (failure: Exception) { _storageError.value = failure.message ?: "Could not read Kiloswap records." }
        }
    }

    companion object {
        const val K_LIST = "kiloswap.swaps"
    }
}
