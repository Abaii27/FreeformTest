package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sin

/** Jam digital dot-matrix (angka 5x7 titik). */
class DotClockView(context: Context, private val color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val format = SimpleDateFormat("HH:mm", Locale.US)
    private val glyphs = arrayOf(
        "01110100011001110101110011000101110", "00100011000010000100001000010001110",
        "01110100010000100010001000100011111", "11111000100010000010000011000101110",
        "00010001100101010010111110001000010", "11111100001111000001000011000101110",
        "00110010001000011110100011000101110", "11111000010001000100010000100001000",
        "01110100011000101110100011000101110", "01110100011000101111000010001001100"
    ).map { it.replace(" ", "") }
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 1000)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val text = format.format(Date())
        // 4 angka x 5 kolom + titik dua 1 kolom + 4 sela
        val cell = minOf(width / 25f, height / 7f)
        var x = (width - cell * 25) / 2
        val top = (height - cell * 7) / 2
        for (c in text) {
            val columns = if (c == ':') 1 else 5
            for (row in 0 until 7) for (col in 0 until columns) {
                val on = if (c == ':') row == 2 || row == 4 else glyphs[c - '0'][row * 5 + col] == '1'
                paint.color = color
                paint.alpha = if (on) 255 else 28
                canvas.drawCircle(x + (col + 0.5f) * cell, top + (row + 0.5f) * cell, cell * 0.4f, paint)
            }
            x += (columns + 1) * cell
        }
    }
}

/** Kartu musik: gelombang, prev/play/next, progress, dan volume vertikal saat musik diputar. */
class MusicView(context: Context, private val color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private var controller: MediaController? = null
    private var allowed = false
    private var playing = false
    private var checkedAt = 0L
    private var draggingVolume = false
    private val d = resources.displayMetrics.density
    private val poll = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 700)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(poll)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(poll)
        super.onDetachedFromWindow()
    }

    private fun refresh() {
        val now = SystemClock.elapsedRealtime()
        if (now - checkedAt < 500) return
        checkedAt = now
        // tanpa izin akses notifikasi: tombol tetap jalan, progress tidak tampil
        val list = runCatching {
            sessions.getActiveSessions(ComponentName(context, MediaListener::class.java))
        }.getOrNull()
        allowed = list != null
        controller = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list?.firstOrNull()
        playing = if (controller != null) controller?.playbackState?.state == PlaybackState.STATE_PLAYING
            else audio.isMusicActive
    }

    private fun volume() = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
        audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    private val showVolume get() = playing || draggingVolume
    private fun contentWidth() = width - if (showVolume) 18 * d else 0f

    override fun onDraw(canvas: Canvas) {
        refresh()
        val w = contentWidth()
        paint.color = color
        paint.alpha = 30
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 16 * d, 16 * d, paint)

        paint.alpha = 255
        paint.textSize = 9 * d
        val title = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: if (allowed) "Tidak ada musik" else "Ketuk: izinkan info lagu"
        canvas.drawText(title, 0, paint.breakText(title, true, w - 16 * d, null), 8 * d, 14 * d, paint)

        // gelombang di kiri
        val time = SystemClock.uptimeMillis() / 160.0
        for (i in 0 until 5) {
            val h = if (playing) (5 + 9 * abs(sin(time + i * 1.3))).toFloat() * d else 4 * d
            val x = 9 * d + i * 5 * d
            canvas.drawRoundRect(x, 34 * d - h / 2, x + 3 * d, 34 * d + h / 2, 2 * d, 2 * d, paint)
        }

        // kontrol di kanan
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 13 * d
        val step = (w - 40 * d) / 3
        listOf("⏮", if (playing) "⏸" else "▶", "⏭").forEachIndexed { i, icon ->
            canvas.drawText(icon, 36 * d + step * (i + 0.5f), 39 * d, paint)
        }
        paint.textAlign = Paint.Align.LEFT

        val duration = controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val state = controller?.playbackState
        if (duration > 0 && state != null) {
            val moved = if (playing) (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed else 0f
            val part = ((state.position + moved) / duration).coerceIn(0f, 1f)
            paint.alpha = 60
            canvas.drawRoundRect(8 * d, 50 * d, w - 8 * d, 53 * d, 2 * d, 2 * d, paint)
            paint.alpha = 255
            canvas.drawRoundRect(8 * d, 50 * d, 8 * d + (w - 16 * d) * part, 53 * d, 2 * d, 2 * d, paint)
        }

        if (showVolume) {
            val level = volume()
            val left = width - 14 * d
            val top = 8 * d
            val bottom = height - 8 * d
            paint.alpha = 60
            canvas.drawRoundRect(left, top, left + 7 * d, bottom, 4 * d, 4 * d, paint)
            paint.alpha = 255
            // kilau hangat saat volume 65% ke atas
            if (level >= 0.65f) {
                paint.color = 0xFFFF8A65.toInt()
                paint.setShadowLayer((5 + 3 * abs(sin(time / 4))).toFloat() * d, 0f, 0f, paint.color)
            }
            canvas.drawRoundRect(left, bottom - (bottom - top) * level, left + 7 * d, bottom, 4 * d, 4 * d, paint)
            paint.clearShadowLayer()
        }
        if (playing) postInvalidateOnAnimation()
    }

    private fun key(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        checkedAt = 0L
        postDelayed({ checkedAt = 0L; invalidate() }, 300)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            draggingVolume = showVolume && e.x > contentWidth() - 4 * d
            // jangan sampai geser-tutup panel mengambil sentuhan volume
            if (draggingVolume) parent.requestDisallowInterceptTouchEvent(true)
        }
        if (draggingVolume) {
            val part = ((height - 8 * d - e.y) / (height - 16 * d)).coerceIn(0f, 1f)
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (part * max + 0.5f).toInt(), 0)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                draggingVolume = false
            }
            invalidate()
        } else if (e.actionMasked == MotionEvent.ACTION_UP) {
            val step = (contentWidth() - 40 * d) / 3
            if (e.y < 22 * d && !allowed) {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else if (e.x > 36 * d) {
                key(
                    when (((e.x - 36 * d) / step).toInt()) {
                        0 -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                        1 -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        else -> KeyEvent.KEYCODE_MEDIA_NEXT
                    }
                )
            }
        }
        return true
    }
}
