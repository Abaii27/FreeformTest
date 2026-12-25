package com.example.freeformtest

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import rikka.shizuku.Shizuku

fun Context.prefs() = getSharedPreferences("panel", Context.MODE_PRIVATE)
fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

object Shell {
    fun ready() = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Keluaran biner perintah (untuk screencap). Jalankan di thread latar. */
    fun bytes(vararg cmd: String): ByteArray? = runCatching {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf(*cmd), null, null) as Process
        val data = p.inputStream.readBytes()
        if (p.waitFor() == 0 && data.isNotEmpty()) data else null
    }.getOrNull()

    /** Jalankan di thread latar. true = exit code 0. */
    fun run(vararg cmd: String): Boolean = runCatching {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf(*cmd), null, null) as Process
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        p.waitFor() == 0 && !(out + err).contains("Error:")
    }.getOrDefault(false)
}

const val MAX_APPS = 20

private val DEFAULT_APPS = listOf(
    listOf("com.whatsapp", "com.whatsapp.w4b"),
    listOf("com.android.settings"),
    listOf("com.transsion.calculator", "com.google.android.calculator", "com.android.calculator2"),
    listOf("com.android.chrome"),
    listOf("com.transsion.notebook", "com.google.android.keep")
)

private fun Context.installed(pkg: String) = packageManager.getLaunchIntentForPackage(pkg) != null

/** Aplikasi di panel, berurutan. Pertama kali: ambil dari slot lama atau bawaan. */
fun Context.panelApps(): List<String> {
    val saved = prefs().getString("apps", null)
    if (saved != null) return saved.split("\n").filter { it.isNotEmpty() && installed(it) }
    return DEFAULT_APPS.mapIndexedNotNull { i, options ->
        prefs().getString("pkg_$i", null) ?: options.firstOrNull { installed(it) }
    }.distinct()
}

fun Context.savePanelApps(apps: List<String>) {
    prefs().edit().putString("apps", apps.take(MAX_APPS).joinToString("\n")).apply()
}

// ukuran yang bisa diatur di halaman pengaturan (dalam dp)
fun Context.handleLength() = prefs().getInt("handle_len", 56)
fun Context.handleThickness() = prefs().getInt("handle_thick", 4)
fun Context.panelWidth() = prefs().getInt("panel_w", 156)
fun Context.handleWindowWidth() = dp(maxOf(26, handleThickness() + 18))
fun Context.handleWindowHeight() = dp(handleLength() + 40)

val SLOT_NAMES = arrayOf("Kosong", "Status baterai", "Tanggal lengkap", "Catatan singkat")
