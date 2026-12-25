package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient

/** Maskot Clock Buddy: SVG + animasi asli di WebView transparan yang tidak menerima sentuhan. */
@SuppressLint("SetJavaScriptEnabled")
class ChibiMascotView(context: Context) : WebView(context) {

    init {
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        setBackgroundColor(Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) = setPlaying(isAttachedToWindow)
        }
        loadUrl("file:///android_asset/clock_buddy.html")
    }

    fun toggle() = evaluateJavascript("window.toggle && toggle()", null)

    private fun setPlaying(on: Boolean) = evaluateJavascript("window.setRunning && setRunning($on)", null)

    // panel ditutup -> animasi berhenti supaya hemat baterai
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        onResume()
        setPlaying(true)
    }

    override fun onDetachedFromWindow() {
        setPlaying(false)
        onPause()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent) = false
}
