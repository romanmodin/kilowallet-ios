package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.kilombino.kilowallet.app.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.Screen
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.app.i18n.phoneLanguages

@Composable
fun App(platform: AppPlatform, model: WalletModel = remember { WalletModel(platform) }) {
    // Screenshot mode may name a language after the screen: "receive@es".
    val demo = platform.demoScreen?.substringBefore('@')
    remember {
        I18n.init(platform.prefs, phoneLanguages())
        platform.demoScreen?.substringAfter('@', "")?.takeIf { it.isNotEmpty() }?.let { I18n.set(it) }
    }
    val lang = I18n.lang.value
    LaunchedEffect(lang) { I18n.ensure(lang) }
    LaunchedEffect(Unit) {
        demo?.let {
            // Swift's selected-case marker precedes Kotlin and Compose startup.
            // Let the first UI frame complete before CI times screen preparation.
            withFrameNanos { }
            withFrameNanos { }
            platform.markReady("ui-" + platform.demoScreen)
            I18n.ensure(I18n.lang.value) // the screenshot waits for the table, not English first
            if (platform.demoScreen == "restore") platform.markReady("trace-restore-request")
            if (platform.demoScreen != "history") model.setUpDemo(it)
            if (platform.demoScreen == "restore") {
                platform.markReady(if (model.state.value.screen == Screen.Restore) "trace-restore-entered" else "trace-restore-blocked")
            }
        }
    }
    val state by model.state.collectAsState()
    KilowalletTheme {
        Surface(Modifier.fillMaxSize(), color = Ink) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                key(state.walletId) {
                    when (val s = state.screen) {
                        Screen.Welcome -> WelcomeScreen(model)
                    Screen.Dice -> DiceScreen(model)
                    is Screen.RestoreFile -> RestoreFileScreen(model, s.bytes)
                    Screen.Backup -> BackupScreen(model)
                    Screen.ArkRecoveryBackup -> BackupScreen(model, requireArk = true)
                    Screen.TorLog -> TorLogScreen(model)
                    is Screen.Cpfp -> ReplaceScreen(model, state, platform, s.txid, cancel = false, cpfp = true)
                        is Screen.CreateShow -> CreateShowScreen(model, s.words)
                        is Screen.CreateConfirm -> CreateConfirmScreen(model, s.words, s.positions)
                        Screen.Restore -> RestoreScreen(model, if (platform.demoScreen == "restore") {
                            // The capture runner separately checks the pixels for this label.
                            Modifier.onSizeChanged { size ->
                                if (size.width > 0 && size.height > 0) platform.markReady("restore")
                            }
                        } else Modifier)
                        Screen.Watch -> WatchScreen(model, platform)
                        Screen.Wallets -> WalletsScreen(model, state)
                        Screen.Home -> HomeScreen(model, state, platform)
                        Screen.Receive -> ReceiveScreen(model, state, platform)
                        Screen.BackupCheck -> BackupCheckScreen(model, state)
                        Screen.Send -> SendScreen(model, state, platform)
                        Screen.Settings -> SettingsScreen(model, state, platform)
                        is Screen.ShowWords -> ShowWordsScreen(model, s.words)
                        is Screen.Replace -> ReplaceScreen(model, state, platform, s.txid, s.cancel)
                        Screen.Pools -> PoolsScreen(model, state, platform)
                        Screen.PoolCreate -> PoolCreateScreen(model, state)
                        is Screen.PoolJoin -> PoolJoinScreen(model, state, s.poolId)
                        Screen.PoolPay -> PoolPayScreen(model, state)
                        Screen.JoinBlaket -> JoinBlaketScreen(model)
                    }
                }
            }
            state.message?.let { msg ->
                AlertDialog(
                    onDismissRequest = model::dismissMessage,
                    text = { Text(msg, style = MaterialTheme.typography.bodyMedium) },
                    confirmButton = { TextButton(onClick = model::dismissMessage) { Text("OK", color = Purple) } },
                    containerColor = PanelBg, textContentColor = TextMain,
                )
            }
            state.certChanged?.let { fp ->
                AlertDialog(
                    onDismissRequest = {},
                    title = { Text(if (state.pinned == null) "Trust this server certificate?" else "Server certificate changed", style = MaterialTheme.typography.titleMedium) },
                    text = {
                        Column {
                            Text("${state.endpoint}: verify this fingerprint with the server operator using a separate trusted channel. " +
                                "No wallet queries have been sent. A wrong fingerprint could expose your addresses and allow false balance information.",
                                style = MaterialTheme.typography.bodySmall, color = TextSoft)
                            Text("\nNew SHA-256 fingerprint:\n${chunked(fp)}", style = MaterialTheme.typography.bodySmall, color = Warn)
                            state.pinned?.let { Text("\nTrusted until now:\n${chunked(it)}", style = MaterialTheme.typography.bodySmall, color = TextFaint) }
                        }
                    },
                    confirmButton = { TextButton(onClick = model::trustNewCertificate) { Text("TRUST NEW", color = Warn) } },
                    dismissButton = { TextButton(onClick = { model.go(Screen.Settings) ; model.dismissCertificate() }) { Text("NOT NOW", color = TextSoft) } },
                    containerColor = PanelBg, titleContentColor = TextMain,
                )
            }
        }
    }
}

/** Space between screen sections. */
internal val Gap = 14.dp
