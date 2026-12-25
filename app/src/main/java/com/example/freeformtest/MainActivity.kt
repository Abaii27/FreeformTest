package com.example.freeformtest

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.Toast
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        setContentView(R.layout.activity_main)
        click(R.id.btnToggle) {
            val on = !prefs().getBoolean("enabled", false)
            if (on && !Settings.canDrawOverlays(this)) return@click toast("Izinkan overlay dulu")
            prefs().edit().putBoolean("enabled", on).apply()
            val svc = Intent(this, SmartPanelService::class.java)
            if (on) startForegroundService(svc) else stopService(svc)
        }
        click(R.id.btnTheme) { prefs().edit().putBoolean("light", !prefs().getBoolean("light", false)).apply() }
        click(R.id.btnOverlay) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        click(R.id.btnNotif) {
            toast("Matikan saklar notifikasinya")
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        click(R.id.btnBattery) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        click(R.id.btnShizuku) {
            if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) toast("Jalankan aplikasi Shizuku dulu")
            else if (Shell.ready()) toast("Shizuku sudah diizinkan") else Shizuku.requestPermission(2)
        }
        click(R.id.btnFreeform) {
            if (!Shell.ready()) return@click toast("Izinkan Shizuku dulu")
            Thread {
                val a = Shell.run("settings", "put", "global", "enable_freeform_support", "1")
                val b = Shell.run("settings", "put", "global", "force_resizable_activities", "1")
                runOnUiThread { toast(if (a && b) "Aktif. Restart HP sekali." else "Gagal mengubah setelan") }
            }.start()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (prefs().getBoolean("enabled", false) && Settings.canDrawOverlays(this))
            startForegroundService(Intent(this, SmartPanelService::class.java))
    }

    private fun click(id: Int, action: () -> Unit) =
        findViewById<Button>(id).setOnClickListener { action(); refresh() }

    private fun refresh() {
        findViewById<Button>(R.id.btnToggle).text =
            if (prefs().getBoolean("enabled", false)) "Matikan Smart Panel" else "Aktifkan Smart Panel"
        findViewById<Button>(R.id.btnTheme).text =
            if (prefs().getBoolean("light", false)) "Kaca: Terang" else "Kaca: Gelap"
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
