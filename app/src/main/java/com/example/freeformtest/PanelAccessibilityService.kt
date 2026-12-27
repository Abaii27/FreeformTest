package com.example.freeformtest

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Penjaga handle. Sistem menyambungkan ulang layanan aksesibilitas setelah proses dibunuh
 * Clear RAM, lalu layanan ini menyalakan lagi SmartPanelService. Dari isi layar, hanya posisi kolom teks yang sedang diketik yang dibaca.
 */
class PanelAccessibilityService : AccessibilityService() {

    companion object {
        private var instance: PanelAccessibilityService? = null
        val connected get() = instance != null

        /** Kotak baris yang sedang diketik di layar HP (null kalau tidak ada kolom teks aktif). */
        fun typingArea(): Rect? = runCatching {
            val node = instance?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@runCatching null
            node.refresh()
            if (!node.isEditable) return@runCatching null
            val field = Rect().also { node.getBoundsInScreen(it) }
            // kolom tinggi (editor kode): persempit ke baris tempat kursor
            val cursor = node.textSelectionEnd
            if (cursor > 0) {
                val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
                val args = Bundle().apply {
                    putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, cursor - 1)
                    putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 1)
                }
                if (node.refreshWithExtraData(key, args)) {
                    @Suppress("DEPRECATION")
                    val glyph = node.extras.getParcelableArray(key)?.firstOrNull() as? RectF
                    if (glyph != null) {
                        val line = glyph.height().toInt()
                        return@runCatching Rect(field.left, glyph.top.toInt() - line, field.right, glyph.bottom.toInt() + line)
                    }
                }
            }
            field
        }.getOrNull()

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
        instance = this
        main.removeCallbacks(guard)
        main.post(guard)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        main.removeCallbacks(guard)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        main.removeCallbacks(guard)
        super.onDestroy()
    }
}
