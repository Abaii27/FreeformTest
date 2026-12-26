package com.example.freeformtest

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Penjaga handle. Sistem menyambungkan ulang layanan aksesibilitas setelah proses dibunuh
 * Clear RAM, lalu layanan ini menyalakan lagi SmartPanelService. Isi layar tidak dibaca.
 */
class PanelAccessibilityService : AccessibilityService() {

    companion object {
        fun isEnabled(context: Context): Boolean {
            val mine = ComponentName(context, PanelAccessibilityService::class.java)
            val list = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return list.split(':').any { ComponentName.unflattenFromString(it) == mine }
        }
    }

    private val main = Handler(Looper.getMainLooper())

    // hanya bekerja kalau panel memang dinyalakan (SharedPreferences "enabled")
    private val guard = object : Runnable {
        override fun run() {
            BootReceiver.startPanel(this@PanelAccessibilityService, BootReceiver.ACTION_RESTART)
            main.postDelayed(this, 5000)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        main.removeCallbacks(guard)
        main.post(guard)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        main.removeCallbacks(guard)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        main.removeCallbacks(guard)
        super.onDestroy()
    }
}
