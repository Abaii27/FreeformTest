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
    private val accent = if (dark) 0xFF9EA6 else 0x4F9C83

    private fun tint(alpha: Int) = (alpha shl 24) or accent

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
        if (!card) {
            // kilau miring di bagian atas
            paint.shader = LinearGradient(
                box.left, box.top, box.left + box.width() * 0.34f, box.top + box.height() * 0.28f,
                if (dark) 0x24FFFFFF else 0x59FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(box, radius, radius, paint)
            // pendar aksen dari bawah
            paint.shader = LinearGradient(
                0f, box.bottom - 50 * density, 0f, box.bottom,
                tint(0), tint(if (dark) 0x24 else 0x29), Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(box, radius, radius, paint)
        }
        paint.shader = null

        // pendar tipis di tepi dalam
        paint.style = Paint.Style.STROKE
        for (i in 1..4) {
            paint.strokeWidth = i * 2.5f * density
            paint.color = tint(if (card) 8 else 10)
            val inset = paint.strokeWidth / 2
            canvas.drawRoundRect(
                box.left + inset, box.top + inset, box.right - inset, box.bottom - inset,
                radius - inset, radius - inset, paint
            )
        }
        // garis --edge, lebih terang di atas
        paint.strokeWidth = density
        paint.color = -1
        paint.shader = LinearGradient(
            0f, box.top, 0f, box.top + 40 * density,
            if (dark) 0x40FFFFFF else -1, if (dark) 0x26FFFFFF else 0x99FFFFFF.toInt(), Shader.TileMode.CLAMP
        )
        val half = density / 2
        canvas.drawRoundRect(box.left + half, box.top + half, box.right - half, box.bottom - half, radius, radius, paint)
        paint.shader = null
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, radius)
        outline.alpha = if (dark) 0.65f else 0.45f
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
