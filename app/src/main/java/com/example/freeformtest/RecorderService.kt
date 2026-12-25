package com.example.freeformtest

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.max

/** Perekam layar (video saja): H.264, MP4, target 60 FPS, 14 Mbps. */
class RecorderService : Service() {

    companion object {
        const val ACTION_STOP = "stop"
        @Volatile var recording = false
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var recorder: MediaRecorder? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var file: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var capsule: View? = null
    private var capsuleParams: WindowManager.LayoutParams? = null
    // kartu pratinjau; service tetap hidup selama kartunya tampil
    private val videoPreview by lazy { VideoPreview(this) { if (!recording) stopSelf() } }
    private var paused = false
    private var elapsed = 0L      // durasi sebelum jeda terakhir
    private var resumedAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            val view = capsule ?: return
            val total = (elapsed + if (paused) 0L else SystemClock.elapsedRealtime() - resumedAt) / 1000
            view.findViewById<TextView>(R.id.timer).text = "%02d:%02d".format(total / 60, total % 60)
            val dot = view.findViewById<View>(R.id.dot)
            dot.alpha = if (!paused && dot.alpha == 1f) 0.3f else 1f
            main.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRecording()
            return START_NOT_STICKY
        }
        if (recording) return START_NOT_STICKY
        videoPreview.remove() // jangan sampai kartu lama ikut terekam (tanpa stopSelf)

        // Wajib jadi foreground service SEBELUM mengambil MediaProjection
        startForeground(2, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            start(intent?.getIntExtra("code", 0) ?: 0, data)
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal merekam: ${e.message}", Toast.LENGTH_LONG).show()
            release(false)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("record", "Perekam Layar", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, RecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "record")
            .setSmallIcon(R.drawable.ic_rec)
            .setContentTitle("Merekam layar")
            .setContentText("Ketuk untuk berhenti")
            .setContentIntent(stop)
            .setOngoing(true)
            .build()
    }

    private fun start(code: Int, data: Intent) {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "SmartPanel_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ScreenRecords")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("tidak bisa membuat file video")
        val fd = contentResolver.openFileDescriptor(uri!!, "w") ?: error("tidak bisa membuka file video")
        file = fd

        // Resolusi layar, sisi terpanjang maksimal 1920, kelipatan 8 untuk encoder
        val bounds = wm.maximumWindowMetrics.bounds
        val scale = minOf(1f, 1920f / max(bounds.width(), bounds.height()))
        val width = (bounds.width() * scale).toInt() / 8 * 8
        val height = (bounds.height() * scale).toInt() / 8 * 8

        val media = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else {
            @Suppress("DEPRECATION") MediaRecorder()
        }
        recorder = media
        media.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        media.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        media.setOutputFile(fd.fileDescriptor)
        media.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        media.setVideoSize(width, height)
        media.setVideoFrameRate(60)
        media.setVideoEncodingBitRate(14_000_000)
        media.setOnErrorListener { _, _, _ -> main.post { stopRecording() } }
        media.prepare()

        val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            ?: error("izin rekam ditolak")
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // abaikan callback dari sesi yang sudah kita hentikan sendiri
                if (projection === mp) stopRecording()
            }
        }, main)
        display = mp.createVirtualDisplay(
            "SmartPanelRecorder", width, height, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, media.surface, null, null
        )
        media.start()

        recording = true
        paused = false
        elapsed = 0L
        resumedAt = SystemClock.elapsedRealtime()
        showCapsule()
    }

    private fun togglePause() {
        val media = recorder ?: return
        val now = SystemClock.elapsedRealtime()
        if (paused) {
            media.resume()
            resumedAt = now
        } else {
            media.pause()
            elapsed += now - resumedAt
        }
        paused = !paused
        capsule?.findViewById<TextView>(R.id.btnPause)?.text = if (paused) "▶" else "❚❚"
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showCapsule() {
        val view = LayoutInflater.from(this).inflate(R.layout.record_overlay, FrameLayout(this), false)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, dp(44),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = dp(16)
            y = dp(64)
        }

        val mover = WindowMover(wm, view, params)
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0; var startY = 0; var downX = 0f; var downY = 0f; var moved = false
        // Dipasang juga di tombol, supaya kapsul bisa digeser dari bagian mana saja
        val drag = View.OnTouchListener { v, e ->
            val dx = e.rawX - downX
            val dy = e.rawY - downY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mover.sync()
                    startX = params.x; startY = params.y; downX = e.rawX; downY = e.rawY; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved) {
                        val screen = resources.displayMetrics
                        mover.to(
                            (startX + dx).coerceIn(0f, max(0, screen.widthPixels - view.width).toFloat()),
                            (startY + dy).coerceIn(0f, max(0, screen.heightPixels - view.height).toFloat())
                        )
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick()
            }
            true
        }
        val pause = view.findViewById<View>(R.id.btnPause)
        val stop = view.findViewById<View>(R.id.btnStop)
        pause.setOnClickListener { togglePause() }
        stop.setOnClickListener { stopRecording() }
        listOf(view, pause, stop).forEach { it.setOnTouchListener(drag) }

        wm.addView(view, params)
        capsule = view
        capsuleParams = params
        main.post(tick)
    }

    private fun stopRecording() {
        if (!recording) {
            if (!videoPreview.showing) stopSelf()
            return
        }
        recording = false
        var saved = runCatching { recorder?.stop() }.isSuccess
        val video = uri
        saved = runCatching { release(saved) }.isSuccess && saved
        stopForeground(STOP_FOREGROUND_REMOVE)

        if (saved && video != null) {
            val shown = runCatching { videoPreview.show(video) }.isSuccess
            if (!shown) {
                toast("Tersimpan di Movies/ScreenRecords")
                stopSelf()
            }
        } else {
            toast("Rekaman gagal disimpan")
            stopSelf()
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // rotasi: kapsul jangan sampai tertinggal di luar layar
        val view = capsule ?: return
        val params = capsuleParams ?: return
        val screen = wm.maximumWindowMetrics.bounds
        params.x = params.x.coerceIn(0, max(0, screen.width() - view.width))
        params.y = params.y.coerceIn(0, max(0, screen.height() - view.height))
        wm.updateViewLayout(view, params)
    }

    private fun release(saved: Boolean) {
        recording = false
        main.removeCallbacks(tick)
        capsule?.let { runCatching { wm.removeView(it) } }
        capsule = null
        capsuleParams = null
        display?.release()
        display = null
        runCatching { recorder?.release() }
        recorder = null
        runCatching { projection?.stop() }
        projection = null
        runCatching { file?.close() }
        file = null
        uri?.let {
            if (saved) contentResolver.update(
                it, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null
            ) else contentResolver.delete(it, null, null)
        }
        uri = null
    }

    override fun onDestroy() {
        if (recording) stopRecording()
        videoPreview.remove()
        super.onDestroy()
    }
}
