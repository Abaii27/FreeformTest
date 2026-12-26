package com.example.freeformtest

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Menyalakan panel setelah boot, pembaruan, atau alarm cadangan. */
class BootReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_RESTART = "com.example.freeformtest.RESTART"

        fun startPanel(c: Context, action: String? = null) {
            if (!c.prefs().getBoolean("enabled", false)) return
            runCatching {
                c.startForegroundService(Intent(c, SmartPanelService::class.java).setAction(action))
            }
        }
    }

    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> startPanel(c)
            ACTION_RESTART -> startPanel(c, ACTION_RESTART)
        }
    }
}
