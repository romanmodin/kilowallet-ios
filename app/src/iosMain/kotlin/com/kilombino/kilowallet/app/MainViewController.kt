package com.kilombino.kilowallet.app

import androidx.compose.ui.window.ComposeUIViewController
import com.kilombino.kilowallet.app.ui.App
import platform.UIKit.UIViewController

private var activeModel: WalletModel? = null

fun walletDidEnterBackground() { activeModel?.onBackground() }

/**
 * Entry point for Swift: `MainViewControllerKt.MainViewController(bridge:demo:lab:)`. [demo] and
 * [lab] come only from Debug builds (screenshot runs; Swift passes nil in Release).
 */
fun MainViewController(bridge: IosBridge, demo: String?, lab: String?): UIViewController {
    val demoScreen = demo?.takeIf { it.isNotBlank() }
    val platform = IosPlatform(bridge, demoScreen, lab?.takeIf { demoScreen != null && it.isNotBlank() })
    val model = WalletModel(platform)
    activeModel = model
    return ComposeUIViewController { App(platform, model) }
}
