package com.example.freeformtest

import android.view.Choreographer
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** Menggerakkan jendela overlay secara halus: posisi mengejar target tiap frame. */
class WindowMover(
    private val wm: WindowManager,
    private val view: View,
    private val params: WindowManager.LayoutParams
) : Choreographer.FrameCallback {
    private var x = 0f
    private var y = 0f
    private var tx = 0f
    private var ty = 0f
    private var speed = 28f
    private var last = 0L
    private var running = false

    /** Mulai dari posisi jendela saat ini. */
    fun sync() {
        x = params.x.toFloat(); y = params.y.toFloat(); tx = x; ty = y
    }

    fun to(newX: Float, newY: Float, rate: Float = 28f) {
        tx = newX; ty = newY; speed = rate
        if (!running) {
            running = true
            last = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun doFrame(now: Long) {
        if (!view.isAttachedToWindow) { running = false; return }
        val dt = if (last == 0L) 0.016f else (now - last) / 1_000_000_000f
        last = now
        val k = 1f - exp(-speed * dt)
        x += (tx - x) * k
        y += (ty - y) * k
        if (abs(tx - x) < 0.5f && abs(ty - y) < 0.5f) {
            x = tx; y = ty; running = false
        }
        params.x = x.roundToInt()
        params.y = y.roundToInt()
        wm.updateViewLayout(view, params)
        if (running) Choreographer.getInstance().postFrameCallback(this)
    }
}
