package com.example.freeformtest

import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.sin

/** Kaca sesuai smart-panel-desain.html: isi --bg/--card, garis --edge, kilau, dan pendar aksen. */
class GlassDrawable(
    private val dark: Boolean,
    private val radius: Float,
    private val density: Float,
    private val card: Boolean = false,
    private val liquid: Boolean = false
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
            card && liquid -> if (dark) 0x801E2433.toInt() else 0x80FFFFFF.toInt()
            card -> if (dark) 0xE61E2433.toInt() else 0xC7F1F1F4.toInt()
            else -> ((opacity * 255).toInt() shl 24) or (if (dark) 0x141720 else 0xE2E4EA)
        }
        canvas.drawRoundRect(box, radius, radius, paint)

        paint.color = -1
        // gradasi lembut dari atas, tanpa warna aksen di pinggir
        paint.shader = LinearGradient(
            0f, box.top, 0f, box.bottom,
            when {
                card -> if (dark) 0x0DFFFFFF else 0x38FFFFFF
                else -> if (dark) 0x12FFFFFF else 0x1FFFFFFF
            },
            0x00FFFFFF, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(box, radius, radius, paint)

        if (!dark) {
            // butiran halus seperti kaca buram
            paint.shader = grain
            canvas.drawRoundRect(box, radius, radius, paint)
            paint.shader = null
        }

        if (liquid && !card) bubbles(canvas, box)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        paint.shader = LinearGradient(
            0f, box.top, 0f, box.top + 36 * density,
            if (dark) 0x2EFFFFFF else 0xCCFFFFFF.toInt(), if (dark) 0x17FFFFFF else 0x66FFFFFF, Shader.TileMode.CLAMP
        )
        val half = density / 2
        canvas.drawRoundRect(box.left + half, box.top + half, box.right - half, box.bottom - half, radius, radius, paint)
        paint.shader = null
    }

    private companion object {
        val grain: BitmapShader by lazy {
            val random = java.util.Random(7)
            val pixels = IntArray(96 * 96) {
                val alpha = random.nextInt(11)
                (alpha shl 24) or (if (random.nextBoolean()) 0xFFFFFF else 0x30343C)
            }
            val tile = Bitmap.createBitmap(pixels, 96, 96, Bitmap.Config.ARGB_8888)
            BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
    }

    private val redraw = Runnable { invalidateSelf() }

    /** Gelembung lembut yang naik pelan. */
    private fun bubbles(canvas: Canvas, box: RectF) {
        val t = SystemClock.uptimeMillis() / 1000f
        for (i in 0 until 8) {
            val rise = (t * (0.035f + i % 3 * 0.014f) + i * 0.137f) % 1f
            val r = (4 + i * 5 % 11) * density
            val x = box.left + box.width() * (0.12f + i * 0.31f % 0.76f) + sin(t + i) * 5 * density
            val y = box.bottom - rise * box.height()
            val fade = (sin(rise * PI.toFloat()) * 255).toInt().coerceIn(0, 255)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(fade / 9, 255, 255, 255)
            canvas.drawCircle(x, y, r, paint)
            paint.color = Color.argb(fade * 2 / 3, 255, 255, 255)
            canvas.drawCircle(x - r * 0.35f, y - r * 0.35f, r * 0.16f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            paint.color = Color.argb(fade / 2, 255, 255, 255)
            canvas.drawCircle(x, y, r, paint)
        }
        paint.style = Paint.Style.FILL
        scheduleSelf(redraw, SystemClock.uptimeMillis() + 16)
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
