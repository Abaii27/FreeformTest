package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

/** Kartu hasil rekaman: putar, bagikan, hapus, atau tutup (video tetap tersimpan). */
class VideoPreview(private val context: Context, private val onClosed: () -> Unit) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var root: View? = null

    val showing get() = root != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(video: Uri) {
        remove()
        val view = LayoutInflater.from(context).inflate(R.layout.video_preview, FrameLayout(context), false)
        val thumb = view.findViewById<ImageView>(R.id.videoThumb)

        val screen = wm.maximumWindowMetrics.bounds
        val params = WindowManager.LayoutParams(
            -2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            // pojok kiri bawah
            gravity = Gravity.BOTTOM or Gravity.LEFT
            x = context.dp(12)
            y = context.dp(56)
        }

        // geser kartu dari gambar; ketuk untuk memutar
        val mover = WindowMover(wm, view, params)
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0; var startY = 0; var downX = 0f; var downY = 0f; var moved = false
        thumb.setOnTouchListener { v, e ->
            val dx = e.rawX - downX
            val dy = e.rawY - downY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mover.sync()
                    startX = params.x; startY = params.y; downX = e.rawX; downY = e.rawY; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    // gravity BOTTOM: nilai y bertambah ke arah atas
                    if (moved) mover.to(
                        (startX + dx).coerceIn(0f, max(0, screen.width() - view.width).toFloat()),
                        (startY - dy).coerceIn(0f, max(0, screen.height() - view.height).toFloat())
                    )
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick()
            }
            true
        }
        thumb.setOnClickListener { play(video) }
        view.findViewById<View>(R.id.btnCloseVideo).setOnClickListener { close() }
        view.findViewById<View>(R.id.btnShareVideo).setOnClickListener { share(video) }
        view.findViewById<View>(R.id.btnDeleteVideo).setOnClickListener { delete(video) }

        wm.addView(view, params)
        root = view
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(180).start()
        loadThumbnail(video, view)
    }

    private fun loadThumbnail(video: Uri, view: View) {
        thread {
            var frame: Bitmap? = null
            var millis = 0L
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, video)
                millis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                frame = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 480)
            } catch (e: Exception) {
                // tanpa gambar pun tombolnya tetap bisa dipakai
            } finally {
                runCatching { retriever.release() }
            }
            main.post {
                if (root !== view) return@post
                val seconds = millis / 1000
                view.findViewById<TextView>(R.id.videoDuration).text =
                    "%02d:%02d".format(seconds / 60, seconds % 60)
                val image = frame ?: return@post
                view.findViewById<ImageView>(R.id.videoThumb).setImageBitmap(image)
                // video landscape: kotaknya dibuat melebar
                if (image.width > image.height) {
                    val box = view.findViewById<View>(R.id.videoFrame)
                    box.layoutParams = box.layoutParams.also {
                        it.width = context.dp(200)
                        it.height = context.dp(112)
                    }
                    val actions = view.findViewById<View>(R.id.videoActions)
                    actions.layoutParams = actions.layoutParams.also { it.width = context.dp(200) }
                }
            }
        }
    }

    private fun play(video: Uri) = launch(
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(video, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    )

    private fun share(video: Uri) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, video)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri("", video)
        launch(Intent.createChooser(send, "Bagikan rekaman"))
    }

    private fun launch(intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onSuccess { close() }
            .onFailure { toast("Tidak ada aplikasi yang bisa membukanya") }
    }

    private fun delete(video: Uri) {
        val deleted = runCatching { context.contentResolver.delete(video, null, null) > 0 }.getOrDefault(false)
        toast(if (deleted) "Rekaman dihapus" else "Gagal menghapus rekaman")
        close()
    }

    private fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    /** Singkirkan kartu tanpa memberi tahu pemiliknya. */
    fun remove() {
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }

    fun close() {
        if (root == null) return
        remove()
        onClosed()
    }
}
