package com.example.freeformtest

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputFilter
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast
import org.json.JSONObject
import rikka.shizuku.Shizuku

/** Halaman pengaturan: desain assets/settings.html, logika tetap di Kotlin. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private var sfx: MascotSfx? = null
    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }
    private val onBinder = Shizuku.OnBinderReceivedListener { refresh() }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        // warna latar langsung sesuai tema, supaya tidak ada kilatan hitam saat halaman dimuat
        val background = if (prefs().getBoolean("light", true)) 0xFFE8EBF1.toInt() else 0xFF101218.toInt()
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(background))
        web = WebView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(background)
            alpha = 0f
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    refresh()
                    view.animate().alpha(1f).setStartDelay(30).setDuration(160).start()
                    // suara disiapkan setelah halaman tampil
                    view.postDelayed({ if (!isDestroyed && sfx == null) sfx = MascotSfx(this@MainActivity) }, 300)
                }
            }
            addJavascriptInterface(Bridge(), "Android")
            loadUrl("file:///android_asset/settings.html")
        }
        setContentView(web)
        Shizuku.addRequestPermissionResultListener(onPermission)
        Shizuku.addBinderReceivedListener(onBinder)
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        sfx?.resume()
        refresh()
        // service (ikon aplikasi, maskot) menyusul setelah halaman sempat tergambar
        web.removeCallbacks(startPanel)
        web.postDelayed(startPanel, 700)
    }

    private val startPanel = Runnable {
        if (prefs().getBoolean("enabled", false) && Settings.canDrawOverlays(this))
            startForegroundService(Intent(this, SmartPanelService::class.java))
    }

    override fun onPause() {
        web.onPause()
        sfx?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(onPermission)
        Shizuku.removeBinderReceivedListener(onBinder)
        sfx?.release()
        sfx = null
        web.destroy()
        super.onDestroy()
    }

    inner class Bridge {
        @JavascriptInterface
        fun state(): String = stateJson()

        @JavascriptInterface
        fun sfx(dark: Boolean) = runOnUiThread { sfx?.play(dark) ?: Unit }

        @JavascriptInterface
        fun set(key: String, value: Int) = runOnUiThread { change(key, value) }

        @JavascriptInterface
        fun tap(key: String) = runOnUiThread { action(key) }
    }

    private fun stateJson(): String {
        val p = prefs()
        val freeform = runCatching {
            Settings.Global.getInt(contentResolver, "enable_freeform_support", 0) == 1
        }.getOrElse { p.getBoolean("freeform_set", false) }
        return JSONObject()
            .put("enabled", p.getBoolean("enabled", false))
            .put("dark", !p.getBoolean("light", true))
            .put("mascot", p.getBoolean("mascot", true))
            .put("pet", p.getBoolean("pet", false) && p.getBoolean("mascot", true))
            .put("overlay", Settings.canDrawOverlays(this))
            .put("shizuku", Shell.ready())
            .put("battery", getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
            .put("freeform", freeform)
            .put("a11y", PanelAccessibilityService.isEnabled(this))
            .put("gemini", !p.getString("gemini_key", "").isNullOrEmpty())
            .put("groq", !p.getString("groq_key", "").isNullOrEmpty())
            .put("notif", getSystemService(NotificationManager::class.java).areNotificationsEnabled())
            .put("slot", SLOT_NAMES[p.getInt("slot", 0).coerceIn(0, SLOT_NAMES.size - 1)])
            .put("handle_len", handleLength())
            .put("handle_thick", handleThickness())
            .put("panel_w", panelWidth())
            .toString()
    }

    private fun refresh() = web.evaluateJavascript("window.sync && sync(${stateJson()})", null)

    private fun send(action: String? = null) {
        if (prefs().getBoolean("enabled", false) && Settings.canDrawOverlays(this))
            startForegroundService(Intent(this, SmartPanelService::class.java).setAction(action))
    }

    private fun change(key: String, value: Int) {
        val edit = prefs().edit()
        when (key) {
            "enabled" -> {
                val on = value == 1 && Settings.canDrawOverlays(this)
                if (value == 1 && !on) toast("Izinkan overlay dulu")
                edit.putBoolean("enabled", on).apply()
                if (on) send() else stopService(Intent(this, SmartPanelService::class.java))
                refresh()
            }
            "dark" -> edit.putBoolean("light", value == 0).apply()
            "mascot" -> {
                edit.putBoolean("mascot", value == 1).apply()
                send(SmartPanelService.ACTION_APPLY)
            }
            "pet" -> {
                edit.putBoolean("pet", value == 1).apply()
                if (value == 1) prefs().edit().putBoolean("mascot", true).apply()
                send(SmartPanelService.ACTION_APPLY)
                refresh()
            }
            "handle_len", "handle_thick", "panel_w" -> {
                edit.putInt(key, value).apply()
                if (key != "panel_w") send(SmartPanelService.ACTION_APPLY)
            }
        }
    }

    private fun action(key: String) {
        val mine = Uri.parse("package:$packageName")
        when (key) {
            "overlay" -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, mine))
            "battery" -> startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, mine))
            "a11y" -> {
                toast("Pilih Penjaga handle Smart Panel, lalu aktifkan")
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            "gemini", "groq" -> editKey("${key}_key")
            "notif" -> startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
            "shizuku" ->
                if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) toast("Jalankan aplikasi Shizuku dulu")
                else if (Shell.ready()) toast("Shizuku sudah diizinkan") else Shizuku.requestPermission(2)
            "freeform" -> enableFreeform()
            "slot" -> chooseSlot()
            "preview_panel_w" -> send(SmartPanelService.ACTION_SHOW)
            "reset" -> {
                if (!Settings.canDrawOverlays(this)) return toast("Izinkan overlay dulu")
                prefs().edit().putBoolean("enabled", true).apply()
                send(SmartPanelService.ACTION_RESET)
                toast("Handle dipasang ulang")
                refresh()
            }
        }
    }

    private fun enableFreeform() {
        if (!Shell.ready()) return toast("Izinkan Shizuku dulu")
        Thread {
            val a = Shell.run("settings", "put", "global", "enable_freeform_support", "1")
            val b = Shell.run("settings", "put", "global", "force_resizable_activities", "1")
            runOnUiThread {
                if (a && b) prefs().edit().putBoolean("freeform_set", true).apply()
                toast(if (a && b) "Aktif. Restart HP sekali." else "Gagal mengubah setelan")
                refresh()
            }
        }.start()
    }

    private fun chooseSlot() {
        AlertDialog.Builder(this)
            .setTitle("Isi di bawah jam")
            .setSingleChoiceItems(SLOT_NAMES, prefs().getInt("slot", 0)) { dialog, which ->
                prefs().edit().putInt("slot", which).apply()
                dialog.dismiss()
                refresh()
                if (which == 3) editNote()
            }
            .show()
    }

    private fun editKey(name: String) {
        val input = EditText(this).apply {
            setText(prefs().getString(name, ""))
            hint = "Tempel API key"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this).setTitle(if (name == "gemini_key") "Gemini API Key" else "Groq API Key").setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                prefs().edit().putString(name, input.text.toString().trim()).apply()
                refresh()
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun editNote() {
        val input = EditText(this).apply {
            setText(prefs().getString("note", ""))
            hint = "Tulis catatan singkat"
            filters = arrayOf(InputFilter.LengthFilter(60))
        }
        AlertDialog.Builder(this)
            .setTitle("Catatan")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ -> prefs().edit().putString("note", input.text.toString().trim()).apply() }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
