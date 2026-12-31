package com.kilombino.kilowallet.app

import androidx.compose.ui.graphics.ImageBitmap
import com.kilombino.kilowallet.core.chain.*
import com.kilombino.kilowallet.core.wallet.Signer
import com.kilombino.kilowallet.core.crypto.TxParse
import com.kilombino.kilowallet.core.crypto.Bip39
import com.kilombino.kilowallet.core.crypto.Bip32
import com.kilombino.kilowallet.core.crypto.Base58
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.wallet.Scanner
import com.kilombino.kilowallet.core.wallet.ScanEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WalletModelTest {
    @Test fun delayedDiscoveryCannotPublishIntoAnotherWalletOrAfterReturn() = checkModel { model, p ->
        p.values["kilojoin.enabled"] = "1"
        model.restore(words, "first"); advanceUntilIdle()
        val first = model.state.value.walletId!!
        model.addWallet(); model.restore(words, "second"); advanceUntilIdle()
        val second = model.state.value.walletId!!
        assertTrue(first != second)
        val pools = model.pools
        for (back in listOf(false, true)) {
            model.selectWallet(first); advanceUntilIdle()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            pools.refreshPoolsUsing { _ ->
                started.complete(Unit)
                withContext(NonCancellable) { release.await() }
                if (back) error("old discovery failed")
                emptyList()
            }
            runCurrent()
            assertTrue(started.isCompleted)
            model.selectWallet(second); advanceUntilIdle()
            if (back) { model.selectWallet(first); advanceUntilIdle() }
            val next = CompletableDeferred<Unit>()
            pools.refreshPoolsUsing { _ -> next.await(); emptyList() }
            runCurrent()
            assertTrue(pools.state.value.loading)
            release.complete(Unit); runCurrent()
            val during = pools.state.value
            next.complete(Unit); advanceUntilIdle()
            assertTrue(during.loading, "A stale reply cleared a newer discovery")
            assertNull(during.open)
            assertNull(during.relayError)
            assertFalse(pools.state.value.loading)
            assertTrue(pools.state.value.open?.isEmpty() == true)
        }
    }

    @Test fun disabledDiscoveryRejectsOutstandingAndNewRequests() = checkModel { model, p ->
        p.values["kilojoin.enabled"] = "1"
        model.restore(words, "routes"); advanceUntilIdle()
        val pools = model.pools
        var started = 0
        val delayed = CompletableDeferred<Unit>()
        pools.refreshPoolsUsing { _ -> started++; withContext(NonCancellable) { delayed.await() }; emptyList() }
        runCurrent()
        pools.setEnabled(false)
        delayed.complete(Unit); advanceUntilIdle()
        pools.refreshPoolsUsing { _ -> started++; emptyList() }
        advanceUntilIdle()
        assertEquals(1, started)
        assertFalse(pools.state.value.loading)
        assertNull(pools.state.value.open)
    }

    private val words = List(11) { "abandon" } + "about"
    private class FakePlatform : AppPlatform {
        val values = HashMap<String, String>()
        var now = 1_700_000_000_000L
        var exported: String? = null
        var exportCalls = 0
        var shareCompletion: ((String?) -> Unit)? = null
        override fun nowMillis() = now
        override fun shareCsv(fileName: String, contents: String, done: (String?) -> Unit) {
            assertEquals("kilowallet-history.csv", fileName)
            exported = contents; exportCalls++; shareCompletion = done
        }
        var loadCalls = 0
        var saveCalls = 0
        var saved: String? = null
        val secrets = HashMap<String, String>()
        var loadedId: String? = null
        val deletedIds = mutableListOf<String>()
        var saveError: String? = null
        var deferSeedCompletion = false
        var seedCompletion: (() -> Unit)? = null
        var filePickerCompletion: ((ByteArray?) -> Unit)? = null
        override fun openFile(done: (ByteArray?) -> Unit) { filePickerCompletion = done }
        var probeError = false
        var deleteError: String? = null
        var unlock: ((String?, String?) -> Unit)? = null
        var broadcastAttempts = 0
        var dropPending = false
        var rejectFlush = false
        var rejectPendingFlush = false
        var dropChange = false
        var dropCatalogWriteAt: Int? = null
        var catalogWrites = 0
        var failCatalogWriteAt: Int? = null
        var connections = 0
        val sent = mutableListOf<String>()
        var reply: ((JsonObject) -> JsonElement)? = null
        init { values["pin.${NodeEndpoint.DEFAULT.host}:${NodeEndpoint.DEFAULT.port}"] = "a".repeat(64) }
        override val seeds = object : SeedStore {
            override fun hasSeed(walletId: String): Boolean { check(!probeError) { "Keychain temporarily unavailable" }; return secrets.containsKey(walletId) }
            override fun save(walletId: String, secret: String, done: (String?) -> Unit) {
                saveCalls++
                if (saveError == null) { saved = secret; secrets[walletId] = secret }
                if (deferSeedCompletion) seedCompletion = { done(saveError) } else done(saveError)
            }
            override fun load(walletId: String, reason: String, done: (String?, String?) -> Unit) { loadCalls++; loadedId = walletId; unlock = done }
            override fun delete(walletId: String): String? { deletedIds += walletId; if (deleteError == null) { secrets.remove(walletId); saved = null }; return deleteError }
        }
        override val prefs = object : Prefs {
            override fun flush() {
                check(!rejectFlush && !(rejectPendingFlush && values.keys.any { it.startsWith("pending.") })) {
                    "Synthetic unavailable storage"
                }
            }
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String?) {
                if (dropChange && key.startsWith("addresses.v1.")) return
                if (dropPending && key.startsWith("pending.") && value != null) return
                if (key == WalletCatalog.KEY && ++catalogWrites == failCatalogWriteAt) error("Simulated metadata failure")
                if (key == WalletCatalog.KEY && catalogWrites == dropCatalogWriteAt) return
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        override val transports = TransportFactory { _, _, _, _ ->
            connections++
            val responder = reply ?: throw ElectrumException("Offline test")
            object : LineTransport {
                override val fingerprint = "a".repeat(64)
                val requests = ArrayDeque<JsonObject>()
                override fun writeLine(line: String) {
                    for (part in line.split('\n').filter { it.isNotBlank() }) {
                        val request = Json.parseToJsonElement(part).jsonObject
                        requests.addLast(request)
                        if (request["method"]!!.jsonPrimitive.content == "blockchain.transaction.broadcast") {
                            val raw = request["params"]!!.jsonArray[0].jsonPrimitive.content
                            broadcastAttempts++
                            check(values.values.contains(raw)) { "Transaction must be saved before broadcast" }
                            sent += raw
                        }
                    }
                }
                override fun readLine(): String {
                    val q = requests.removeFirst()
                    return buildJsonObject { put("id", q["id"]!!); put("result", responder(q)) }.toString()
                }
                override fun close() {}
            }
        }
        override val unlockName = "test authentication"
        override fun qrImage(text: String): ImageBitmap? = null
        override val canScanQr = false
        override fun scanQr(done: (String?) -> Unit) = done(null)
        override var demoScreen: String? = null
        override val appVersion = "test"
    }

    @Test fun openingArkDuringCreateDoesNotMisclassifyItsSavedWords() = runBlocking {
        val base = ArkExportTest.Host(null).apply { files.clear() }
        var saved: String? = null
        var creates = 0
        lateinit var model: ArkModel
        val during = CompletableDeferred<ArkModel.View>()
        val owner = object : com.kilombino.kilowallet.core.ark.ArkHost by base {
            override fun loadWords() = saved
            override fun insertWords(text: String): String? { check(saved == null); saved = text; return null }
            override fun http(method: String, url: String, body: String?, headers: Map<String,String>, timeoutMs: Int): Pair<Int,String> {
                check(method == "POST" && url.endsWith("/wallet/create"))
                creates++
                model.open() // UI enters after Keychain insertion but before the server answers.
                during.complete(model.view.value)
                return 504 to "{}"
            }
        }
        val platform = object : AppPlatform by FakePlatform() {
            override val ark = object : ArkPlatform {
                override val host = owner
                override val engine = object : com.kilombino.kilowallet.core.ark.ArkEngine {
                    override fun start(datadir: String, port: Int, mnemonic: String?, passphrase: String) = "synthetic"
                    override fun stop() {}
                }
            }
        }
        model = ArkModel(platform) { _, _ -> error("unexpected unlock") }
        model.activate(words, "")
        val atOpen = withTimeout(15000) { during.await() }
        withTimeout(15000) { model.message.filterNotNull().first() }
        assertEquals(ArkModel.View.Starting, atOpen)
        assertEquals(ArkModel.View.RecoveryNeeded, model.view.value)
        assertEquals(1, creates); assertNotNull(saved)
        Unit
    }

    @Test fun arkActivationKeepsExistingDatabaseWhenWordsUnavailable() = runBlocking {
        val saved = ArkExportTest.Host(null).apply { active = true }
        val p = object : AppPlatform by FakePlatform() {
            override val ark = object : ArkPlatform {
                override val host = saved
                override val engine = object : com.kilombino.kilowallet.core.ark.ArkEngine {
                    override fun start(datadir: String, port: Int, mnemonic: String?, passphrase: String): String = error("unexpected engine start")
                    override fun stop() = error("unexpected engine stop")
                }
            }
        }
        val model = ArkModel(p) { _, _ -> error("unexpected unlock") }
        model.open()
        assertEquals(ArkModel.View.RecoveryNeeded, model.view.value)
        model.activate(words, "")
        val result = withTimeout(15000) { model.message.filterNotNull().first() }
        assertEquals("Error: Existing Ark wallet data must be recovered before activation.", result)
        assertContentEquals(byteArrayOf(12), saved.files["db.sqlite"])
        Unit
    }

    @Test fun recoveryBackupRequiresTheSelectedWalletAndCompleteLocalFiles() = runBlocking {
        val owner = ArkExportTest.Host(words.joinToString(" ") + "\nExact pass")
        val platform = object : AppPlatform by FakePlatform() {
            override val ark = object : ArkPlatform {
                override val host = owner
                override val engine = object : com.kilombino.kilowallet.core.ark.ArkEngine {
                    override fun start(datadir: String, port: Int, mnemonic: String?, passphrase: String): String = error("unexpected start")
                    override fun stop() = error("unexpected stop")
                }
            }
        }
        val model = ArkModel(platform) { _, _ -> error("unexpected unlock") }
        model.open()
        assertEquals(ArkModel.View.RecoveryNeeded, model.view.value)
        assertNull(model.backupFiles(words, "wrong pass"))
        assertFailsWith<IllegalStateException> { model.backupFiles(words, "wrong pass", requireArk = true) }
        owner.files["db.sqlite-wal"] = byteArrayOf(97)
        val (files, derived) = assertNotNull(model.backupFiles(words, "Exact pass", requireArk = true))
        assertFalse(derived)
        assertContentEquals(byteArrayOf(12), files.db)
        assertContentEquals(byteArrayOf(97), files.dbWal)
        owner.unreadable = "db.sqlite-wal"
        assertFailsWith<IllegalStateException> { model.backupFiles(words, "Exact pass", requireArk = true) }
        com.kilombino.kilowallet.core.ark.Ark.host = ArkExportTest.Host(words.joinToString(" ") + "\nExact pass")
        assertFailsWith<IllegalStateException> { model.backupFiles(words, "Exact pass", requireArk = true) }
        Unit
    }

    @Test fun damagedChannelBackupKeepsPreviouslyStagedRecovery() = checkModel { _, platform ->
        val node = LightningModel(platform)
        node.stageRestore(buildJsonObject { put("birthday", 1700000000L); put("scb", "c3ludGhldGlj") })
        val prefsBefore = platform.values.toMap()
        val damaged = buildJsonObject { put("birthday", 1800000000L); put("scb", "%invalid%") }
        val file = com.kilombino.kilowallet.core.backup.Kab.encode(
            com.kilombino.kilowallet.core.backup.Kab.Snapshot(words, app = buildJsonObject { put("lightning", damaged) }), "synthetic-password")
        assertFailsWith<IllegalArgumentException> {
            com.kilombino.kilowallet.core.backup.Kab.decode(file, "synthetic-password")
        }
        assertFailsWith<IllegalArgumentException> { node.stageRestore(damaged) }
        assertEquals(prefsBefore, platform.values)
        assertEquals(0, platform.saveCalls)
    }

    @Test fun restoreLightningWhenBackupOmitsDisplaySettings() = checkModel { _, platform ->
        val ln = buildJsonObject { put("birthday", 1700000000L); put("scb", "c3ludGhldGlj") }
        restoreAppSections(buildJsonObject { put("lightning", ln) }, { fail("No display settings in backup") }, LightningModel(platform)::stageRestore)
        assertEquals("c3ludGhldGlj", platform.values["ln.restore_scb"])
        assertEquals("1700000000", platform.values["ln.birthday"])
        assertEquals(0, platform.saveCalls)
    }

    @Test fun poolDemoDoesNotStartLiveWalletRefresh() = checkModel { model, platform ->
        platform.demoScreen = "pool-intro"
        model.setUpDemo("receive")
        advanceUntilIdle()
        model.refresh()
        advanceUntilIdle()
        assertEquals(0, platform.connections)
        assertNull(model.state.value.certChanged)
        assertEquals(0, platform.loadCalls)
    }

    @Test fun simplePreviewRendersOfflineWithoutReadingSecrets() = checkModel { model, platform ->
        platform.demoScreen = "simple"
        model.setUpDemo("simple")
        advanceUntilIdle()
        model.refresh()
        advanceUntilIdle()
        assertTrue(model.state.value.simple)
        assertEquals(250_000L, model.state.value.total)
        assertTrue(model.state.value.scan is ScanPhase.Done)
        assertNull(model.state.value.certChanged)
        assertEquals(0, platform.connections)
        assertEquals(0, platform.loadCalls)
        assertEquals(0, platform.saveCalls)
    }

    private fun checkModel(block: suspend TestScope.(WalletModel, FakePlatform) -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val platform = FakePlatform()
        val model = WalletModel(platform, dispatcher, dispatcher)
        try { block(model, platform) }
        finally { model.close(); advanceUntilIdle(); Dispatchers.resetMain() }
    }

    private fun syntheticRestoreFile(pass: String): ByteArray {
        val kab = com.kilombino.kilowallet.core.backup.Kab
        val settings = buildJsonObject {
            put("store", buildJsonObject {
                put("ios_gap_limit", buildJsonObject { put("t", "i"); put("v", 41) })
            })
        }
        return kab.encode(com.kilombino.kilowallet.core.backup.Kab.Snapshot(words, pass, app = settings), "synthetic password")
    }

    @Test fun staleBackupPickerCannotReopenAfterLeavingOrLocking() = checkModel { model, p ->
        val file = syntheticRestoreFile("picker")
        model.pickBackupFile()
        val first = assertNotNull(p.filePickerCompletion)
        model.go(Screen.Home)
        first(file); advanceUntilIdle()
        assertIs<Screen.Home>(model.state.value.screen)
        model.go(Screen.Welcome)
        model.pickBackupFile()
        val second = assertNotNull(p.filePickerCompletion)
        model.lock(); model.unlock()
        second(file); advanceUntilIdle()
        assertIs<Screen.Welcome>(model.state.value.screen)
        assertEquals(0, p.saveCalls)
    }

    @Test fun backupRestoreDiscardsWrongFileAndSupersededSubmission() = checkModel { model, p ->
        val file = syntheticRestoreFile("new")
        model.go(Screen.RestoreFile(file))
        model.restoreBackup(file.copyOf(), "synthetic password")
        advanceUntilIdle()
        assertEquals(0, p.saveCalls)
        model.restoreBackup(file, "wrong password")
        model.restoreBackup(file, "synthetic password")
        advanceUntilIdle()
        assertEquals(1, p.saveCalls)
        assertEquals(Signer.accountZpub(words, "new"), model.state.value.zpub)
        assertEquals(41, model.state.value.gapLimit)
    }

    @Test fun backupRestoreDiscardsQueuedRequestAfterWalletSwitchAndReturn() = checkModel { model, p ->
        model.restore(words, "first"); advanceUntilIdle()
        val first = assertNotNull(model.state.value.walletId)
        model.addWallet(); model.restore(words, "second"); advanceUntilIdle()
        val second = assertNotNull(model.state.value.walletId)
        val file = syntheticRestoreFile("third")
        model.go(Screen.RestoreFile(file))
        model.restoreBackup(file, "synthetic password")
        model.selectWallet(first); model.selectWallet(second); advanceUntilIdle()
        assertEquals(second, model.state.value.walletId)
        assertEquals(2, p.saveCalls)
        assertEquals(2, model.state.value.wallets.size)
        assertEquals(20, model.state.value.gapLimit)
    }

    @Test fun lockingWhileKeychainCompletesKeepsPreviousWalletAndDoesNotApplyBackupSettings() = checkModel { model, p ->
        model.restore(words, "original"); advanceUntilIdle()
        val original = assertNotNull(model.state.value.walletId)
        val file = syntheticRestoreFile("late")
        model.go(Screen.RestoreFile(file))
        p.deferSeedCompletion = true
        model.restoreBackup(file, "synthetic password"); advanceUntilIdle()
        val finish = assertNotNull(p.seedCompletion)
        model.lock()
        finish(); advanceUntilIdle()
        // Keychain already accepted the new seed; finish the journal without activation.
        assertEquals(2, p.secrets.size)
        assertEquals(original, model.state.value.walletId)
        assertTrue(model.state.value.locked)
        assertEquals(20, model.state.value.gapLimit)
    }

    @Test fun encryptedReexportKeepsUnconsumedChannelRecoveryAfterRestart() = checkModel { _, platform ->
        val kab = com.kilombino.kilowallet.core.backup.Kab
        val owner = WalletCatalog.idFor(Signer.accountZpub(words, "first"))
        fun node(id: String) = LightningModel(object : AppPlatform by platform {
            override val prefs = EnginePrefs(platform.prefs, id)
        })
        val other = WalletCatalog.idFor(Signer.accountZpub(words, "second"))
        val scb = "AQIDBA=="
        for (withBirthday in listOf(false, true)) {
            val original = buildJsonObject {
                put("scb", scb); if (withBirthday) put("birthday", 1788220800L)
            }
            node(owner).stageRestore(original)
            val before = platform.values.toMap()
            val reopened = node(owner)
            val section = assertNotNull(reopened.exportBackup(), "Staged channel recovery missing from export")
            val encrypted = kab.encode(com.kilombino.kilowallet.core.backup.Kab.Snapshot(words, "first", app = buildJsonObject { put("lightning", section) }), "synthetic-password")
            val restored = kab.decode(encrypted, "synthetic-password")
            assertEquals(original, restored.app!!.getValue("lightning"))
            assertEquals(words, restored.words); assertEquals("first", restored.passphrase)
            assertTrue(reopened.hasStagedChannels()); assertNull(node(other).exportBackup())
            assertEquals(before, platform.values)
        }
    }

    @Test fun version04UpgradePreservesPublishedWalletCatalogKeysAndPolicies() = checkModel { model, p ->
        val one = Signer.accountZpub(words, "")
        val two = Signer.accountZpub(words, "second")
        val catalog = WalletCatalog(p.prefs)
        val first = catalog.candidate("Everyday", WalletKind.HOT, one)
        catalog.begin(first); catalog.finish()
        val second = catalog.candidate("Savings", WalletKind.HOT, two)
        catalog.begin(second); catalog.finish()
        p.secrets[first.id] = encodeSecret(words, "")
        p.secrets[second.id] = encodeSecret(words, "second")
        val coin = "ab".repeat(32) + ":0"
        FrozenCoins(p.prefs).set(two, coin, true)
        p.values["privacy.hideAmounts"] = "true"
        p.values["display.unit"] = "XBT"
        p.values["pending.$two"] = "0200000001" + "00".repeat(32) + "ffffffff00ffffffff01e803000000000000015100000000"
        val settings = p.values.toMap()
        val secrets = p.secrets.toMap()
        model.close(); advanceUntilIdle()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val upgraded = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            assertEquals(listOf(first, second), upgraded.state.value.wallets)
            assertEquals(second.id, upgraded.state.value.walletId)
            assertEquals(two, upgraded.state.value.zpub)
            assertTrue(upgraded.state.value.hideAmounts)
            assertEquals(AmountUnit.XBT, upgraded.state.value.amountUnit)
            assertEquals(setOf(coin), upgraded.state.value.frozenCoins)
            assertEquals(settings, p.values)
            assertEquals(secrets, p.secrets)
            assertEquals(0, p.loadCalls)
            assertEquals(0, p.saveCalls)
            assertTrue(p.deletedIds.isEmpty())
            upgraded.go(Screen.Send)
            assertIs<SendPhase.Pending>(upgraded.state.value.send)
            assertTrue(p.sent.isEmpty())
        } finally { upgraded.close(); advanceUntilIdle() }
    }

    @Test fun rpcSettingsCannotChangeDuringSigning() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        model.confirmSend()
        val before = p.values.toMap()
        model.setRpcConns(listOf(RpcConn.parse("http://test:synthetic@192.168.1.20:8332")))
        model.setUseRpc(true)
        assertEquals(before, p.values)
        assertTrue(model.rpcConns().isEmpty())
        assertFalse(model.useRpc())
        assertIs<SendPhase.Signing>(model.state.value.send)
        assertTrue(p.sent.isEmpty())
    }

    @Test fun rpcSettingsInvalidateReviewedCoinsWithoutChangingWalletIdentity() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        val identity = model.state.value.zpub
        val secrets = p.secrets.toMap()
        model.setRpcConns(listOf(RpcConn.parse("http://test:synthetic@192.168.1.20:8332")))
        assertIs<SendPhase.Editing>(model.state.value.send)
        assertNull(model.state.value.spendable)
        assertEquals(identity, model.state.value.zpub)
        assertEquals(secrets, p.secrets)
        assertEquals(0, p.loadCalls)
        assertTrue(p.sent.isEmpty())
    }

    @Test fun rapidConfirmOnlyPromptsOnceAndBackgroundInvalidatesUnlock() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        assertIs<SendPhase.Review>(model.state.value.send)
        model.confirmSend(); model.confirmSend()
        assertEquals(1, p.loadCalls)
        assertIs<SendPhase.Signing>(model.state.value.send)
        model.onBackground()
        p.unlock!!(encodeSecret(words, ""), null)
        advanceUntilIdle()
        assertEquals(0, p.connections)
        assertIs<Screen.Home>(model.state.value.screen)
        assertIs<SendPhase.Editing>(model.state.value.send)
    }
    @Test fun cancelledAuthenticationReturnsToReviewWithoutSending() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        model.confirmSend()
        p.unlock!!(null, "Cancelled")
        advanceUntilIdle()
        assertIs<SendPhase.Review>(model.state.value.send)
        assertEquals(0, p.connections)
    }
    @Test fun removalInvalidatesDelayedRecoveryWordCallback() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        model.revealWords()
        model.deleteWallet()
        p.unlock!!(encodeSecret(words, ""), null)
        advanceUntilIdle()
        assertIs<Screen.Welcome>(model.state.value.screen)
        assertNull(model.state.value.zpub)
    }
    @Test fun navigatingAwayInvalidatesRecoveryWordCallback() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        model.revealWords(); model.go(Screen.Home)
        p.unlock!!(encodeSecret(words, ""), null)
        assertIs<Screen.Home>(model.state.value.screen)
    }
    @Test fun storageFailureDoesNotCommitWalletMetadata() = checkModel { model, p ->
        p.saveError = "Keychain unavailable"
        model.restore(words, "TREZOR")
        model.restore(words, "different")
        advanceUntilIdle()
        assertEquals(1, p.saveCalls)
        assertNull(model.state.value.zpub)
        assertNull(p.values["wallet.zpub"])
        assertNull(p.saved)
    }
    @Test fun recoveryPreservesPassphraseAndRejectsInvalidBackup() = checkModel { model, p ->
        model.restore(List(12) { "abandon" }, "")
        advanceUntilIdle()
        assertEquals(0, p.saveCalls)
        model.restore(words, "TREZOR")
        advanceUntilIdle()
        assertEquals(words to "TREZOR", decodeSecret(p.saved!!))
        assertEquals(Signer.accountZpub(words, "TREZOR"), WalletCatalog(p.prefs).value.wallets.single().zpub)
    }
    @Test fun incompleteRecoveryConfirmationCannotStoreSeed() = checkModel { model, p ->
        model.wroteDown(words)
        assertFalse(model.confirmCreate(words, emptyMap()))
        advanceUntilIdle()
        assertEquals(0, p.saveCalls)
    }
    @Test fun failedDeletionKeepsWalletMetadata() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        val zpub = model.state.value.zpub
        p.deleteError = "Keychain locked"
        model.deleteWallet()
        assertEquals(zpub, model.state.value.zpub)
        assertNotNull(model.state.value.message)
    }
    @Test fun pendingIsolationAfterUpgradeAndWalletSwitch() = journalUpgrade("switch")
    @Test fun pendingChangedBeforeRetryAfterUpgrade() = journalUpgrade("before")
    @Test fun pendingChangedWhileRetryQueuedAfterUpgrade() = journalUpgrade("queued")
    @Test fun pendingCorruptAfterUpgradeKeepsDeletionGuard() = journalUpgrade("corrupt")
    @Test fun pendingLostReceiptThenSuccessfulRetryAfterSwitch() = journalUpgrade("ack")
    @Test fun pendingReplacementDuringAcknowledgementSurvives() = journalUpgrade("changedAck")
    @Test fun pendingRetryAfterSwitchRejectsUnavailableStorage() = journalUpgrade("flush")
    private fun journalUpgrade(mode: String) = checkModel { old, p ->
        mockLostReceipt(p)
        old.close(); advanceUntilIdle()
        val one = Signer.accountZpub(words, "")
        val two = Signer.accountZpub(words, "second")
        val c = WalletCatalog(p.prefs)
        val a = c.candidate("Everyday", WalletKind.HOT, one)
        c.begin(a); c.finish()
        val b = c.candidate("Savings", WalletKind.HOT, two)
        c.begin(b); c.finish()
        p.secrets[a.id] = encodeSecret(words, "")
        p.secrets[b.id] = encodeSecret(words, "second")
        val secrets = p.secrets.toMap()
        val coin = "ab".repeat(32) + ":0"
        FrozenCoins(p.prefs).set(two, coin, true)
        repeat(4) { AddressBook(p.prefs).reserve(one, 1, it) }
        repeat(8) { AddressBook(p.prefs).reserve(two, 1, it) }
        val raw = "0200000001" + "00".repeat(32) + "ffffffff00ffffffff01e803000000000000015100000000"
        val other = raw.replace("e80300","e90300")
        assertNotEquals(TxParse.txid(TxParse.parse(raw)), TxParse.txid(TxParse.parse(other)))
        p.values["pending."+one] = other
        p.values["pending."+two] = if (mode=="corrupt") "malformed" else raw
        val d = StandardTestDispatcher(testScheduler)
        val w = WalletModel(p,d,d)
        try {
            advanceUntilIdle()
            w.go(Screen.Send)
            val shown = assertIs<SendPhase.Pending>(w.state.value.send)
            assertEquals(b.id, w.state.value.walletId)
            assertEquals(setOf(coin),w.state.value.frozenCoins)
            w.deleteWallet(); advanceUntilIdle()
            assertTrue(p.deletedIds.isEmpty())
            if (mode in listOf("ack","changedAck","flush")) {
                w.selectWallet(a.id); advanceUntilIdle()
                w.selectWallet(b.id); advanceUntilIdle(); w.go(Screen.Send)
                assertEquals(shown,w.state.value.send)
                if (mode=="flush") p.rejectFlush=true
                w.retryPendingSend(); advanceUntilIdle()
                assertEquals(if(mode=="flush") 0 else 1,p.broadcastAttempts)
                assertEquals(shown,w.state.value.send)
                assertEquals(raw,p.values["pending."+two])
                p.rejectFlush=false
                if(mode!="flush") {
                    val original=p.reply!!
                    p.reply={ q ->
                        val reply=original(q)
                        if(mode=="changedAck" && q["method"]!!.jsonPrimitive.content=="blockchain.transaction.broadcast") {
                            p.values["pending."+two]=other
                        }
                        reply
                    }
                    w.retryPendingSend(); advanceUntilIdle()
                    assertEquals(listOf(raw,raw),p.sent)
                    assertEquals(if(mode=="changedAck") other else null,p.values["pending."+two])
                    if (mode=="changedAck") {
                        w.deleteWallet(); advanceUntilIdle()
                        assertTrue(p.deletedIds.isEmpty())
                        w.selectWallet(a.id); advanceUntilIdle()
                        w.selectWallet(b.id); advanceUntilIdle(); w.go(Screen.Send)
                        assertEquals(TxParse.txid(TxParse.parse(other)),assertIs<SendPhase.Pending>(w.state.value.send).txid)
                        assertEquals(2,p.broadcastAttempts)
                    }
                }
                assertEquals(setOf(coin), w.state.value.frozenCoins)
            } else if (mode=="switch") {
                w.selectWallet(a.id); advanceUntilIdle(); w.go(Screen.Send)
                assertEquals(a.id,w.state.value.walletId)
                assertTrue(w.state.value.frozenCoins.isEmpty())
                assertEquals(TxParse.txid(TxParse.parse(other)),assertIs<SendPhase.Pending>(w.state.value.send).txid)
                w.selectWallet(b.id); advanceUntilIdle(); w.go(Screen.Send)
                assertEquals(shown,w.state.value.send)
                assertEquals(setOf(coin),w.state.value.frozenCoins)
                w.retryPendingSend(); w.selectWallet(a.id); advanceUntilIdle()
                assertEquals(b.id,w.state.value.walletId)
                assertEquals(listOf(raw),p.sent)
                assertEquals(raw,p.values["pending."+two])
            } else {
                if (mode=="before") p.values["pending."+two] = other
                w.retryPendingSend()
                if (mode=="queued") p.values["pending."+two] = other
                advanceUntilIdle()
                assertEquals(0,p.broadcastAttempts)
                assertEquals(shown,w.state.value.send)
                assertEquals(if (mode=="corrupt") "malformed" else other,p.values["pending."+two])
            }
            assertEquals(other,p.values["pending."+one])
            assertEquals(4,AddressBook(p.prefs).next(one,1))
            assertEquals(8,AddressBook(p.prefs).next(two,1))
            assertEquals(secrets,p.secrets)
            assertEquals(0,p.loadCalls)
        } finally { w.close(); advanceUntilIdle() }
    }

    private fun mockLostReceipt(p: FakePlatform) {
        p.reply = { q -> when (q["method"]!!.jsonPrimitive.content) {
            "server.version" -> buildJsonArray { add("test"); add("1.4") }
            "blockchain.headers.subscribe" -> buildJsonObject { put("height", 976086); put("hex", "000000a0700c8b9690014507c6c277900d743ac3ed6d814f90772d060000000000000000670caeac2404c80798669b242623ea7310be8f47166168e9734baab9dec80446b2c2c66a2ad80019be9815dad0f4b1da0000000000000000b10cf8578500000000000000b2c2c66a7501000000000000000000000000000000000000d6e40e000000000000000000000000000000000000000000000000000000000000000000") }
            "blockchain.transaction.broadcast" -> {
                if (p.sent.size == 1) throw ElectrumException("lost receipt")
                JsonPrimitive(TxParse.txid(TxParse.parse(q["params"]!!.jsonArray[0].jsonPrimitive.content)))
            }
            "blockchain.transaction.get" -> throw ElectrumException("not found")
            "blockchain.scripthash.get_history" -> JsonArray(emptyList())
            else -> error("Unexpected mock request")
        } }
    }


    // Synthetic server and wallet only: exercise the actual Electrum response and catalog path.
    @Test fun watchRegistrationDisableReenableRejectsSameBytes() = watchRegistrationRace("disable")
    @Test fun watchRegistrationSameBytesReplacementRejectsOldReply() = watchRegistrationRace("remember")
    @Test fun watchRegistrationRemovedAndReimportedRejectsOldReply() = watchRegistrationRace("remove")

    private fun watchRegistrationRace(action: String) {
        val p = FakePlatform()
        val c = WalletCatalog(p.prefs)
        val zpub = Signer.accountZpub(words, "watch registration fixture")
        val w = c.candidate("Test watch", WalletKind.WATCH, zpub)
        c.addWatch(w)
        val row = com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture", "fixture", "ab".repeat(32), confirmed = 25)
        val rows = listOf(row)
        val key = "watch.list." + w.id
        p.values["pending.fixture"] = "pending"
        p.values["frozen.fixture"] = "frozen"
        p.values["engine.fixture.ark"] = "ark"
        p.values["engine.fixture.lnd"] = "lnd"
        BalanceWatch.setEnabled(p.prefs, true, w.id, rows, listOf(w.id))
        val original = assertNotNull(p.values[key])
        val before = p.values.filterKeys { it.startsWith("pending.") || it.startsWith("frozen.") || it.startsWith("engine.") }
        mockLostReceipt(p)
        val fallback = assertNotNull(p.reply)
        var calls = 0
        p.reply = { q ->
            if (q["method"]!!.jsonPrimitive.content == "blockchain.scripthash.listunspent") {
                calls++
                when (action) {
                    "disable" -> {
                        BalanceWatch.setEnabled(p.prefs, false, w.id, rows, listOf(w.id))
                        BalanceWatch.setEnabled(p.prefs, true, w.id, rows, listOf(w.id))
                    }
                    "remember" -> BalanceWatch.remember(p.prefs, w.id, rows)
                    "remove" -> {
                        BalanceWatch.removeWallet(p.prefs, w.id) { c.remove(w.id) }
                        val back = c.candidate("Test watch", WalletKind.WATCH, zpub)
                        assertEquals(w.id, back.id)
                        c.addWatch(back)
                        BalanceWatch.remember(p.prefs, back.id, rows)
                    }
                    else -> error("Unknown test case")
                }
                assertEquals(original, p.values[key])
                JsonArray(emptyList())
            } else fallback(q)
        }
        val tor = com.kilombino.kilowallet.core.tor.Tor.electrum
        com.kilombino.kilowallet.core.tor.Tor.electrum = false
        try {
            val notifications = mutableListOf<String>()
            BalanceWatch.check(p) { notifications += it }
            assertEquals(1, calls)
            assertTrue(notifications.isEmpty())
            assertEquals(original, p.values[key])
            assertEquals(before, p.values.filterKeys { it.startsWith("pending.") || it.startsWith("frozen.") || it.startsWith("engine.") })
            assertEquals(emptyList(), p.sent)
            assertEquals(0, p.broadcastAttempts)
            assertEquals(0, p.saveCalls)
            assertEquals(w.id, WalletCatalog(p.prefs).value.wallets.single().id)
            // Genuine subsequent empty response still sends one alert and updates exactly this registration.
            p.reply = { q ->
                if (q["method"]!!.jsonPrimitive.content == "blockchain.scripthash.listunspent") JsonArray(emptyList())
                else fallback(q)
            }
            BalanceWatch.check(p) { notifications += it }
            assertTrue(notifications.single().startsWith("Sent:"))
            assertEquals(row.scriptHash + ",0,0", p.values[key])
        } finally { com.kilombino.kilowallet.core.tor.Tor.electrum = tor }
    }

    // Draft regression: only the fake transport and a synthetic watch-only wallet are used.
    @Test fun watchRejectsMalformedSingleUnspentResult() = watchMalformedUnspent(1)
    @Test fun watchRejectsMalformedBatchUnspentResult() = watchMalformedUnspent(2)

    private fun watchMalformedUnspent(n: Int) {
        val invalid = listOf<JsonElement>(
            JsonNull,
            JsonPrimitive("not an array"),
            buildJsonObject { put("unexpected", true) },
            buildJsonArray { add(buildJsonObject {
                put("tx_hash", "11".repeat(32)); put("tx_pos", 0)
                put("value", "not-sats"); put("height", 1)
            }) },
            buildJsonArray { add(buildJsonObject {
                put("tx_hash", "11".repeat(32)); put("tx_pos", 0)
                put("value", if (n == 1) 25 else 40); put("height", "not-height")
            }) },
            buildJsonArray { add(buildJsonObject {
                put("tx_hash", "11".repeat(32)); put("tx_pos", 0)
                put("value", -1); put("height", 1)
            }) },
            buildJsonArray { add(buildJsonObject {
                put("tx_hash", "11".repeat(32)); put("tx_pos", -1)
                put("value", 7); put("height", 1)
            }) },
            buildJsonArray { add(buildJsonObject {
                put("tx_hash", "not-a-hash"); put("tx_pos", 0)
                put("value", 7); put("height", 1)
            }) },
            buildJsonArray { add(buildJsonObject {
                put("tx_hash", "11".repeat(32)); put("tx_pos", 0)
                put("value", 25)
            }) },
            buildJsonArray { add(buildJsonObject {
                put("tx_hash", "11".repeat(32)); put("tx_pos", 0)
                put("value", "7"); put("height", 1)
            }) },
            buildJsonArray {
                add(buildJsonObject {
                    put("tx_hash", "11".repeat(32)); put("tx_pos", 0)
                    put("value", Long.MAX_VALUE); put("height", 1)
                })
                add(buildJsonObject {
                    put("tx_hash", "22".repeat(32)); put("tx_pos", 0)
                    put("value", 1); put("height", 1)
                })
            }
        )
        for ((case, bad) in invalid.withIndex()) {
            val p = FakePlatform()
            val c = WalletCatalog(p.prefs)
            val zpub = Signer.accountZpub(words, "watch malformed fixture")
            val w = c.candidate("Synthetic watch", WalletKind.WATCH, zpub)
            c.addWatch(w)
            val rows = listOf(
                com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture-a", "fixture-a", "ab".repeat(32), confirmed = 25),
                com.kilombino.kilowallet.core.wallet.AddressRow(0, 1, "fixture-b", "fixture-b", "cd".repeat(32), confirmed = 40)
            ).take(n)
            val key = "watch.list." + w.id
            p.values["pending.fixture"] = "pending"
            p.values["frozen.fixture"] = "frozen"
            p.values["engine.fixture.ark"] = "ark"
            p.values["engine.fixture.lnd"] = "lnd"
            BalanceWatch.setEnabled(p.prefs, true, w.id, rows, listOf(w.id))
            val original = assertNotNull(p.values[key])
            val before = p.values.toMap()
            val secretBefore = p.secrets.toMap()
            mockLostReceipt(p)
            val fallback = assertNotNull(p.reply)
            var calls = 0
            var unexpected: String? = null
            var deliveredMalformed = false
            val tor = com.kilombino.kilowallet.core.tor.Tor.electrum
            com.kilombino.kilowallet.core.tor.Tor.electrum = false
            try {
                val notes = mutableListOf<String>()
                p.reply = { q ->
                    val method = q["method"]!!.jsonPrimitive.content
                    if (method == "blockchain.scripthash.listunspent") {
                        calls++
                        val sh = q["params"]!!.jsonArray[0].jsonPrimitive.content
                        if (sh == rows.last().scriptHash) { deliveredMalformed = true; bad }
                        else if (rows.any { it.scriptHash == sh }) JsonArray(emptyList())
                        else { unexpected = sh; error("Unexpected synthetic script") }
                    } else fallback(q)
                }
                // Both an explicit failure and a no-op refresh are acceptable; publishing a
                // partial/malformed wallet observation is not. Inspect actual persisted bytes.
                runCatching { BalanceWatch.check(p) { notes += it } }
                assertNull(unexpected)
                assertEquals(n, calls, "case $case must reach the bad result")
                assertTrue(deliveredMalformed, "case $case never delivered malformed response")
                assertEquals(original, p.values[key], "case $case changed the baseline")
                assertTrue(notes.isEmpty(), "case $case caused an alert: $notes")
                assertEquals(before, p.values)
                assertEquals(secretBefore, p.secrets)

                // An unchanged valid retry must be silent, including after a bad height.
                calls = 0
                p.reply = { q ->
                    if (q["method"]!!.jsonPrimitive.content == "blockchain.scripthash.listunspent") {
                        calls++
                        val sh = q["params"]!!.jsonArray[0].jsonPrimitive.content
                        val row = rows.single { it.scriptHash == sh }
                        buildJsonArray { add(buildJsonObject {
                            put("tx_hash", if (row == rows.first()) "11".repeat(32) else "22".repeat(32))
                            put("tx_pos", 0); put("value", row.confirmed); put("height", 1)
                        }) }
                    } else fallback(q)
                }
                BalanceWatch.check(p) { notes += it }
                assertEquals(n, calls)
                assertTrue(notes.isEmpty(), "valid unchanged retry must be silent")
                assertEquals(original, p.values[key])

                // An actual empty array is valid and must still generate a single alert.
                calls = 0
                p.reply = { q ->
                    if (q["method"]!!.jsonPrimitive.content == "blockchain.scripthash.listunspent") {
                        calls++; JsonArray(emptyList())
                    } else fallback(q)
                }
                BalanceWatch.check(p) { notes += it }
                assertEquals(n, calls)
                assertTrue(notes.single().startsWith("Sent:"))
                assertEquals(BalanceWatch.encode(rows.map {
                    BalanceWatch.Entry(it.scriptHash, 0, 0)
                }), p.values[key])
                assertEquals(before.filterKeys { it != key }, p.values.filterKeys { it != key })
                assertEquals(secretBefore, p.secrets)
                assertEquals(0, p.broadcastAttempts)
                assertEquals(0, p.saveCalls)
                assertTrue(p.deletedIds.isEmpty())
                assertEquals(w.id, WalletCatalog(p.prefs).value.wallets.single().id)
            } finally {
                com.kilombino.kilowallet.core.tor.Tor.electrum = tor
            }
        }
    }

    @Test fun watchStrictAcceptsMempoolAndConfirmation() {
        val p = FakePlatform()
        val c = WalletCatalog(p.prefs)
        val w = c.candidate("Synthetic watch", WalletKind.WATCH, Signer.accountZpub(words, "watch strict positive fixture"))
        c.addWatch(w)
        val rows = listOf(
            com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture-a", "fixture-a", "ab".repeat(32), confirmed = 0),
            com.kilombino.kilowallet.core.wallet.AddressRow(0, 1, "fixture-b", "fixture-b", "cd".repeat(32), confirmed = 0)
        )
        val key = "watch.list." + w.id
        BalanceWatch.setEnabled(p.prefs, true, w.id, rows, listOf(w.id))
        mockLostReceipt(p)
        val fallback = assertNotNull(p.reply)
        var confirmed = false
        val tor = com.kilombino.kilowallet.core.tor.Tor.electrum
        com.kilombino.kilowallet.core.tor.Tor.electrum = false
        try {
            p.reply = { q ->
                if (q["method"]!!.jsonPrimitive.content != "blockchain.scripthash.listunspent") fallback(q)
                else {
                    val sh = q["params"]!!.jsonArray[0].jsonPrimitive.content
                    val first = sh == rows[0].scriptHash
                    assertTrue(first || sh == rows[1].scriptHash)
                    buildJsonArray { add(buildJsonObject {
                        put("tx_hash", if (first) "11".repeat(32) else "22".repeat(32))
                        put("tx_pos", 0); put("value", if (first) 25 else 40)
                        put("height", if (confirmed) 1 else if (first) -1 else 0)
                    }) }
                }
            }
            val notes = mutableListOf<String>()
            BalanceWatch.check(p) { notes += it }
            assertTrue(notes.single().startsWith("New incoming payment in the mempool:"))
            assertEquals(BalanceWatch.encode(listOf(BalanceWatch.Entry(rows[0].scriptHash, 0, 25),
                BalanceWatch.Entry(rows[1].scriptHash, 0, 40))), p.values[key])
            BalanceWatch.check(p) { notes += it }
            assertEquals(1, notes.size)
            confirmed = true
            BalanceWatch.check(p) { notes += it }
            assertEquals(2, notes.size)
            assertTrue(notes.last().startsWith("Confirmed:"))
            assertEquals(BalanceWatch.encode(listOf(BalanceWatch.Entry(rows[0].scriptHash, 25, 0),
                BalanceWatch.Entry(rows[1].scriptHash, 40, 0))), p.values[key])
            assertEquals(0, p.broadcastAttempts)
            assertEquals(0, p.saveCalls)
            assertTrue(p.deletedIds.isEmpty())
        } finally { com.kilombino.kilowallet.core.tor.Tor.electrum = tor }
    }

    @Test fun watchMalformedWalletDoesNotBlockAnIndependentWallet() {
        val p = FakePlatform()
        val c = WalletCatalog(p.prefs)
        for (label in listOf("one", "two")) {
            c.addWatch(c.candidate("Synthetic " + label, WalletKind.WATCH,
                Signer.accountZpub(words, "watch strict isolation " + label)))
        }
        val ids = WalletCatalog(p.prefs).value.wallets.map { it.id }
        assertEquals(2, ids.size)
        val bad = com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture-a", "fixture-a", "ab".repeat(32), confirmed = 25)
        val good = com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture-b", "fixture-b", "cd".repeat(32), confirmed = 40)
        BalanceWatch.setEnabled(p.prefs, true, ids[0], listOf(bad), ids)
        BalanceWatch.remember(p.prefs, ids[1], listOf(good))
        val badKey = "watch.list." + ids[0]
        val goodKey = "watch.list." + ids[1]
        val badBefore = assertNotNull(p.values[badKey])
        val before = p.values.toMap()
        mockLostReceipt(p)
        val fallback = assertNotNull(p.reply)
        val scripts = mutableListOf<String>()
        val tor = com.kilombino.kilowallet.core.tor.Tor.electrum
        com.kilombino.kilowallet.core.tor.Tor.electrum = false
        try {
            p.reply = { q ->
                if (q["method"]!!.jsonPrimitive.content != "blockchain.scripthash.listunspent") fallback(q)
                else {
                    val sh = q["params"]!!.jsonArray[0].jsonPrimitive.content
                    scripts += sh
                    when (sh) {
                        bad.scriptHash -> JsonNull
                        good.scriptHash -> JsonArray(emptyList())
                        else -> error("Unexpected synthetic script")
                    }
                }
            }
            val notes = mutableListOf<String>()
            BalanceWatch.check(p) { notes += it }
            assertEquals(listOf(bad.scriptHash, good.scriptHash), scripts)
            assertEquals(badBefore, p.values[badKey])
            assertEquals(BalanceWatch.encode(listOf(BalanceWatch.Entry(good.scriptHash, 0, 0))), p.values[goodKey])
            assertTrue(notes.single().startsWith("Sent:"))
            assertEquals(before.filterKeys { it != goodKey }, p.values.filterKeys { it != goodKey })
            assertEquals(0, p.broadcastAttempts)
            assertEquals(0, p.saveCalls)
            assertTrue(p.deletedIds.isEmpty())
            assertEquals(ids, WalletCatalog(p.prefs).value.wallets.map { it.id })
        } finally { com.kilombino.kilowallet.core.tor.Tor.electrum = tor }
    }


    // Route and expiry qualification for the background watcher using the existing in-memory
    // app platform. No network access, real secret storage or actual payment.
    @Test fun watchHostSwitchBeforeQueryRejectsOldRoute() = watchInvalidatedObservation("host", true)
    @Test fun watchHostSwitchAfterQueryRejectsOldResult() = watchInvalidatedObservation("host", false)
    @Test fun watchRouteAbaRejectsOldResult() = watchInvalidatedObservation("aba", false)
    @Test fun watchPinSwitchRejectsOldResult() = watchInvalidatedObservation("pin", false)
    @Test fun watchTorOnBeforeQueryRejectsOldRoute() = watchInvalidatedObservation("tor", true)
    @Test fun watchRawRouteChangeRejectsOldResult() = watchInvalidatedObservation("raw", false)
    @Test fun watchExpiredBeforeQueryRejectsOldRoute() = watchInvalidatedObservation("expiry", true)
    @Test fun watchExpiredAfterQueryRejectsOldResult() = watchInvalidatedObservation("expiry", false)
    @Test fun watchExpiredBeforeEntryDoesNotConnect() = watchInvalidatedObservation("expiry", true, beforeEntry = true)

    private fun watchInvalidatedObservation(action: String, beforeQuery: Boolean, beforeEntry: Boolean = false) {
        val p = FakePlatform()
        val catalog = WalletCatalog(p.prefs)
        val w = catalog.candidate("Synthetic watch", WalletKind.WATCH,
            Signer.accountZpub(words, "watch route fixture"))
        catalog.addWatch(w)
        val row = com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture", "fixture",
            "ab".repeat(32), confirmed = 25)
        p.values["pending.fixture"] = "pending"
        p.values["frozen.fixture"] = "frozen"
        p.values["engine.fixture.ark"] = "ark"
        p.values["engine.fixture.lnd"] = "lnd"
        p.values["backup.fixture"] = "backup"
        p.secrets["fixture"] = "inert fixture"
        val originalTor = com.kilombino.kilowallet.core.tor.Tor.electrum
        val permit = BalanceWatchRefreshPermit()
        val pinKey = "pin.${NodeEndpoint.DEFAULT.host}:${NodeEndpoint.DEFAULT.port}"
        val routeKeys = setOf("server.host", "server.port", "tor.electrum", pinKey)
        BalanceWatch.changeRoute { com.kilombino.kilowallet.core.tor.Tor.electrum = false }
        BalanceWatch.setEnabled(p.prefs, true, w.id, listOf(row), listOf(w.id))
        val before = p.values.toMap()
        val originalSecret = p.secrets.toMap()
        val notifications = mutableListOf<String>()
        var queries = 0
        var invalidated = false
        fun changeHost() {
            p.prefs.put("server.host", "other.invalid")
            p.prefs.put("server.port", "12345")
        }
        fun invalidate() {
            if (invalidated) return
            invalidated = true
            when (action) {
                "host" -> BalanceWatch.changeRoute { changeHost() }
                "aba" -> {
                    BalanceWatch.changeRoute { changeHost() }
                    BalanceWatch.changeRoute {
                        p.prefs.put("server.host", null)
                        p.prefs.put("server.port", null)
                    }
                }
                "pin" -> BalanceWatch.changeRoute { p.prefs.put(pinKey, "b".repeat(64)) }
                "tor" -> BalanceWatch.changeRoute {
                    com.kilombino.kilowallet.core.tor.Tor.electrum = true
                    p.prefs.put("tor.electrum", "1")
                }
                "raw" -> changeHost()
                "expiry" -> permit.expire()
                else -> error("Unknown test case")
            }
        }
        mockLostReceipt(p)
        val fallback = assertNotNull(p.reply)
        p.reply = { q ->
            when (q["method"]!!.jsonPrimitive.content) {
                "blockchain.headers.subscribe" -> {
                    if (beforeQuery && !beforeEntry) invalidate()
                    fallback(q)
                }
                "blockchain.scripthash.listunspent" -> {
                    queries++
                    if (!beforeQuery) invalidate()
                    JsonArray(emptyList())
                }
                else -> fallback(q)
            }
        }
        try {
            if (beforeEntry) invalidate()
            BalanceWatch.check(p, permit) { notifications += it }
            assertTrue(invalidated)
            assertEquals(if (beforeQuery) 0 else 1, queries)
            assertEquals(if (beforeEntry) 0 else 1, p.connections)
            assertTrue(notifications.isEmpty())
            assertEquals(before.filterKeys { it !in routeKeys }, p.values.filterKeys { it !in routeKeys })
            assertEquals(originalSecret, p.secrets)
            assertEquals(0, p.broadcastAttempts)
            assertEquals(0, p.saveCalls)
            assertEquals(0, p.loadCalls)
            assertEquals(w.id, WalletCatalog(p.prefs).value.wallets.single().id)
            // Restore only the route, and use a fresh permit. A real unchanged observation is silent.
            BalanceWatch.changeRoute {
                routeKeys.forEach { p.prefs.put(it, before[it]) }
                com.kilombino.kilowallet.core.tor.Tor.electrum = false
            }
            queries = 0
            p.reply = { q ->
                if (q["method"]!!.jsonPrimitive.content == "blockchain.scripthash.listunspent") {
                    queries++
                    buildJsonArray { add(buildJsonObject {
                        put("tx_hash", "11".repeat(32)); put("tx_pos", 0); put("value", 25); put("height", 1)
                    }) }
                } else fallback(q)
            }
            BalanceWatch.check(p, BalanceWatchRefreshPermit()) { notifications += it }
            assertEquals(1, queries)
            assertTrue(notifications.isEmpty())
            assertEquals(before, p.values)
            assertEquals(originalSecret, p.secrets)
        } finally {
            BalanceWatch.changeRoute { com.kilombino.kilowallet.core.tor.Tor.electrum = originalTor }
        }
    }

    @Test fun watchSavedRegistrationRejectsPartialRow() = watchDamagedRegistration("partial")
    @Test fun watchSavedRegistrationRejectsInvalidScript() = watchDamagedRegistration("script")
    @Test fun watchSavedRegistrationRejectsDuplicateScript() = watchDamagedRegistration("duplicate")
    @Test fun watchSavedRegistrationRejectsCaseDuplicate() = watchDamagedRegistration("case")
    @Test fun watchSavedRegistrationRejectsNegativeConfirmed() = watchDamagedRegistration("negative")
    @Test fun watchSavedRegistrationRejectsNegativeTotal() = watchDamagedRegistration("negativeTotal")
    @Test fun watchSavedRegistrationRejectsOverflow() = watchDamagedRegistration("overflow")
    @Test fun watchSavedRegistrationRejectsAggregateOverflow() = watchDamagedRegistration("aggregate")
    @Test fun watchSavedRegistrationAllowsNegativeUnconfirmedDelta() = watchDamagedRegistration("validDelta")

    private fun watchDamagedRegistration(mode: String) {
        val p = FakePlatform()
        val c = WalletCatalog(p.prefs)
        val a = c.candidate("Synthetic A", WalletKind.WATCH, Signer.accountZpub(words, "saved baseline A"))
        c.addWatch(a)
        val b = c.candidate("Synthetic B", WalletKind.WATCH, Signer.accountZpub(words, "saved baseline B"))
        c.addWatch(b)
        val ids = listOf(a.id, b.id)
        val s = "ab".repeat(32)
        val t = "ef".repeat(32)
        val healthy = "cd".repeat(32)
        val row = com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture", "fixture", s, confirmed = 25)
        val rowB = com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture", "fixture", healthy, confirmed = 40)
        BalanceWatch.setEnabled(p.prefs, true, a.id, listOf(row), ids)
        BalanceWatch.remember(p.prefs, b.id, listOf(rowB))
        val aKey = "watch.list." + a.id
        val bKey = "watch.list." + b.id
        val raw = when (mode) {
            "partial" -> "$s,25,0;broken"
            "script" -> "$s,25,0;not-a-script,10,0"
            "duplicate" -> "$s,25,0;$s,25,0"
            "case" -> "$s,25,0;${s.uppercase()},25,0"
            "negative" -> "$s,-25,0"
            "negativeTotal" -> "$s,25,-26"
            "overflow" -> "$s,${Long.MAX_VALUE},1"
            "aggregate" -> "$s,${Long.MAX_VALUE},0;$t,1,0"
            "validDelta" -> "$s,25,-5"
            else -> error("Unknown mode")
        }
        p.values[aKey] = raw
        p.values["pending.fixture"] = "pending"
        p.values["frozen.fixture"] = "frozen"
        p.values["engine.fixture.ark"] = "ark"
        p.values["engine.fixture.lnd"] = "lnd"
        p.values["backup.fixture"] = "backup"
        p.secrets["fixture"] = "synthetic-secret"
        val before = p.values.toMap()
        val secrets = p.secrets.toMap()
        mockLostReceipt(p)
        val fallback = assertNotNull(p.reply)
        val queried = mutableListOf<String>()
        p.reply = { q ->
            if (q["method"]!!.jsonPrimitive.content != "blockchain.scripthash.listunspent") fallback(q)
            else {
                queried += q["params"]!!.jsonArray[0].jsonPrimitive.content
                JsonArray(emptyList())
            }
        }
        val tor = com.kilombino.kilowallet.core.tor.Tor.electrum
        com.kilombino.kilowallet.core.tor.Tor.electrum = false
        try {
            val notes = mutableListOf<String>()
            BalanceWatch.check(p) { notes += it }
            if (mode == "validDelta") {
                assertEquals(listOf(s, healthy), queried)
                assertEquals("$s,0,0", p.values[aKey])
                assertEquals(2, notes.size)
            } else {
                assertEquals(listOf(healthy), queried)
                assertEquals(raw, p.values[aKey])
                assertEquals(1, notes.size)
            }
            assertTrue(notes.all { it.startsWith("Sent:") })
            assertEquals("$healthy,0,0", p.values[bKey])
            assertEquals(before.filterKeys { it != aKey && it != bKey }, p.values.filterKeys { it != aKey && it != bKey })
            assertEquals(secrets, p.secrets)
            assertEquals(0, p.loadCalls)
            assertEquals(0, p.saveCalls)
            assertEquals(0, p.broadcastAttempts)
            assertTrue(p.deletedIds.isEmpty())
            assertEquals(ids, WalletCatalog(p.prefs).value.wallets.map { it.id })
            if (mode != "validDelta") {
                // A fresh foreground scan can safely replace the corrupt public-only cache.
                BalanceWatch.remember(p.prefs, a.id, listOf(row))
                queried.clear()
                notes.clear()
                BalanceWatch.check(p) { notes += it }
                assertEquals(listOf(s, healthy), queried)
                assertEquals("$s,0,0", p.values[aKey])
                assertTrue(notes.single().startsWith("Sent:"))
            }
        } finally { com.kilombino.kilowallet.core.tor.Tor.electrum = tor }
    }

    @Test fun watchDuplicateOutpointInOneReply() = watchOutpointObservation("single")
    @Test fun watchConflictingDuplicateOutpoint() = watchOutpointObservation("conflict")
    @Test fun watchCaseDuplicateOutpoint() = watchOutpointObservation("case")
    @Test fun watchDuplicateOutpointAcrossAddresses() = watchOutpointObservation("across")
    @Test fun watchDuplicateOutpointAcrossChunks() = watchOutpointObservation("acrossChunks")
    @Test fun watchInvalidNegativeHeight() = watchOutpointObservation("height")
    @Test fun watchAllowsDistinctOutputsOfSameTransaction() = watchOutpointObservation("distinct")

    private fun watchOutpointObservation(mode: String) {
        val p = FakePlatform()
        val c = WalletCatalog(p.prefs)
        val a = c.candidate("Synthetic A", WalletKind.WATCH, Signer.accountZpub(words, "outpoint A"))
        c.addWatch(a)
        val b = c.candidate("Synthetic B", WalletKind.WATCH, Signer.accountZpub(words, "outpoint B"))
        c.addWatch(b)
        val ids = listOf(a.id, b.id)
        val n = when (mode) { "acrossChunks" -> 51; "across", "distinct" -> 2; else -> 1 }
        val rows = (0 until n).map { i ->
            com.kilombino.kilowallet.core.wallet.AddressRow(0, i, "fixture", "fixture",
                i.toString(16).padStart(64, '0'), confirmed = if (i == 0 || i == n - 1) 10 else 0)
        }
        val healthy = "cd".repeat(32)
        val rowB = com.kilombino.kilowallet.core.wallet.AddressRow(0, 0, "fixture", "fixture", healthy, confirmed = 40)
        BalanceWatch.setEnabled(p.prefs, true, a.id, rows, ids)
        BalanceWatch.remember(p.prefs, b.id, listOf(rowB))
        val aKey = "watch.list." + a.id
        val bKey = "watch.list." + b.id
        val original = assertNotNull(p.values[aKey])
        p.values["pending.fixture"] = "pending"
        p.values["frozen.fixture"] = "frozen"
        p.values["engine.fixture.ark"] = "ark"
        p.values["engine.fixture.lnd"] = "lnd"
        p.values["backup.fixture"] = "backup"
        p.secrets["fixture"] = "synthetic-secret"
        val before = p.values.toMap()
        val secrets = p.secrets.toMap()
        mockLostReceipt(p)
        val fallback = assertNotNull(p.reply)
        val tx = "ab".repeat(32)
        fun coin(hash: String, pos: Int, amount: Long, height: Int = 1) = buildJsonObject {
            put("tx_hash", hash); put("tx_pos", pos); put("value", amount); put("height", height)
        }
        val queried = mutableListOf<String>()
        val tor = com.kilombino.kilowallet.core.tor.Tor.electrum
        com.kilombino.kilowallet.core.tor.Tor.electrum = false
        try {
            val notes = mutableListOf<String>()
            p.reply = { q ->
                if (q["method"]!!.jsonPrimitive.content != "blockchain.scripthash.listunspent") fallback(q)
                else {
                    val sh = q["params"]!!.jsonArray[0].jsonPrimitive.content
                    queried += sh
                    when {
                        sh == healthy -> JsonArray(emptyList())
                        mode == "single" -> buildJsonArray { add(coin(tx, 0, 25)); add(coin(tx, 0, 25)) }
                        mode == "conflict" -> buildJsonArray { add(coin(tx, 0, 25)); add(coin(tx, 0, 26, 0)) }
                        mode == "case" -> buildJsonArray { add(coin(tx, 0, 25)); add(coin(tx.uppercase(), 0, 25)) }
                        mode == "height" -> buildJsonArray { add(coin(tx, 0, 25, -2)) }
                        sh == rows.first().scriptHash -> buildJsonArray { add(coin(tx, 0, 10)) }
                        sh == rows.last().scriptHash -> buildJsonArray { add(coin(tx, if (mode == "distinct") 1 else 0, 25)) }
                        rows.any { it.scriptHash == sh } -> JsonArray(emptyList())
                        else -> error("Unexpected synthetic script")
                    }
                }
            }
            BalanceWatch.check(p) { notes += it }
            assertEquals(rows.map { it.scriptHash } + listOf(healthy), queried)
            if (mode == "distinct") {
                assertEquals(BalanceWatch.encode(rows.mapIndexed { index, row ->
                    BalanceWatch.Entry(row.scriptHash, if (index == rows.lastIndex) 25 else row.confirmed, 0)
                }), p.values[aKey])
                assertEquals(2, notes.size)
                assertTrue(notes.first().startsWith("Received:"))
                assertTrue(notes.last().startsWith("Sent:"))
            } else {
                assertEquals(original, p.values[aKey], "Invalid outpoint observation changed saved balance")
                assertTrue(notes.single().startsWith("Sent:"))
            }
            assertEquals("$healthy,0,0", p.values[bKey])
            assertEquals(before.filterKeys { it != aKey && it != bKey }, p.values.filterKeys { it != aKey && it != bKey })
            assertEquals(secrets, p.secrets)
            assertEquals(0, p.loadCalls)
            assertEquals(0, p.saveCalls)
            assertEquals(0, p.broadcastAttempts)
            assertTrue(p.deletedIds.isEmpty())
            assertEquals(ids, WalletCatalog(p.prefs).value.wallets.map { it.id })
            if (mode != "distinct") {
                // Distinct vouts from one txid are valid and must not be falsely rejected.
                notes.clear()
                queried.clear()
                p.reply = { q ->
                    if (q["method"]!!.jsonPrimitive.content != "blockchain.scripthash.listunspent") fallback(q)
                    else {
                        val sh = q["params"]!!.jsonArray[0].jsonPrimitive.content
                        queried += sh
                        val ix = rows.indexOfFirst { it.scriptHash == sh }
                        if (ix < 0 || rows[ix].confirmed == 0L) JsonArray(emptyList())
                        else buildJsonArray { add(coin(tx, ix, rows[ix].confirmed)) }
                    }
                }
                BalanceWatch.check(p) { notes += it }
                assertEquals(rows.map { it.scriptHash } + listOf(healthy), queried)
                assertEquals(original, p.values[aKey])
                assertTrue(notes.isEmpty())
            }
        } finally { com.kilombino.kilowallet.core.tor.Tor.electrum = tor }
    }

    @Test fun watchRegistrationLegacyReadDoesNotMigrateCatalog() {
        val p = FakePlatform()
        val key = Signer.accountZpub(words, "legacy watch fixture")
        p.values["wallet.kind"] = "HOT"
        p.values["wallet.zpub"] = key
        p.values[BalanceWatch.KEY_ON] = "1"
        val watchKey = "watch.list.wallet-0"
        p.values[watchKey] = "ab".repeat(32) + ",25,0"
        p.values["address.fixture"] = "42"
        mockLostReceipt(p)
        val fallback = assertNotNull(p.reply)
        p.reply = { q -> if (q["method"]!!.jsonPrimitive.content == "blockchain.scripthash.listunspent") JsonArray(emptyList()) else fallback(q) }
        val tor = com.kilombino.kilowallet.core.tor.Tor.electrum
        com.kilombino.kilowallet.core.tor.Tor.electrum = false
        try {
            val notifications = mutableListOf<String>()
            BalanceWatch.check(p) { notifications += it }
            assertTrue(notifications.single().startsWith("Sent:"))
            assertNull(p.values[WalletCatalog.KEY])
            assertEquals("42", p.values["address.fixture"])
            assertEquals(key, p.values["wallet.zpub"])
            assertEquals(0, p.saveCalls)
            assertTrue(p.deletedIds.isEmpty())
            assertEquals(0, p.broadcastAttempts)
            assertEquals("wallet-0", WalletCatalog(p.prefs).value.wallets.single().id)
            assertNotNull(p.values[WalletCatalog.KEY])
        } finally { com.kilombino.kilowallet.core.tor.Tor.electrum = tor }
    }

    @Test fun journalFlushFailurePreventsBroadcastAndRetry() = checkJournalFailure(false)
    @Test fun journalDroppedWritePreventsBroadcastAndRetry() = checkJournalFailure(true)
    @Test fun journalDroppedChangePreventsBroadcast() = checkJournalFailure(false, true)
    @Test fun changeFlushFailureLeavesNoPaymentToRetry() = checkJournalFailure(false, failChangeFlush = true)
    private fun checkJournalFailure(drop: Boolean, change: Boolean = false, failChangeFlush: Boolean = false) = checkModel { model, p ->
        mockLostReceipt(p)
        model.setUpDemo("review"); advanceUntilIdle()
        p.dropPending = drop
        p.dropChange = change
        p.rejectFlush = failChangeFlush
        p.rejectPendingFlush = !drop && !change && !failChangeFlush
        model.confirmSend()
        p.unlock!!(encodeSecret(words, ""), null)
        advanceUntilIdle()

        val before = p.broadcastAttempts
        model.retryPendingSend()
        advanceUntilIdle()
        assertEquals(0, before)
        assertEquals(0, p.broadcastAttempts)
        if (change || failChangeFlush) {
            assertNull(p.values["pending." + model.state.value.zpub!!])
            p.rejectFlush = false
            model.retryPendingSend()
            advanceUntilIdle()
            assertEquals(0, p.broadcastAttempts)
            assertTrue(p.sent.isEmpty())
            return@checkModel
        }
        assertEquals(1, AddressBook(p.prefs).next(model.state.value.zpub!!, 1))
        if (!drop) {
            val original = assertNotNull(p.values["pending." + model.state.value.zpub!!])
            p.rejectPendingFlush = false
            model.retryPendingSend()
            advanceUntilIdle()
            assertEquals(listOf(original), p.sent)
        }
    }

    @Test fun lostBroadcastReceiptRestoresAndResendsOnlyTheOriginalTransaction() = checkModel { model, p ->
        mockLostReceipt(p)
        model.setUpDemo("review"); advanceUntilIdle()
        // Persist the demo public identity to exercise process restart; never real seed material.
        p.values["wallet.kind"] = "HOT"
        p.values["wallet.zpub"] = model.state.value.zpub!!
        model.confirmSend()
        p.unlock!!(encodeSecret(words, ""), null)
        advanceUntilIdle()
        assertIs<SendPhase.Pending>(model.state.value.send)
        assertEquals(1, p.sent.size)
        val beforeRpcChange = p.values.toMap()
        model.setRpcConns(listOf(RpcConn.parse("http://test:synthetic@192.168.1.20:8332")))
        model.setUseRpc(true)
        assertEquals(beforeRpcChange, p.values)
        assertTrue(model.rpcConns().isEmpty())
        assertIs<SendPhase.Pending>(model.state.value.send)
        val original = p.sent.single()
        val identity = model.state.value.zpub!!
        assertEquals(1, AddressBook(p.prefs).next(identity, 1))
        model.close(); advanceUntilIdle()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            restarted.go(Screen.Send)
            assertIs<SendPhase.Pending>(restarted.state.value.send)
            restarted.retryPendingSend(); restarted.retryPendingSend()
            advanceUntilIdle()
            assertEquals(listOf(original, original), p.sent)
            assertEquals(1, AddressBook(p.prefs).next(identity, 1))
            assertEquals(TxParse.txid(TxParse.parse(original)), (restarted.state.value.send as SendPhase.Sent).txid)
            assertTrue(p.values.keys.none { it.startsWith("pending.") })
        } finally { restarted.close(); advanceUntilIdle() }
    }


    @Test fun restoresAllFiveStandardWordCountsWithoutChangingPassphrase() = checkModel { model, p ->
        for (bytes in listOf(16, 20, 24, 28, 32)) {
            val recovery = Bip39.fromEntropy(ByteArray(bytes) { it.toByte() })
            model.restore(recovery, " spaced passphrase ")
            advanceUntilIdle()
            assertEquals(recovery to " spaced passphrase ", decodeSecret(p.saved!!))
            assertEquals(Signer.accountZpub(recovery, " spaced passphrase "), model.state.value.zpub)
            model.deleteWallet()
        }
        assertEquals(5, p.saveCalls)
    }
    @Test fun receiveVisitIsStableButNextVisitAndRestartGetFreshAddresses() = checkModel { model, p ->
        model.setUpDemo("receive"); advanceUntilIdle()
        val first = model.receiveAddress()!!
        assertEquals(first, model.receiveAddress())
        model.go(Screen.Home); model.go(Screen.Receive)
        val second = model.receiveAddress()!!
        assertNotEquals(first.first, second.first)
        assertTrue(second.second.endsWith("/0/1"))
        p.values["wallet.kind"] = "HOT"; p.values["wallet.zpub"] = model.state.value.zpub!!
        model.close(); advanceUntilIdle()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle(); restarted.go(Screen.Receive)
            assertTrue(restarted.receiveAddress()!!.second.endsWith("/0/2"))
        } finally { restarted.close(); advanceUntilIdle() }
    }
    @Test fun cancellingAuthenticationDoesNotConsumeAChangeAddress() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        val identity = model.state.value.zpub!!
        model.confirmSend(); p.unlock!!(null, "Cancelled"); advanceUntilIdle()
        assertEquals(0, AddressBook(p.prefs).next(identity, 1))
        assertEquals(0, (model.state.value.send as SendPhase.Review).changeIndex)
    }
    @Test fun scannerFindsIssuedAddressesBeyondAnEmptyGapOnBothBranches() = checkModel { model, p ->
        val zpub = Signer.accountZpub(words, "")
        val parsed = Bip32.parseExtendedPubKey(zpub)
        val late = (0..1).map { chain ->
            Address.scriptHashFor(Bip32.derivePath(parsed, chain, 25).pubkey(), parsed.scriptType)
        }.toSet()
        val histories = mutableSetOf<String>()
        p.reply = { q -> when(q["method"]!!.jsonPrimitive.content) {
            "server.version" -> buildJsonArray { add("test"); add("1.4") }
            "blockchain.headers.subscribe" -> buildJsonObject { put("height", 976086); put("hex", "000000a0700c8b9690014507c6c277900d743ac3ed6d814f90772d060000000000000000670caeac2404c80798669b242623ea7310be8f47166168e9734baab9dec80446b2c2c66a2ad80019be9815dad0f4b1da0000000000000000b10cf8578500000000000000b2c2c66a7501000000000000000000000000000000000000d6e40e000000000000000000000000000000000000000000000000000000000000000000") }
            "blockchain.scripthash.subscribe" -> {
                val hash = q["params"]!!.jsonArray[0].jsonPrimitive.content
                if (hash in late) JsonPrimitive("used") else JsonNull
            }
            "blockchain.scripthash.get_history" -> {
                val hash = q["params"]!!.jsonArray[0].jsonPrimitive.content
                histories += hash
                if (hash in late) buildJsonArray { add(buildJsonObject { put("tx_hash", "ab".repeat(32)); put("height", 0) }) }
                else JsonArray(emptyList())
            }
            "blockchain.scripthash.get_balance" -> buildJsonObject { put("confirmed", 0); put("unconfirmed", 1000) }
            "blockchain.transaction.get" -> throw ElectrumException("Synthetic history only")
            else -> error("Unexpected request")
        } }
        val scanner = Scanner(p.transports, dispatcher = StandardTestDispatcher(testScheduler))
        val events = scanner.scan(zpub, NodeEndpoint.DEFAULT, "a".repeat(64),
            knownReceiveCount = 26, knownChangeCount = 26).toList()
        val done = events.filterIsInstance<ScanEvent.Done>().single()
        assertEquals(setOf(0 to 25, 1 to 25), done.rows.map { it.chainIndex to it.index }.toSet())
        assertTrue(histories.containsAll(late))
        val connections = p.connections
        val invalid = scanner.scan(zpub, NodeEndpoint.DEFAULT, "a".repeat(64), knownReceiveCount = 10001).toList()
        assertIs<ScanEvent.Failed>(invalid.single())
        assertEquals(connections, p.connections)
    }

    @Test fun unusedReceiveLimitStillLetsUserReceiveOnLatestAddress() = checkModel { model, p ->
        model.setUpDemo("receive"); advanceUntilIdle()
        val issued = mutableListOf<Pair<String, String>>()
        repeat(20) {
            model.go(Screen.Home); model.go(Screen.Receive)
            issued += model.receiveAddress()!!
        }
        assertEquals(20, issued.map { it.first }.toSet().size)
        model.go(Screen.Home); model.go(Screen.Receive)
        assertEquals(issued.last(), model.receiveAddress())
        assertTrue(model.state.value.message!!.contains("latest unused address"))
        assertEquals(20, AddressBook(p.prefs).next(model.state.value.zpub!!, 0))
    }
    @Test fun separateHotWalletsKeepSecretsNamesAddressesAndSelectionAcrossRestart() = checkModel { model, p ->
        model.setNewWalletName("Everyday"); model.restore(words, "first"); advanceUntilIdle()
        val first = model.state.value.wallets.single()
        model.go(Screen.Receive)
        val firstAddress = model.receiveAddress()!!
        model.addWallet(); model.setNewWalletName("Savings"); model.restore(words, "second"); advanceUntilIdle()
        val second = model.state.value.wallets.last()
        assertNotEquals(first.id, second.id)
        assertEquals(2, p.secrets.size)
        assertTrue(p.values.values.none { value -> p.secrets.values.any { value.contains(it) } })
        assertEquals("first", decodeSecret(p.secrets[first.id]!!).second)
        assertEquals("second", decodeSecret(p.secrets[second.id]!!).second)
        model.go(Screen.Receive)
        assertNotEquals(firstAddress.first, model.receiveAddress()!!.first)
        model.selectWallet(first.id); advanceUntilIdle(); model.go(Screen.Receive)
        assertTrue(model.receiveAddress()!!.second.endsWith("/0/1"))
        assertEquals(first.id, model.state.value.walletId)
        assertNull(model.state.value.spendable)
        model.renameWallet(first.id, "Daily")
        model.close(); advanceUntilIdle()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            assertEquals(first.id, restarted.state.value.walletId)
            assertEquals(listOf("Daily", "Savings"), restarted.state.value.wallets.map { it.name })
            restarted.revealWords()
            assertEquals(first.id, p.loadedId)
        } finally { restarted.close(); advanceUntilIdle() }
    }

    @Test fun duplicateImportDoesNotReplaceExistingWordsOrAddAnotherEntry() = checkModel { model, p ->
        model.restore(words, ""); advanceUntilIdle()
        val before = p.secrets.toMap()
        model.addWallet(); model.restore(words, ""); advanceUntilIdle()
        assertEquals(1, model.state.value.wallets.size)
        assertEquals(1, p.saveCalls)
        assertEquals(before, p.secrets)
        assertTrue(model.state.value.message!!.contains("already added"))
        model.watch(model.state.value.zpub!!)
        assertEquals(1, model.state.value.wallets.size)
    }

    @Test fun switchingInvalidatesDelayedUnlockAndResetsSendReview() = checkModel { model, p ->
        model.restore(words, "first"); advanceUntilIdle()
        val first = model.state.value.walletId!!
        model.addWallet(); model.restore(words, "second"); advanceUntilIdle()
        val second = model.state.value.walletId!!
        model.selectWallet(first); advanceUntilIdle()
        model.revealWords()
        val oldUnlock = p.unlock!!
        model.selectWallet(second); advanceUntilIdle()
        oldUnlock(encodeSecret(words, "first"), null)
        assertEquals(second, model.state.value.walletId)
        assertIs<Screen.Home>(model.state.value.screen)
        assertIs<SendPhase.Editing>(model.state.value.send)
        assertTrue(model.state.value.rows.isEmpty())
        assertTrue(model.state.value.txs.isEmpty())
        assertNull(model.state.value.certChanged)
    }

    @Test fun removingWatchOnlyNeverDeletesHotSecretsAndRemovingOneHotKeepsOthers() = checkModel { model, p ->
        model.restore(words, "first"); advanceUntilIdle()
        val first = model.state.value.walletId!!
        model.addWallet(); model.restore(words, "second"); advanceUntilIdle()
        val second = model.state.value.walletId!!
        model.addWallet(); model.watch(Signer.accountZpub(words, "watch")); advanceUntilIdle()
        assertEquals(WalletKind.WATCH, model.state.value.kind)
        model.deleteWallet(); advanceUntilIdle()
        assertTrue(p.deletedIds.isEmpty())
        assertEquals(setOf(first, second), p.secrets.keys)
        model.selectWallet(second); advanceUntilIdle(); model.deleteWallet(); advanceUntilIdle()
        assertEquals(listOf(second), p.deletedIds)
        assertEquals(setOf(first), p.secrets.keys)
        assertEquals(first, model.state.value.walletId)
    }

    @Test fun legacyMigrationKeepsKeychainSlotAndAddressProgressWithoutUnlocking() = checkModel { model, p ->
        model.close(); advanceUntilIdle()
        val zpub = Signer.accountZpub(words, "")
        p.values["wallet.kind"] = "HOT"; p.values["wallet.zpub"] = zpub
        p.secrets[WalletCatalog.LEGACY_ID] = encodeSecret(words, "")
        AddressBook(p.prefs).reserve(zpub, 0, 0)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val migrated = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            assertEquals(WalletCatalog.LEGACY_ID, migrated.state.value.walletId)
            assertEquals(zpub, migrated.state.value.zpub)
            assertEquals(0, p.loadCalls); assertEquals(0, p.saveCalls)
            migrated.go(Screen.Receive)
            assertTrue(migrated.receiveAddress()!!.second.endsWith("/0/1"))
            migrated.revealWords()
            assertEquals(WalletCatalog.LEGACY_ID, p.loadedId)
        } finally { migrated.close(); advanceUntilIdle() }
    }

    @Test fun unsuccessfulCatalogFlushKeepsExistingSeedAndSelection() = checkModel { model, p ->
        model.restore(words, "original"); advanceUntilIdle()
        val original = model.state.value.walletId
        val stored = p.secrets.toMap()
        model.addWallet()
        p.rejectFlush = true
        model.restore(words, "new"); advanceUntilIdle()
        assertEquals(1, p.saveCalls)
        assertEquals(stored, p.secrets)
        p.rejectFlush = false
        model.close(); advanceUntilIdle()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            assertEquals(original, restarted.state.value.walletId)
            assertEquals(Signer.accountZpub(words, "original"), restarted.state.value.zpub)
            assertEquals(stored, p.secrets)
            assertNull(WalletCatalog(p.prefs).value.pending)
        } finally { restarted.close(); advanceUntilIdle() }
    }

    @Test fun droppedCatalogStageDoesNotWriteSeed() = checkModel { model, p ->
        p.dropCatalogWriteAt = 1
        model.restore(words, "new"); advanceUntilIdle()
        assertEquals(0, p.saveCalls)
        assertTrue(model.state.value.wallets.isEmpty())
        assertNull(WalletCatalog(p.prefs).value.pending)
    }

    @Test fun droppedCatalogFinishKeepsWalletRecoverableOnRestart() = checkModel { model, p ->
        p.dropCatalogWriteAt = 2
        model.restore(words, "recovery"); advanceUntilIdle()
        assertEquals(1, p.saveCalls)
        assertTrue(model.state.value.wallets.isEmpty())
        assertNotNull(WalletCatalog(p.prefs).value.pending)
        model.close(); advanceUntilIdle()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            assertEquals(Signer.accountZpub(words, "recovery"), restarted.state.value.zpub)
            assertEquals(1, p.saveCalls)
            assertEquals(0, p.loadCalls)
        } finally { restarted.close(); advanceUntilIdle() }
    }

    @Test fun savedSeedWithInterruptedMetadataCommitIsRecoveredOnRestart() = checkModel { model, p ->
        p.failCatalogWriteAt = 2
        model.restore(words, "recovery"); advanceUntilIdle()
        assertEquals(1, p.secrets.size)
        assertNotNull(WalletCatalog(p.prefs).value.pending)
        assertTrue(model.state.value.message!!.contains("saved safely"))
        model.close(); advanceUntilIdle()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            assertEquals(1, restarted.state.value.wallets.size)
            assertEquals(Signer.accountZpub(words, "recovery"), restarted.state.value.zpub)
            assertNull(WalletCatalog(p.prefs).value.pending)
            assertEquals(0, p.loadCalls)
        } finally { restarted.close(); advanceUntilIdle() }
    }

    @Test fun corruptCatalogCannotBeOverwrittenByNewWalletSetup() = checkModel { model, p ->
        model.close(); advanceUntilIdle()
        p.values[WalletCatalog.KEY] = "broken data"
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            restarted.restore(words, ""); restarted.watch(Signer.accountZpub(words, "watch"))
            advanceUntilIdle()
            assertEquals("broken data", p.values[WalletCatalog.KEY])
            assertEquals(0, p.saveCalls)
            assertTrue(restarted.state.value.wallets.isEmpty())
        } finally { restarted.close(); advanceUntilIdle() }
    }

    @Test fun pendingPaymentBelongsToItsWalletAndBlocksOnlyThatWalletsRemoval() = checkModel { model, p ->
        model.restore(words, "first"); advanceUntilIdle()
        val first = model.state.value.wallets.single()
        p.values["pending.${first.zpub}"] = "unreadable pending fixture"
        model.addWallet(); model.restore(words, "second"); advanceUntilIdle()
        val second = model.state.value.walletId!!
        model.go(Screen.Send); advanceUntilIdle()
        assertIs<SendPhase.Editing>(model.state.value.send)
        model.selectWallet(first.id); advanceUntilIdle(); model.go(Screen.Send)
        assertIs<SendPhase.Pending>(model.state.value.send)
        model.deleteWallet()
        assertEquals(2, model.state.value.wallets.size)
        assertTrue(p.deletedIds.isEmpty())
        model.selectWallet(second); advanceUntilIdle()
        assertIs<SendPhase.Editing>(model.state.value.send)
        assertNotNull(p.values["pending.${first.zpub}"])
    }

    @Test fun backgroundBeforeDerivationCompletesDoesNotAddOrOverwriteWallet() = checkModel { model, p ->
        model.restore(words, "first")
        model.onBackground()
        advanceUntilIdle()
        assertEquals(0, p.saveCalls)
        assertTrue(model.state.value.wallets.isEmpty())
        assertIs<Screen.Welcome>(model.state.value.screen)
    }

    @Test fun publicKeyMetadataAliasesCannotDuplicateOneWallet() = checkModel { model, p ->
        model.restore(words, ""); advanceUntilIdle()
        val key = model.state.value.zpub!!
        val bytes = Base58.decodeChecked(key)
        bytes[5] = (bytes[5].toInt() xor 1).toByte()
        val alias = Base58.encodeChecked(bytes)
        assertNotEquals(key, alias)
        assertEquals(WalletCatalog.idFor(key), WalletCatalog.idFor(alias))
        model.addWallet(); model.watch(alias); advanceUntilIdle()
        assertEquals(1, model.state.value.wallets.size)
        assertEquals(1, p.secrets.size)
        assertTrue(model.state.value.message!!.contains("already added"))
    }

    @Test fun temporaryKeychainFailureDoesNotDiscardInterruptedSetup() = checkModel { model, p ->
        p.failCatalogWriteAt = 2
        model.restore(words, "recovery"); advanceUntilIdle()
        val before = p.values[WalletCatalog.KEY]
        model.close(); advanceUntilIdle()
        p.probeError = true
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            assertEquals(before, p.values[WalletCatalog.KEY])
            assertEquals(1, p.secrets.size)
            assertNotNull(WalletCatalog(p.prefs).value.pending)
            assertTrue(restarted.state.value.message!!.contains("Keychain"))
        } finally { restarted.close(); advanceUntilIdle() }
    }

    @Test fun privacyPreferencePersistsAcrossWalletSwitchAndRestart() = checkModel { model, p ->
        model.restore(words, ""); advanceUntilIdle()
        val first = model.state.value.walletId!!
        model.toggleHideAmounts()
        assertTrue(model.state.value.hideAmounts)
        model.restore(words, "second"); advanceUntilIdle()
        assertTrue(model.state.value.hideAmounts)
        model.selectWallet(first); advanceUntilIdle()
        assertTrue(model.state.value.hideAmounts)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try { assertTrue(restarted.state.value.hideAmounts) } finally { restarted.close() }
        model.toggleHideAmounts()
        assertFalse(model.state.value.hideAmounts)
    }

    @Test fun noteEditFromPreviousWalletIsRejected() = checkModel { model, p ->
        model.setUpDemo("history"); advanceUntilIdle()
        val oldId = model.state.value.walletId!!
        val txid = model.state.value.txs.first().txid
        assertTrue(model.saveTransactionNote(oldId, txid, "Changed", "Local"))
        model.restore(words, "another"); advanceUntilIdle()
        assertFalse(model.saveTransactionNote(oldId, txid, "Wrong wallet", ""))
        assertTrue(model.state.value.notes.isEmpty())
    }

    @Test fun exportUsesOneWalletAndRequiresExplicitSuccessfulSnapshot() = checkModel { model, p ->
        model.exportHistory()
        assertEquals(0, p.exportCalls)
        model.setUpDemo("history"); advanceUntilIdle()
        model.toggleHideAmounts()
        model.exportHistory(); model.exportHistory()
        assertEquals(1, p.exportCalls)
        assertTrue(p.exported!!.contains("Mining payout"))
        assertTrue(p.exported!!.contains("250000"))
        assertFalse(p.exported!!.contains(model.state.value.zpub!!))
        assertFalse(p.exported!!.contains(words.joinToString(" ")))
        p.shareCompletion!!(null)
        model.restore(words, "separate"); advanceUntilIdle()
        assertNull(model.state.value.lastSyncedAt)
        model.exportHistory()
        assertEquals(1, p.exportCalls)
    }

    @Test fun successfulSyncSetsTimeFailuresKeepItAndServerSwitchClearsIt() = checkModel { model, p ->
        p.reply = { q -> when (q["method"]!!.jsonPrimitive.content) {
            "server.version" -> buildJsonArray { add("test"); add("1.4") }
            "blockchain.headers.subscribe" -> buildJsonObject { put("height", 976086); put("hex", "000000a0700c8b9690014507c6c277900d743ac3ed6d814f90772d060000000000000000670caeac2404c80798669b242623ea7310be8f47166168e9734baab9dec80446b2c2c66a2ad80019be9815dad0f4b1da0000000000000000b10cf8578500000000000000b2c2c66a7501000000000000000000000000000000000000d6e40e000000000000000000000000000000000000000000000000000000000000000000") }
            "blockchain.scripthash.subscribe" -> JsonNull
            "blockchain.scripthash.get_history" -> JsonArray(emptyList())
            else -> error("Unexpected request")
        } }
        model.restore(words, ""); advanceUntilIdle()
        assertIs<ScanPhase.Done>(model.state.value.scan)
        assertEquals(p.now, model.state.value.lastSyncedAt)
        p.now += 60000
        model.refresh(); advanceUntilIdle()
        assertEquals(p.now, model.state.value.lastSyncedAt)
        p.reply = null
        p.now += 60000
        model.refresh(); advanceUntilIdle()
        assertEquals(p.now - 60000, model.state.value.lastSyncedAt)
        assertIs<ScanPhase.Error>(model.state.value.scan)
        model.setServer("offline.invalid", 50002); advanceUntilIdle()
        assertNull(model.state.value.lastSyncedAt)
    }

    @Test fun frozenReviewCannotPromptUnlockAndStorageChangesCannotSlipPastUnlock() = checkModel { model, p ->
        model.setUpDemo("review"); advanceUntilIdle()
        val zpub = model.state.value.zpub!!
        val id = (model.state.value.send as SendPhase.Review).draft.inputs.single().coinId()
        FrozenCoins(p.prefs).set(zpub, id, true)
        model.confirmSend()
        assertIs<SendPhase.Failed>(model.state.value.send)
        assertEquals(0, p.loadCalls)
        FrozenCoins(p.prefs).set(zpub, id, false)
        model.setUpDemo("review"); advanceUntilIdle()
        model.confirmSend()
        assertEquals(1, p.loadCalls)
        FrozenCoins(p.prefs).set(zpub, id, true)
        p.unlock!!(encodeSecret(words, ""), null)
        advanceUntilIdle()
        assertIs<SendPhase.Failed>(model.state.value.send)
        assertTrue(p.sent.isEmpty())
        assertTrue(p.values.keys.none { it.startsWith("pending.") })
    }

    @Test fun roundReservationChangingDuringUnlockBlocksSend() = checkModel { model, p ->
        for (phase in listOf(
            com.kilombino.kilowallet.core.kilojoin.PoolSession.Phase.CLOSING,
            com.kilombino.kilowallet.core.kilojoin.PoolSession.Phase.SIGNING,
            com.kilombino.kilowallet.core.kilojoin.PoolSession.Phase.BROADCAST,
        )) {
            model.setUpDemo("review"); advanceUntilIdle()
            model.pools.setUpDemo("pools", words)
            val coin = (model.state.value.send as SendPhase.Review).draft.inputs.single().coinId()
            val round = model.pools.state.value.rounds.first { st -> st.seat.coins.any { it.outpoint == coin } }
            round.phase = com.kilombino.kilowallet.core.kilojoin.PoolSession.Phase.OPEN
            assertFalse(coin in model.pools.lockedOutpoints())
            val beforeUnlock = p.loadCalls
            model.confirmSend()
            assertIs<SendPhase.Signing>(model.state.value.send)
            assertEquals(beforeUnlock + 1, p.loadCalls)
            // Simulate the round closing while biometric authentication is still open.
            round.phase = phase
            assertTrue(coin in model.pools.lockedOutpoints())
            p.unlock!!(encodeSecret(words, ""), null)
            advanceUntilIdle()
            val failed = assertIs<SendPhase.Failed>(model.state.value.send)
            assertEquals("A reviewed coin is now frozen. Edit the payment.", failed.message)
            assertTrue(p.sent.isEmpty())
            assertTrue(p.values.keys.none { it.startsWith("pending.") })
            assertEquals(0, p.connections)
        }
    }

    @Test fun selectionFreezingMaxAndBackgroundUseTheSamePolicy() = checkModel { model, p ->
        model.setUpDemo("coins"); advanceUntilIdle()
        val s = model.state.value
        val first = s.spendable!!.first()
        assertEquals(listOf(first), model.availableCoins())
        val before = model.maxSendable(1.0)
        assertTrue(before in 1 until first.value)
        model.freezeCoin(first.coinId(), true)
        assertEquals(emptySet(), model.state.value.selectedCoins)
        assertEquals(0, model.maxSendable(1.0))
        model.setManualCoins(false)
        assertTrue(model.availableCoins().isEmpty())
        model.freezeCoin(first.coinId(), false)
        assertEquals(before, model.maxSendable(1.0))
        model.onBackground()
        assertNull(model.state.value.selectedCoins)
        assertNull(model.state.value.spendable)
        assertEquals(1, FrozenCoins(p.prefs).read(s.zpub!!).size)
    }

    @Test fun frozenPolicyFlushFailureBlocksReviewAndMax() = checkModel { model, p ->
        model.setUpDemo("coins"); advanceUntilIdle()
        val id = model.state.value.frozenCoins.single()
        p.rejectFlush = true
        model.freezeCoin(id, false)
        assertNotNull(model.state.value.coinPolicyError)
        model.setManualCoins(false)
        assertTrue(model.availableCoins().isEmpty())
        assertEquals(0, model.maxSendable(1.0))
        model.prepareSend("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", 10000, 1.0, false)
        advanceUntilIdle()
        assertIs<SendPhase.Failed>(model.state.value.send)
        assertEquals(0, p.loadCalls)
        assertTrue(p.sent.isEmpty())
    }

    @Test fun corruptFreezePolicyBlocksReviewWithoutOverwritingIt() = checkModel { model, p ->
        model.setUpDemo("coins"); advanceUntilIdle()
        val key = "frozen.v1." + WalletCatalog.idFor(model.state.value.zpub!!)
        p.values[key] = "{broken"
        assertEquals(0, model.maxSendable(1.0))
        model.prepareSend("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq", 10000, 1.0, false)
        advanceUntilIdle()
        assertIs<SendPhase.Failed>(model.state.value.send)
        assertEquals("{broken", p.values[key])
        assertEquals(0, p.loadCalls)
    }

    @Test fun backupCheckRequiresAuthenticationAndMatchesExactPassphrase() = checkModel { model, p ->
        model.restore(words, "Exact Case "); advanceUntilIdle()
        model.startBackupCheck()
        assertEquals(1, p.loadCalls)
        assertTrue(model.state.value.screen != Screen.BackupCheck)
        p.unlock!!(null, "cancelled")
        assertTrue(model.state.value.screen != Screen.BackupCheck)
        model.startBackupCheck()
        p.unlock!!(encodeSecret(words, "Exact Case "), null)
        assertEquals(Screen.BackupCheck, model.state.value.screen)
        model.verifyBackup(words, "Exact Case"); advanceUntilIdle()
        assertNull(model.state.value.backupCheckedAt)
        assertEquals(Screen.BackupCheck, model.state.value.screen)
        model.verifyBackup(words, "Exact Case "); advanceUntilIdle()
        assertEquals(p.now, model.state.value.backupCheckedAt)
        assertEquals(Screen.Settings, model.state.value.screen)
        assertTrue(p.values.values.none { it.contains(words.joinToString(" ")) || it.contains("Exact Case") })
        val first = model.state.value.walletId!!
        model.addWallet(); model.restore(words, "second"); advanceUntilIdle()
        assertNull(model.state.value.backupCheckedAt)
        model.selectWallet(first); advanceUntilIdle()
        assertEquals(p.now, model.state.value.backupCheckedAt)
    }

    @Test fun backgroundCancelsBackupVerificationAndLateUnlock() = checkModel { model, p ->
        model.restore(words, ""); advanceUntilIdle()
        model.startBackupCheck()
        val late = p.unlock!!
        model.onBackground()
        late(encodeSecret(words, ""), null)
        assertEquals(Screen.Home, model.state.value.screen)
        model.startBackupCheck()
        p.unlock!!(encodeSecret(words, ""), null)
        model.verifyBackup(words, "")
        model.onBackground(); advanceUntilIdle()
        assertNull(model.state.value.backupCheckedAt)
        assertFalse(model.state.value.checkingBackup)
        assertTrue(p.values.keys.none { it.startsWith("backup.checked.") })
    }

    @Test fun recipientsAndUnitsSurviveSwitchAndStaleRecipientEditIsRejected() = checkModel { model, p ->
        model.restore(words, ""); advanceUntilIdle()
        val first = model.state.value.walletId!!
        val address = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq"
        assertTrue(model.saveRecipient(first, address, "Alice"))
        model.setAmountUnit(AmountUnit.XBT)
        model.addWallet(); model.restore(words, "second"); advanceUntilIdle()
        assertEquals(AmountUnit.XBT, model.state.value.amountUnit)
        assertTrue(model.state.value.recipients.isEmpty())
        assertFalse(model.saveRecipient(first, address, "Wrong wallet"))
        model.selectWallet(first); advanceUntilIdle()
        assertEquals("Alice", model.state.value.recipients.single().name)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val restarted = WalletModel(p, dispatcher, dispatcher)
        try {
            advanceUntilIdle()
            assertEquals(AmountUnit.XBT, restarted.state.value.amountUnit)
            assertEquals("Alice", restarted.state.value.recipients.single().name)
        } finally { restarted.close(); advanceUntilIdle() }
    }

}
