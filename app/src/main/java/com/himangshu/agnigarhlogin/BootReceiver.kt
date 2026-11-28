package com.himangshu.agnigarhlogin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts auto-login when the phone boots (if enabled in Settings). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val a = intent.action
        if (a != Intent.ACTION_BOOT_COMPLETED && a != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val cfg = Config(context)
        if (cfg.startOnBoot && cfg.hasCreds) {
            try {
                LoginService.send(context, LoginService.ACTION_START)
            } catch (e: Exception) {
                // Some phones block background starts; the user can open the app instead.
            }
        }
    }
}
