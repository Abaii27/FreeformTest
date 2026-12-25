package com.example.freeformtest

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/** Panel yang bisa digeser ke kanan untuk ditutup. */
class SwipeLayout(c: Context, a: AttributeSet?) : LinearLayout(c, a) {
    var onClose: () -> Unit = {}
    private var x0 = 0f
    private var y0 = 0f
    private val slop = ViewConfiguration.get(c).scaledTouchSlop

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { x0 = e.rawX; y0 = e.rawY }
        val dx = abs(e.rawX - x0)
        return e.actionMasked == MotionEvent.ACTION_MOVE &&
                dx > slop && dx > abs(e.rawY - y0)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val dx = e.rawX - x0
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> translationX = dx
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (abs(dx) > context.dp(70)) onClose()
                else animate().translationX(0f).setDuration(250).start()
            }
        }
        return true
    }
}
