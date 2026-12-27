package com.example.freeformtest

import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** Gelembung cair: mengejar target seperti pegas dan meregang sesuai kecepatan. */
class LensSpring(private val lens: View) : Choreographer.FrameCallback {
    private var x = 0f
    private var y = 0f
    private var tx = 0f
    private var ty = 0f
    private var vx = 0f
    private var vy = 0f
    private var last = 0L
    private var running = false

    fun show(newX: Float, newY: Float) {
        x = newX; y = newY; vx = 0f; vy = 0f
        lens.animate().cancel()
        lens.alpha = 0f
        lens.animate().alpha(1f).setStartDelay(0).setDuration(120).start()
        moveTo(newX, newY)
    }

    fun moveTo(newX: Float, newY: Float) {
        tx = newX; ty = newY
        if (!running) {
            running = true
            last = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Ikuti jari; membatalkan pemudaran yang sedang berjalan. */
    fun follow(newX: Float, newY: Float) {
        lens.animate().cancel()
        lens.alpha = 1f
        moveTo(newX, newY)
    }

    fun hide() {
        lens.animate().cancel()
        lens.animate().alpha(0f).setStartDelay(250).setDuration(220)
            .withEndAction { lens.animate().startDelay = 0 }.start()
    }

    override fun doFrame(now: Long) {
        if (!lens.isAttachedToWindow) { running = false; return }
        val dt = if (last == 0L) 0.016f else min((now - last) / 1_000_000_000f, 0.032f)
        last = now
        vx += ((tx - x) * 320f - vx * 24f) * dt
        vy += ((ty - y) * 320f - vy * 24f) * dt
        x += vx * dt
        y += vy * dt
        val density = lens.resources.displayMetrics.density
        val stretch = min(0.22f, hypot(vx, vy) / density / 2600f)
        lens.translationX = x
        lens.translationY = y
        lens.scaleX = 1f + stretch
        lens.scaleY = 1f - stretch * 0.6f
        if (abs(tx - x) + abs(ty - y) < 0.5f && abs(vx) + abs(vy) < 5f) {
            running = false
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
}
