package com.tes.freeform

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private var window: View? = null
    private var bubble: View? = null
    private lateinit var windowParams: WindowManager.LayoutParams
    private lateinit var bubbleParams: WindowManager.LayoutParams

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (window == null && bubble == null) showWindow()
        return START_NOT_STICKY
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun params(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    private fun showWindow() {
        val screen = resources.displayMetrics
        val width = dp(260).coerceAtMost(screen.widthPixels)
        val height = dp(200).coerceAtMost(screen.heightPixels)
        windowParams = params(width, height).apply {
            x = (screen.widthPixels - width) / 2
            y = (screen.heightPixels - height) / 2
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            elevation = dp(8).toFloat()
        }

        val bar = LinearLayout(this).apply { setBackgroundColor(Color.rgb(63, 81, 181)) }
        val title = label("Overlay Tes", 14f, Color.WHITE)
        val minimize = label("−", 22f, Color.WHITE).apply { setOnClickListener { minimize() } }
        val close = label("×", 22f, Color.WHITE).apply { setOnClickListener { stopSelf() } }
        bar.addView(title, LinearLayout.LayoutParams(0, dp(40), 1f))
        bar.addView(minimize, dp(44), dp(40))
        bar.addView(close, dp(44), dp(40))
        root.addView(bar)

        val body = FrameLayout(this)
        body.addView(label("Geser bar biru.\nTarik ◢ untuk ubah ukuran.", 14f, Color.DKGRAY), -1, -1)
        val handle = label("◢", 22f, Color.GRAY)
        body.addView(handle, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.END))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        drag(title, root, windowParams)
        resize(handle, root)

        wm.addView(root, windowParams)
        window = root
    }

    private fun minimize() {
        window?.let { wm.removeView(it) }
        window = null

        bubbleParams = params(dp(56), dp(56)).apply {
            x = windowParams.x
            y = windowParams.y
        }
        val icon = label("▣", 26f, Color.WHITE).apply {
            setBackgroundColor(Color.rgb(63, 81, 181))
        }
        drag(icon, icon, bubbleParams) {
            wm.removeView(icon)
            bubble = null
            showWindow()
            windowParams.x = bubbleParams.x
            windowParams.y = bubbleParams.y
            wm.updateViewLayout(window, windowParams)
        }
        wm.addView(icon, bubbleParams)
        bubble = icon
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun drag(
        touch: View,
        target: View,
        p: WindowManager.LayoutParams,
        onTap: (() -> Unit)? = null
    ) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        var moved = false
        touch.setOnTouchListener { _, e ->
            val dx = (e.rawX - downX).toInt()
            val dy = (e.rawY - downY).toInt()
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x
                    startY = p.y
                    downX = e.rawX
                    downY = e.rawY
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved) {
                        p.x = startX + dx
                        p.y = startY + dy
                        wm.updateViewLayout(target, p)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) onTap?.invoke()
            }
            true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun resize(handle: View, target: View) {
        var startW = 0
        var startH = 0
        var downX = 0f
        var downY = 0f
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startW = windowParams.width
                    startH = windowParams.height
                    downX = e.rawX
                    downY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    windowParams.width = (startW + e.rawX - downX).toInt().coerceAtLeast(dp(180))
                    windowParams.height = (startH + e.rawY - downY).toInt().coerceAtLeast(dp(120))
                    wm.updateViewLayout(target, windowParams)
                }
            }
            true
        }
    }

    override fun onDestroy() {
        window?.let { wm.removeView(it) }
        bubble?.let { wm.removeView(it) }
        window = null
        bubble = null
        super.onDestroy()
    }
}

