package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Maskot Clock Buddy: SVG + animasi di WebView transparan yang tidak menerima sentuhan.
 * petMode = true: hanya karakternya, untuk jendela Free Roam.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class ChibiMascotView(context: Context, private val petMode: Boolean = false) : WebView(context) {

    enum class Pose { PICKED_UP, FALLING, LANDING, ROAM_WALK, STAND, PEEK, DOZE, SIT, HOP }

    private var loaded = false
    private var pose = Pose.STAND
    private var direction = 1

    /** true: maskot sedang di luar panel, yang tampil hanya ikon tombolnya. */
    var away = false
        set(value) {
            field = value
            js("window.setAway && setAway($value)")
        }

    init {
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        setBackgroundColor(Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                loaded = true
                if (petMode) {
                    js("enterPet()")
                    js("pet('${pose.name}',$direction)")
                } else {
                    js("setAway($away)")
                }
                setPlaying(isAttachedToWindow)
            }
        }
        loadUrl("file:///android_asset/clock_buddy.html")
    }

    fun toggle() = js("window.toggle && toggle()")

    fun setPose(value: Pose, dir: Int) {
        if (value == pose && dir == direction) return
        pose = value
        direction = dir
        js("window.pet && pet('${value.name}',$dir)")
    }

    fun swing(speed: Float) = js("window.petSwing && petSwing(${speed.toInt()})")

    fun setPlaying(on: Boolean) = js("window.setRunning && setRunning($on)")

    private fun js(code: String) {
        if (loaded) evaluateJavascript(code, null)
    }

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
