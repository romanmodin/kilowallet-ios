package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.app.i18n.phoneLanguages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val robloBackground = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * iOS's background refresh for Roblosats' notices (BGAppRefreshTask, iosApp/iosApp/RobloWeb.swift):
 * one look at the coordinators' relays through Tor, each new notice of the robots shown once.
 * Swift: `RobloBackgroundKt.robloNoticesInBackground(bridge:done:)`.
 */
fun robloNoticesInBackground(bridge: IosBridge, done: (Boolean) -> Unit) {
    robloBackground.launch {
        val ok = runCatching {
            val platform = IosPlatform(bridge, null)
            val roblo = platform.roblo as? IosRoblo ?: return@runCatching true
            runCatching { I18n.init(platform.prefs, phoneLanguages()); I18n.ensure(I18n.lang.value) }
            roblo.lookNow(timeoutMs = 12_000)
            true
        }.getOrDefault(false)
        done(ok)
    }
}

/** A device-wide pending hold is unresolved. Never start a node or change the record to answer this check. */
fun robloHoldInBackground(bridge: IosBridge, waitS: Int, done: (Boolean) -> Unit) {
    robloBackground.launch {
        done(RobloTaggedHoldPolicy.backgroundFinished {
            platform.Foundation.NSUserDefaults.standardUserDefaults.dictionaryRepresentation().keys.filterIsInstance<String>().toSet()
        })
    }
}