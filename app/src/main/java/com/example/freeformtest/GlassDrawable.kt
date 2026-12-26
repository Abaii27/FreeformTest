package com.example.freeformtest

import android.graphics.*
import android.graphics.drawable.Drawable

/** Kaca sesuai smart-panel-desain.html: isi --bg/--card, garis --edge, kilau, dan pendar aksen. */
class GlassDrawable(
    private val dark: Boolean,
    private val radius: Float,
    private val density: Float,
    private val card: Boolean = false
) : Drawable() {
    /** 0..1, hanya untuk kaca panel. */
    var opacity = 0.9f
        set(value) {
            field = value
            invalidateSelf()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val box = RectF(bounds)
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = when {
            card -> if (dark) 0xE61E2433.toInt() else 0xB8FFFFFF.toInt()
            else -> ((opacity * 255).toInt() shl 24) or (if (dark) 0x141720 else 0xF4F7FB)
        }
        canvas.drawRoundRect(box, radius, radius, paint)

        paint.color = -1
        // gradasi lembut dari atas, tanpa warna aksen di pinggir
        paint.shader = LinearGradient(
            0f, box.top, 0f, box.bottom,
            when {
                card -> if (dark) 0x0DFFFFFF else 0x66FFFFFF
                else -> if (dark) 0x12FFFFFF else 0x40FFFFFF
            },
            0x00FFFFFF, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(box, radius, radius, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        paint.shader = LinearGradient(
            0f, box.top, 0f, box.top + 36 * density,
            if (dark) 0x2EFFFFFF else -1, if (dark) 0x17FFFFFF else 0x99FFFFFF.toInt(), Shader.TileMode.CLAMP
        )
        val half = density / 2
        canvas.drawRoundRect(box.left + half, box.top + half, box.right - half, box.bottom - half, radius, radius, paint)
        paint.shader = null
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, radius)
        outline.alpha = if (dark) 0.4f else 0.28f
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
