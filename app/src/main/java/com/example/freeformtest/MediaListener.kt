package com.example.freeformtest

import android.content.ComponentName
import android.service.notification.NotificationListenerService

/**
 * Izin "akses notifikasi" dipakai untuk membaca sesi musik. Sistem juga menyambungkan ulang
 * service ini setelah proses dimatikan, jadi sekalian dipakai menghidupkan panel.
 */
class MediaListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        BootReceiver.startPanel(this, BootReceiver.ACTION_RESTART)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        requestRebind(ComponentName(this, MediaListener::class.java))
    }
}
