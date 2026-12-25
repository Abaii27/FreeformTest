package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.max

/** Kartu hasil tangkap layar: bisa digeser, dibuka, dibagikan, atau dihapus. */
class ScreenshotPreview(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var root: View? = null
    private var uri: Uri? = null
    private val autoClose = Runnable { close() }

    /** Simpan PNG ke galeri. Panggil dari thread latar. */
    fun save(bitmap: Bitmap): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "SmartPanel_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Screenshots")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val target = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        val ok = runCatching {
            resolver.openOutputStream(target)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.getOrDefault(false)
        if (!ok) {
            resolver.delete(target, null, null)
            return null
        }
        resolver.update(target, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return target
    }

    fun saved(target: Uri?) {
        uri = target
        if (target == null) Toast.makeText(context, "Gagal menyimpan tangkapan", Toast.LENGTH_SHORT).show()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(bitmap: Bitmap) {
        close()
        uri = null
        val view = LayoutInflater.from(context).inflate(R.layout.screenshot_preview, FrameLayout(context), false)
        val thumb = view.findViewById<ImageView>(R.id.thumb)
        // gambar kecil supaya kartu muncul seketika
        val small = Bitmap.createScaledBitmap(bitmap, max(1, bitmap.width / 3), max(1, bitmap.height / 3), true)
        thumb.setImageBitmap(small)

        val metrics = context.resources.displayMetrics
        val params = WindowManager.LayoutParams(
            -2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = context.dp(12)
            y = metrics.heightPixels - context.dp(360)
        }

        val mover = WindowMover(wm, view, params)
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0; var startY = 0; var downX = 0f; var downY = 0f; var moved = false
        thumb.setOnTouchListener { _, e ->
            val dx = e.rawX - downX
            val dy = e.rawY - downY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    main.removeCallbacks(autoClose)
                    mover.sync()
                    startX = params.x; startY = params.y; downX = e.rawX; downY = e.rawY; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved) mover.to(startX + dx, startY + dy)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val endX = startX + dx
                    when {
                        !moved && e.actionMasked == MotionEvent.ACTION_UP -> open(Intent.ACTION_VIEW)
                        // dilempar ke luar tepi: tutup kartu (file tetap ada)
                        endX < -view.width * 0.4f || endX > metrics.widthPixels - view.width * 0.6f -> {
                            val out = if (endX < 0) -view.width * 1.5f else metrics.widthPixels.toFloat()
                            mover.to(out, startY + dy, 16f)
                            main.postDelayed({ if (root === view) close() }, 220)
                        }
                        else -> main.postDelayed(autoClose, 3500)
                    }
                }
            }
            true
        }
        view.findViewById<TextView>(R.id.btnClosePreview).setOnClickListener { close() }
        view.findViewById<TextView>(R.id.btnShare).setOnClickListener { open(Intent.ACTION_SEND) }
        view.findViewById<TextView>(R.id.btnDelete).setOnClickListener {
            val target = uri
            if (target == null) {
                Toast.makeText(context, "Masih menyimpan, coba sebentar lagi", Toast.LENGTH_SHORT).show()
            } else {
                context.contentResolver.delete(target, null, null)
                Toast.makeText(context, "Tangkapan dihapus", Toast.LENGTH_SHORT).show()
                close()
            }
        }

        wm.addView(view, params)
        root = view
        view.alpha = 0f
        view.scaleX = 1.15f
        view.scaleY = 1.15f
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
        main.postDelayed(autoClose, 3500)
    }

    private fun open(action: String) {
        val target = uri ?: return
        val intent = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (action == Intent.ACTION_SEND) {
            intent.type = "image/png"
            intent.putExtra(Intent.EXTRA_STREAM, target)
            intent.clipData = ClipData.newRawUri("", target)
        } else {
            intent.setDataAndType(target, "image/png")
        }
        val launch = if (action == Intent.ACTION_SEND) Intent.createChooser(intent, "Bagikan") else intent
        runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        close()
    }

    fun close() {
        main.removeCallbacks(autoClose)
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }
}
