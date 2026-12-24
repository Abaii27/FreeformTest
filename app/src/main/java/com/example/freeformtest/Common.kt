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

data class Slot(val name: String, val color: Long, val icon: Int, val defaults: List<String>)

val SLOTS = listOf(
    Slot("WhatsApp", 0xFF22C063, R.drawable.ic_wa, listOf("com.whatsapp", "com.whatsapp.w4b")),
    Slot("Pengaturan", 0xFF6B7690, R.drawable.ic_set, listOf("com.android.settings")),
    Slot("Kalkulator", 0xFFFF9430, R.drawable.ic_calc,
        listOf("com.transsion.calculator", "com.google.android.calculator", "com.android.calculator2")),
    Slot("Browser", 0xFF2F80FF, R.drawable.ic_web, listOf("com.android.chrome")),
    Slot("Catatan", 0xFFE8B400, R.drawable.ic_note, listOf("com.transsion.notebook", "com.google.android.keep"))
)

fun Context.slotPackage(i: Int): String? {
    prefs().getString("pkg_$i", null)?.let { return it }
    val list = SLOTS[i].defaults.toMutableList()
    if (i == 3) packageManager.resolveActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), PackageManager.MATCH_DEFAULT_ONLY
    )?.activityInfo?.packageName?.let { list.add(0, it) }
    return list.firstOrNull { packageManager.getLaunchIntentForPackage(it) != null }
}
