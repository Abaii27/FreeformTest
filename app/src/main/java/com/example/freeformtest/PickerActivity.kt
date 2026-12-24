package com.example.freeformtest

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle

class PickerActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val names = SLOTS.mapIndexed { i, x -> "Kotak ${i + 1} (${x.name})" }.toTypedArray()
        dialog("Ganti kotak mana?", names) { pick(it) }
    }

    private fun pick(slot: Int) {
        val apps = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
            .sortedBy { it.first.lowercase() }
        val items = (listOf("Kembalikan bawaan") + apps.map { it.first }).toTypedArray()
        dialog("Pilih aplikasi", items) {
            val e = prefs().edit()
            if (it == 0) e.remove("pkg_$slot") else e.putString("pkg_$slot", apps[it - 1].second)
            e.apply()
            finish()
        }
    }

    private fun dialog(title: String, items: Array<String>, pick: (Int) -> Unit) {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title).setItems(items) { _, i -> pick(i) }
            .setOnCancelListener { finish() }.show()
    }
}
