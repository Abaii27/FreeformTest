package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView

/** Jendela mengambang berisi WebView ringan untuk tautan dari AI. */
class WebWindow(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var root: View? = null
    private var web: WebView? = null
    val isOpen get() = root != null

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    fun open(url: String) {
        if (!url.startsWith("http")) return
        web?.let { it.loadUrl(url); return }
        val screen = wm.maximumWindowMetrics.bounds
        val landscape = screen.width() > screen.height()
        val params = WindowManager.LayoutParams(
            (screen.width() * if (landscape) 0.45f else 0.9f).toInt(),
            (screen.height() * if (landscape) 0.85f else 0.45f).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = (screen.width() - width) / 2
            y = (screen.height() - height) / 2
        }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF2141720.toInt())
        }
        val bar = TextView(context).apply {
            text = "  ⠿ Peta / Wiki                                                   ✕  "
            setTextColor(-1)
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            maxLines = 1
        }
        var sx = 0; var sy = 0; var dx = 0f; var dy = 0f
        bar.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = params.x; sy = params.y; dx = e.rawX; dy = e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    params.x = sx + (e.rawX - dx).toInt()
                    params.y = sy + (e.rawY - dy).toInt()
                    wm.updateViewLayout(view, params)
                }
                MotionEvent.ACTION_UP ->
                    if (e.x > v.width - context.dp(48) && kotlin.math.abs(e.rawX - dx) < 20) close()
            }
            true
        }
        val page = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            webViewClient = WebViewClient()
            loadUrl(url)
        }
        view.addView(bar, LinearLayout.LayoutParams(-1, context.dp(34)))
        view.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        wm.addView(view, params)
        root = view
        web = page
    }

    fun close() {
        root?.let { runCatching { wm.removeView(it) } }
        web?.destroy()
        web = null
        root = null
    }
}
