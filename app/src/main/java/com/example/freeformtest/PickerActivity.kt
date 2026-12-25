package com.example.freeformtest

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

class PickerActivity : Activity() {
    private class App(val pkg: String, val label: String, val icon: Drawable)

    private var apps = emptyList<App>()
    private val selected = ArrayList<String>()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.attributes = window.attributes.also { it.blurBehindRadius = 52 }
        setContentView(R.layout.activity_picker)
        selected.addAll(panelApps())

        val adapter = object : BaseAdapter() {
            override fun getCount() = apps.size
            override fun getItem(position: Int): Any = apps[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, old: View?, parent: ViewGroup): View {
                val view = old ?: LayoutInflater.from(parent.context).inflate(R.layout.item_pick, parent, false)
                val app = apps[position]
                val on = app.pkg in selected
                view.findViewById<ImageView>(R.id.icon).setImageDrawable(app.icon)
                view.findViewById<TextView>(R.id.label).text = app.label
                view.findViewById<TextView>(R.id.badge).text = if (on) "✓" else "+"
                view.alpha = if (on) 1f else 0.65f
                return view
            }
        }
        val grid = findViewById<GridView>(R.id.apps)
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            val pkg = apps[position].pkg
            when {
                pkg in selected -> selected.remove(pkg)
                selected.size >= MAX_APPS ->
                    Toast.makeText(this, "Maksimal $MAX_APPS aplikasi", Toast.LENGTH_SHORT).show()
                else -> selected.add(pkg)
            }
            savePanelApps(selected)
            updateCounter()
            adapter.notifyDataSetChanged()
        }
        findViewById<Button>(R.id.btnDone).setOnClickListener {
            if (prefs().getBoolean("enabled", false)) startForegroundService(
                Intent(this, SmartPanelService::class.java).setAction(SmartPanelService.ACTION_SHOW)
            )
            finish()
        }
        updateCounter()

        thread {
            val pm = packageManager
            val list = pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
            ).distinctBy { it.activityInfo.packageName }
                .map { App(it.activityInfo.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm)) }
                .sortedBy { it.label.lowercase() }
            runOnUiThread {
                apps = list
                adapter.notifyDataSetChanged()
            }
        }
    }

    private fun updateCounter() {
        findViewById<TextView>(R.id.counter).text = "Pilih aplikasi (${selected.size}/$MAX_APPS)"
    }
}
