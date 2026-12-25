package com.example.freeformtest

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/** Panel terkunci di tempat; hanya bisa digeser ke arah tepi untuk ditutup. */
class SwipeLayout(c: Context, a: AttributeSet?) : LinearLayout(c, a) {
    var onClose: () -> Unit = {}
    var edgeLeft = false
    private var x0 = 0f
    private var y0 = 0f
    private val slop = ViewConfiguration.get(c).scaledTouchSlop

    /** Jarak geser menuju tepi (0 kalau ke arah lain). */
    private fun outward(dx: Float) = if (edgeLeft) maxOf(-dx, 0f) else maxOf(dx, 0f)

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { x0 = e.rawX; y0 = e.rawY }
        val out = outward(e.rawX - x0)
        return e.actionMasked == MotionEvent.ACTION_MOVE && out > slop && out > abs(e.rawY - y0)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { x0 = e.rawX; y0 = e.rawY }
        val out = outward(e.rawX - x0)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> translationX = if (edgeLeft) -out else out
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (out > context.dp(70)) onClose()
                else {
                    animate().translationX(0f).setDuration(250).start()
                    if (e.actionMasked == MotionEvent.ACTION_UP && out == 0f) performClick()
                }
            }
        }
        return true
    }
}
