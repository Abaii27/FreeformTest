package com.example.freeformtest

import android.graphics.*
import android.graphics.drawable.Drawable

/** Kaca sesuai smart-panel-desain.html: isi --bg/--card, garis --edge, kilau, dan pendar aksen. */
class GlassDrawable(
    private val dark: Boolean,
    private val radius: Float,
    private val density: Float,
    private val card: Boolean = false,
    private val liquid: Boolean = false,
    private val rimOnly: Boolean = false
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
        if (rimOnly) {
            liquidLayers(canvas, box)
            return
        }
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = when {
            card && liquid -> if (dark) 0x99181A20.toInt() else 0x80FFFFFF.toInt()
            card -> if (dark) 0xE61E2433.toInt() else 0xC7F1F1F4.toInt()
            else -> ((opacity * 255).toInt() shl 24) or (if (dark) (if (liquid) 0x111216 else 0x141720) else 0xE2E4EA)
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

        if (liquid) {
            liquidLayers(canvas, box)
            return
        }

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

    /** Kaca lengkung: kilau, bayangan dalam, tepi membias, dan rim spekular. */
    private fun liquidLayers(canvas: Canvas, box: RectF) {
        val d = density
        val shape = Path().apply { addRoundRect(box, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(shape)
        if (!rimOnly) {
            paint.style = Paint.Style.FILL
            paint.color = -1
            paint.shader = LinearGradient(
                box.left, box.top, box.right, box.bottom,
                if (dark) intArrayOf(0x1CFFFFFF, 0x04FFFFFF, 0x00000000, 0x12FFFFFF)
                else intArrayOf(0x52FFFFFF, 0x0AFFFFFF, 0x00FFFFFF, 0x30FFFFFF),
                floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(box, paint)
            paint.shader = null
        }
        paint.style = Paint.Style.STROKE
        // bayangan dalam di bawah-kanan dan cahaya dalam di atas-kiri (ketebalan kaca)
        paint.strokeWidth = 8 * d
        paint.maskFilter = BlurMaskFilter(6 * d, BlurMaskFilter.Blur.NORMAL)
        paint.color = if (dark) 0x66000000 else 0x52000000
        canvas.drawRoundRect(box.left - 3 * d, box.top - 3 * d, box.right, box.bottom, radius, radius, paint)
        paint.color = if (dark) 0x1CFFFFFF else 0x66FFFFFF
        canvas.drawRoundRect(box.left, box.top, box.right + 3 * d, box.bottom + 3 * d, radius, radius, paint)
        paint.maskFilter = null
        // pembiasan warna tipis di dekat tepi
        paint.strokeWidth = 1.5f * d
        for ((inset, color) in listOf(
            2.6f to if (dark) 0x1766E0FF else 0x3366E0FF, 4.2f to if (dark) 0x14FF7AC8 else 0x2EFF7AC8)) {
            val i = inset * d
            paint.color = color
            canvas.drawRoundRect(box.left + i, box.top + i, box.right - i, box.bottom - i, radius - i, radius - i, paint)
        }
        canvas.restore()
        // rim spekular: terang di sudut kiri-atas dan kanan-bawah
        paint.strokeWidth = 1.4f * d
        paint.color = -1
        paint.shader = LinearGradient(
            box.left, box.top, box.right, box.bottom,
            if (dark) intArrayOf(0x73FFFFFF, 0x1AFFFFFF, 0x0FFFFFFF, 0x4DFFFFFF)
            else intArrayOf(-1, 0x33FFFFFF, 0x1FFFFFFF, 0xE6FFFFFF.toInt()),
            floatArrayOf(0f, 0.28f, 0.68f, 1f), Shader.TileMode.CLAMP
        )
        val half = 0.7f * d
        canvas.drawRoundRect(box.left + half, box.top + half, box.right - half, box.bottom - half, radius, radius, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL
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
