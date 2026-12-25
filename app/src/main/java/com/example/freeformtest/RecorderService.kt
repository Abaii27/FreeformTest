package com.example.freeformtest

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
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

/**
 * Perekam layar: H.264 + AAC, MP4, target 60 FPS, 14 Mbps.
 * Kontrol ada di notifikasi supaya tidak ikut terekam.
 */
class RecorderService : Service() {

    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_PAUSE = "pause"
        const val ACTION_CAPSULE = "capsule"
        @Volatile var isPaused = false
        private const val CHANNEL = "record_controls"
        @Volatile var recording = false
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var encoder: ScreenEncoder? = null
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
        if (intent?.action == ACTION_PAUSE) {
            if (recording) togglePause() else stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CAPSULE) {
            if (!recording) stopSelf()
            else if (prefs().getBoolean("capsule", false)) { if (capsule == null) showCapsule() }
            else hideCapsule()
            return START_NOT_STICKY
        }
        if (recording) return START_NOT_STICKY
        videoPreview.remove() // jangan sampai kartu lama ikut terekam (tanpa stopSelf)

        // Wajib jadi foreground service SEBELUM mengambil MediaProjection
        goForeground()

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

    private fun goForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Kontrol Perekam", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            startForeground(2, notification(), types)
        } catch (e: SecurityException) {
            startForeground(2, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        }
    }

    /** false kalau notifikasi aplikasi dimatikan pengguna. */
    private fun notificationsVisible(): Boolean {
        val manager = getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun currentMillis() =
        elapsed + if (paused || !recording) 0L else SystemClock.elapsedRealtime() - resumedAt

    private fun action(label: String, name: String, request: Int): Notification.Action {
        val intent = PendingIntent.getService(
            this, request, Intent(this, RecorderService::class.java).setAction(name),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_rec), label, intent).build()
    }

    private fun notification(): Notification {
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_rec)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (!recording) return builder.setContentTitle("Menyiapkan rekaman").build()

        val total = currentMillis() / 1000
        val sound = when (encoder?.audioMode) {
            ScreenEncoder.Audio.INTERNAL -> "Suara internal"
            ScreenEncoder.Audio.MIC -> "Suara mikrofon"
            else -> "Tanpa suara"
        }
        if (paused) {
            builder.setContentTitle("Dijeda " + "%02d:%02d".format(total / 60, total % 60)).setShowWhen(false)
        } else {
            // timer berjalan sendiri di notifikasi
            builder.setContentTitle("Merekam layar")
                .setWhen(System.currentTimeMillis() - currentMillis())
                .setShowWhen(true)
                .setUsesChronometer(true)
        }
        return builder.setContentText(sound)
            .addAction(action(if (paused) "Lanjutkan" else "Jeda", ACTION_PAUSE, 1))
            .addAction(action("Stop", ACTION_STOP, 2))
            .build()
    }

    private fun updateNotification() =
        getSystemService(NotificationManager::class.java).notify(2, notification())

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

        val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            ?: error("izin rekam ditolak")
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // abaikan callback dari sesi yang sudah kita hentikan sendiri
                if (projection === mp) stopRecording()
            }
        }, main)
        // Resolusi layar; kalau encoder menolak, coba yang lebih kecil
        val bounds = wm.maximumWindowMetrics.bounds
        var failure: Exception? = null
        var size = Pair(0, 0)
        for (limit in intArrayOf(1920, 1280)) {
            val scale = minOf(1f, limit.toFloat() / max(bounds.width(), bounds.height()))
            size = Pair(
                (bounds.width() * scale).toInt() / 8 * 8,
                (bounds.height() * scale).toInt() / 8 * 8
            )
            try {
                encoder = ScreenEncoder(this, fd.fileDescriptor, size.first, size.second, mp) {
                    main.post { stopRecording() }
                }
                break
            } catch (e: Exception) {
                failure = e
            }
        }
        val media = encoder ?: throw failure ?: IllegalStateException("encoder tidak tersedia")
        media.start()
        display = mp.createVirtualDisplay(
            "SmartPanelRecorder", size.first, size.second, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, media.surface, null, null
        )

        recording = true
        paused = false
        isPaused = false
        elapsed = 0L
        resumedAt = SystemClock.elapsedRealtime()
        if (notificationsVisible()) updateNotification()
        else toast("Notifikasi mati: kontrol ada di Smart Panel")
        if (prefs().getBoolean("capsule", false)) showCapsule()
    }

    private fun togglePause() {
        val media = encoder ?: return
        val now = SystemClock.elapsedRealtime()
        if (paused) {
            media.resume()
            resumedAt = now
            // paksa satu frame baru walau layar sedang diam
            display?.let {
                it.setSurface(null)
                it.setSurface(media.surface)
            }
        } else {
            media.pause()
            elapsed += now - resumedAt
        }
        paused = !paused
        isPaused = paused
        capsule?.findViewById<TextView>(R.id.btnPause)?.text = if (paused) "▶" else "❚❚"
        if (notificationsVisible()) updateNotification()
    }

    private fun hideCapsule() {
        main.removeCallbacks(tick)
        capsule?.let { runCatching { wm.removeView(it) } }
        capsule = null
        capsuleParams = null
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

        if (paused) view.findViewById<TextView>(R.id.btnPause).text = "▶"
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
        display?.setSurface(null)
        var saved = encoder?.stop() == true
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
        isPaused = false
        main.removeCallbacks(tick)
        capsule?.let { runCatching { wm.removeView(it) } }
        capsule = null
        capsuleParams = null
        display?.release()
        display = null
        encoder?.release()
        encoder = null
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
