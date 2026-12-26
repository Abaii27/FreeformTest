package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.media.AudioManager
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient

/** Momi (terang) / Nova (gelap) di balik kartu jam, diambil langsung dari file desain. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class BuddyView(context: Context, private var dark: Boolean, private var cardWidthDp: Float) : WebView(context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var loaded = false
    private var sent = ""
    private val poll = object : Runnable {
        override fun run() {
            push()
            postDelayed(this, 120) // cepat, supaya reaksi volume langsung terasa
        }
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                loaded = true
                wake()
            }
        }
        loadUrl("file:///android_asset/buddy.html")
    }

    private fun js(code: String) {
        if (loaded) evaluateJavascript(code, null)
    }

    private fun push() {
        val level = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 /
            audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val next = "buddy.state($dark,${context.musicPlaying()},$level)"
        // kirim hanya kalau berubah
        if (loaded && next != sent) {
            sent = next
            js(next)
        }
    }

    /** Turun bersembunyi di balik kartu jam. */
    fun hide() = js("buddy.show(false)")

    /** Ganti tema tanpa memuat ulang maskot. */
    fun setTheme(isDark: Boolean) {
        dark = isDark
        push()
    }

    fun update(isDark: Boolean, width: Float) {
        dark = isDark
        cardWidthDp = width
    }

    /** Pasang di posisi, lalu naik dari balik kartu. */
    private fun wake() {
        if (!isAttachedToWindow) return
        js("buddy.fit(${cardWidthDp * 0.1f},${cardWidthDp * 0.6f},$cardWidthDp)")
        js("peek=0;peekV=0;buddy.show(true)")
        push()
    }

    // tidak dihancurkan saat panel ditutup: dipakai ulang supaya terbuka tanpa jeda
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        onResume()
        post(poll)
        postDelayed({ wake() }, 30)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(poll)
        onPause()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent) = false
}

/** Gambar tema lama yang tersapu ombak ke bawah, memperlihatkan tema baru. */
@SuppressLint("ViewConstructor")
class WaveCover(context: Context, private val old: Bitmap) : View(context) {
    private val path = Path()
    var progress = 0f
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val wave = w * 0.2f
        val y = -wave + (height + 2 * wave) * progress
        path.rewind()
        path.moveTo(0f, y)
        path.cubicTo(w * 0.22f, y - wave, w * 0.36f, y + wave, w * 0.56f, y)
        path.cubicTo(w * 0.72f, y - wave * 0.6f, w * 0.86f, y - wave * 0.4f, w, y)
        path.lineTo(w, height.toFloat())
        path.lineTo(0f, height.toFloat())
        path.close()
        canvas.clipPath(path)
        canvas.drawBitmap(old, 0f, 0f, null)
    }
}
