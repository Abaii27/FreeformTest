package com.example.freeformtest

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.widget.EditText
import android.widget.SeekBar
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    // Kurva yang sama dengan FastOutSlowInInterpolator, tanpa pustaka tambahan
    private val ease = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private var firstDraw = true

    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }
    private val onBinder = Shizuku.OnBinderReceivedListener { refresh() }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        setContentView(R.layout.activity_main)

        row(R.id.rowPanel) {
            val on = !prefs().getBoolean("enabled", false)
            if (on && !Settings.canDrawOverlays(this)) return@row toast("Izinkan overlay dulu")
            prefs().edit().putBoolean("enabled", on).apply()
            val svc = Intent(this, SmartPanelService::class.java)
            if (on) startForegroundService(svc) else stopService(svc)
        }
        row(R.id.rowGlass) { prefs().edit().putBoolean("light", !prefs().getBoolean("light", true)).apply() }
        row(R.id.rowOverlay) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        row(R.id.rowNotif) {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        row(R.id.rowBattery) {
            if (batteryIgnored()) toast("Sudah diizinkan")
            else startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        row(R.id.rowShizuku) {
            if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) toast("Jalankan aplikasi Shizuku dulu")
            else if (Shell.ready()) toast("Shizuku sudah diizinkan") else Shizuku.requestPermission(2)
        }
        row(R.id.rowFreeform) {
            if (!Shell.ready()) return@row toast("Izinkan Shizuku dulu")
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

        row(R.id.rowSlot) { chooseSlot() }
        row(R.id.rowRestart) {
            if (!Settings.canDrawOverlays(this)) return@row toast("Izinkan overlay dulu")
            prefs().edit().putBoolean("enabled", true).apply()
            startForegroundService(
                Intent(this, SmartPanelService::class.java).setAction(SmartPanelService.ACTION_RESET)
            )
            toast("Handle dipasang ulang")
        }
        row(R.id.rowMascot) {
            prefs().edit().putBoolean("mascot", !prefs().getBoolean("mascot", true)).apply()
            send(SmartPanelService.ACTION_APPLY)
        }
        row(R.id.rowPet) {
            if (!prefs().getBoolean("enabled", false)) return@row toast("Nyalakan Smart Panel dulu")
            val on = !prefs().getBoolean("pet", false)
            // mode main butuh maskotnya dinyalakan
            prefs().edit().putBoolean("pet", on).apply()
            if (on) prefs().edit().putBoolean("mascot", true).apply()
            send(SmartPanelService.ACTION_APPLY)
        }
        slider(R.id.seekLen, R.id.valLen, "handle_len", handleLength(), SmartPanelService.ACTION_APPLY)
        slider(R.id.seekThick, R.id.valThick, "handle_thick", handleThickness(), SmartPanelService.ACTION_APPLY)
        // lebar panel: dilepas -> panel ditampilkan sebagai pratinjau
        slider(R.id.seekWidth, R.id.valWidth, "panel_w", panelWidth(), SmartPanelService.ACTION_SHOW)

        Shizuku.addRequestPermissionResultListener(onPermission)
        Shizuku.addBinderReceivedListener(onBinder)
        if (s == null) enter()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (prefs().getBoolean("enabled", false) && Settings.canDrawOverlays(this))
            startForegroundService(Intent(this, SmartPanelService::class.java))
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(onPermission)
        Shizuku.removeBinderReceivedListener(onBinder)
        super.onDestroy()
    }

    private fun slider(seekId: Int, valueId: Int, key: String, current: Int, action: String) {
        val value = findViewById<TextView>(valueId)
        val bar = findViewById<SeekBar>(seekId)
        value.text = "$current dp"
        bar.progress = current
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seek: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                prefs().edit().putInt(key, progress).apply()
                value.text = "$progress dp"
                if (action == SmartPanelService.ACTION_APPLY) send(action)
            }
            override fun onStartTrackingTouch(seek: SeekBar) {}
            override fun onStopTrackingTouch(seek: SeekBar) = send(action)
        })
    }

    private fun send(action: String) {
        if (prefs().getBoolean("enabled", false) && Settings.canDrawOverlays(this))
            startForegroundService(Intent(this, SmartPanelService::class.java).setAction(action))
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

    /** Baris bisa ditekan, mengecil halus ke 0.96 lalu kembali. */
    @SuppressLint("ClickableViewAccessibility")
    private fun row(id: Int, action: () -> Unit) {
        val view = findViewById<View>(id)
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.96f).scaleY(0.96f).setStartDelay(0)
                        .setInterpolator(ease).setDuration(110).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setStartDelay(0)
                        .setInterpolator(OvershootInterpolator(2f)).setDuration(260).start()
            }
            false
        }
        view.setOnClickListener { action(); refresh() }
    }

    /** Animasi masuk: tiap bagian muncul dan naik sedikit, bergantian. */
    private fun enter() {
        val content = findViewById<ViewGroup>(R.id.content)
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            child.alpha = 0f
            child.translationY = dp(18).toFloat()
            child.animate().alpha(1f).translationY(0f).setStartDelay(i * 60L)
                .setDuration(320).setInterpolator(ease).withLayer().start()
        }
    }

    private fun batteryIgnored() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun freeformOn() = runCatching {
        Settings.Global.getInt(contentResolver, "enable_freeform_support", 0) == 1
    }.getOrElse { prefs().getBoolean("freeform_set", false) }

    private fun refresh() {
        val enabled = prefs().getBoolean("enabled", false)
        toggle(R.id.swPanel, enabled)
        toggle(R.id.swGlass, !prefs().getBoolean("light", true))
        badge(enabled)
        toggle(R.id.swMascot, prefs().getBoolean("mascot", true))
        toggle(R.id.swPet, prefs().getBoolean("pet", false) && prefs().getBoolean("mascot", true))
        findViewById<TextView>(R.id.valSlot).text = SLOT_NAMES[prefs().getInt("slot", 0).coerceIn(0, SLOT_NAMES.size - 1)]
        status(R.id.dotOverlay, R.id.stateOverlay, Settings.canDrawOverlays(this))
        status(R.id.dotShizuku, R.id.stateShizuku, Shell.ready())
        status(R.id.dotBattery, R.id.stateBattery, batteryIgnored())
        status(R.id.dotFreeform, R.id.stateFreeform, freeformOn())
        status(
            R.id.dotNotif, R.id.stateNotif,
            getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        )
        firstDraw = false
    }

    private fun toggle(id: Int, on: Boolean) {
        val view = findViewById<Switch>(id)
        view.isChecked = on
        if (firstDraw) view.jumpDrawablesToCurrentState()
    }

    private fun status(dotId: Int, textId: Int, on: Boolean) {
        findViewById<View>(dotId).animate().alpha(if (on) 1f else 0f).setDuration(260).setInterpolator(ease).start()
        val label = findViewById<TextView>(textId)
        val value = if (on) "Aktif" else "Mati"
        if (label.text.toString() == value) return
        label.text = value
        label.alpha = 0f
        label.animate().alpha(1f).setDuration(260).start()
    }

    private fun badge(on: Boolean) {
        val view = findViewById<TextView>(R.id.badge)
        val value = if (on) "Aktif" else "Nonaktif"
        if (view.text.toString() == value) return
        view.text = value
        view.setBackgroundResource(if (on) R.drawable.badge_on else R.drawable.badge_off)
        view.setTextColor(getColor(if (on) R.color.ui_on else R.color.ui_sub))
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(260).start()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
