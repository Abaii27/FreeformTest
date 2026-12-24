package com.example.freeformtest

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if ((i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            && c.prefs().getBoolean("enabled", false)
        ) c.startForegroundService(Intent(c, SmartPanelService::class.java))
    }
}
