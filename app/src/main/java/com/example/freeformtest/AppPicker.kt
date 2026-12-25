package com.example.freeformtest

import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Pemilih aplikasi sebagai overlay (tanpa membuka Activity), jadi langsung muncul. */
class AppPicker(private val context: Context, private val onDone: () -> Unit) {
    private class App(val info: ResolveInfo, val label: String) {
        val pkg: String = info.activityInfo.packageName
    }

    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val iconWorker = Executors.newFixedThreadPool(3)
    private val icons = ConcurrentHashMap<String, Drawable>()
    private val loading = HashSet<String>()
    private var apps = emptyList<App>()
    private var error: String? = null
    private var root: View? = null
    private val selected = ArrayList<String>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = apps.size
        override fun getItem(position: Int): Any = apps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val view = old ?: LayoutInflater.from(parent.context).inflate(R.layout.item_pick, parent, false)
            val app = apps[position]
            val on = app.pkg in selected
            val icon = view.findViewById<ImageView>(R.id.icon)
            icon.setImageDrawable(icons[app.pkg])
            if (icons[app.pkg] == null) loadIcon(app)
            view.findViewById<TextView>(R.id.label).text = app.label
            view.findViewById<TextView>(R.id.badge).text = if (on) "✓" else "+"
            view.alpha = if (on) 1f else 0.65f
            return view
        }
    }

    init {
        reload() // daftar disiapkan sejak service menyala
    }

    private fun reload() {
        worker.execute {
            try {
                val pm = context.packageManager
                val list = pm.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
                ).distinctBy { it.activityInfo.packageName }
                    .map {
                        val label = runCatching { it.loadLabel(pm).toString() }
                            .getOrDefault(it.activityInfo.packageName)
                        App(it, label)
                    }
                    .sortedBy { it.label.lowercase() }
                main.post {
                    apps = list
                    error = null
                    refresh()
                }
            } catch (e: Exception) {
                main.post {
                    error = e.message
                    refresh()
                }
            }
        }
    }

    /** Ikon dimuat satu per satu hanya untuk yang terlihat. */
    private fun loadIcon(app: App) {
        if (!loading.add(app.pkg)) return
        iconWorker.execute {
            val drawable = runCatching { app.info.loadIcon(context.packageManager) }
                .getOrDefault(context.packageManager.defaultActivityIcon)
            icons[app.pkg] = drawable
            main.post { adapter.notifyDataSetChanged() }
        }
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        val view = root ?: return
        view.findViewById<TextView>(R.id.counter).text = when {
            error != null -> "Gagal memuat: $error"
            apps.isEmpty() -> "Memuat aplikasi..."
            else -> "Pilih aplikasi (${selected.size}/$MAX_APPS)"
        }
    }

    fun show() {
        if (root != null) return
        selected.clear()
        selected.addAll(context.panelApps())
        val themed = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault)
        val view = LayoutInflater.from(themed).inflate(R.layout.activity_picker, null)
        view.setPadding(context.dp(16), context.dp(40), context.dp(16), context.dp(16))

        val grid = view.findViewById<GridView>(R.id.apps)
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            val pkg = apps[position].pkg
            when {
                pkg in selected -> selected.remove(pkg)
                selected.size >= MAX_APPS ->
                    Toast.makeText(context, "Maksimal $MAX_APPS aplikasi", Toast.LENGTH_SHORT).show()
                else -> selected.add(pkg)
            }
            context.savePanelApps(selected)
            refresh()
        }
        view.findViewById<Button>(R.id.btnDone).setOnClickListener {
            close()
            onDone()
        }

        val blur = wm.isCrossWindowBlurEnabled
        val params = WindowManager.LayoutParams(
            -1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                if (blur) WindowManager.LayoutParams.FLAG_BLUR_BEHIND else 0,
            PixelFormat.TRANSLUCENT
        )
        if (blur) params.blurBehindRadius = 52
        wm.addView(view, params)
        root = view
        refresh()
        reload() // ambil aplikasi yang baru dipasang
    }

    fun close() {
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }
}
