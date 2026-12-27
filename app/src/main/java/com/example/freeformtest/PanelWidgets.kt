package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Path
import android.graphics.LinearGradient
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
class DotClockView(context: Context, color: Int) : View(context) {
    var color = color
        set(value) {
            field = value
            invalidate()
        }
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
        paint.color = color
        // 4 angka x 5 kolom + titik dua 1 kolom + 4 sela
        val cell = minOf(width / 25f, height / 7f)
        var x = (width - cell * 25) / 2
        val top = (height - cell * 7) / 2
        for (c in text) {
            val columns = if (c == ':') 1 else 5
            for (row in 0 until 7) for (col in 0 until columns) {
                val on = if (c == ':') row == 2 || row == 4 else glyphs[c - '0'][row * 5 + col] == '1'
                if (on) canvas.drawCircle(x + (col + 0.5f) * cell, top + (row + 0.5f) * cell, cell * 0.4f, paint)
            }
            x += (columns + 1) * cell
        }
    }
}

/** Kartu musik: gelombang, prev/play/next, dan progress. */
class MusicView(context: Context, color: Int) : View(context) {
    var color = color
        set(value) {
            field = value
            invalidate()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private var controller: MediaController? = null
    private var allowed = false
    private var playing = false
    private var checkedAt = 0L
    /** Dipanggil setiap status putar diperiksa; dipakai untuk memunculkan slider volume. */
    var onPlaying: (Boolean) -> Unit = {}
    private var lastPlayed = 0L
    private val d = resources.displayMetrics.density
    private val poll = object : Runnable {
        override fun run() {
            checkedAt = 0L
            refresh()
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
        playing = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
        val now2 = playing
        post { onPlaying(now2) }
        // tanpa izin kartu tetap tampil supaya bisa diketuk; setelah jeda bertahan 15 detik
        if (playing) lastPlayed = now
        visibility = if (!allowed || playing || (lastPlayed > 0 && now - lastPlayed < 15_000)) VISIBLE else GONE
    }

    override fun onDraw(canvas: Canvas) {
        refresh()
        val w = width.toFloat()
        val dark = android.graphics.Color.red(color) > 128
        val accent = if (dark) 0xFFFF9EA6.toInt() else 0xFF4F9C83.toInt()
        val card = if (dark) 0xE61E2433.toInt() else 0xC7F1F1F4.toInt()
        // warna kartu sama dengan kartu jam, dengan semburat aksen tipis
        paint.color = -1
        paint.shader = LinearGradient(0f, 0f, w * 0.6f, height * 1.4f, blend(accent, card, if (dark) 0.3f else 0.1f), card, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(0f, 0f, w, height.toFloat(), 15 * d, 15 * d, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = if (dark) 0x38FF9EA6 else 0x99FFFFFF.toInt()
        canvas.drawRoundRect(d / 2, d / 2, w - d / 2, height - d / 2, 15 * d, 15 * d, paint)
        paint.style = Paint.Style.FILL

        // kotak gelombang di kiri
        paint.color = accent
        paint.alpha = if (dark) 90 else 56
        canvas.drawRoundRect(7 * d, 11 * d, 39 * d, 43 * d, 10 * d, 10 * d, paint)
        paint.color = accent
        val time = SystemClock.uptimeMillis() / 160.0
        for (i in 0 until 4) {
            val h = if (playing) (5 + 10 * abs(sin(time + i * 1.3))).toFloat() * d else 4 * d
            val x = 14.5f * d + i * 5 * d
            canvas.drawRoundRect(x, 27 * d - h / 2, x + 2.5f * d, 27 * d + h / 2, 2 * d, 2 * d, paint)
        }

        // judul di tengah, tepat di atas tombol
        val left = 45 * d
        val right = w - 6 * d
        val center = (left + right) / 2
        paint.color = color
        paint.textSize = 9 * d
        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        var title = controller?.takeIf { playing }?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: if (allowed) "Tidak ada musik" else "Ketuk: info lagu"
        val fits = paint.breakText(title, true, right - left, null)
        if (fits < title.length) title = title.take(maxOf(0, fits - 1)) + "…"
        canvas.drawText(title, center, 14 * d, paint)
        paint.isFakeBoldText = false
        paint.textAlign = Paint.Align.LEFT

        val step = (right - left) / 3
        val cy = 30 * d
        val middle = left + step * 1.5f
        val half = minOf(15 * d, step / 2)
        paint.color = accent
        canvas.drawRoundRect(middle - half, cy - 10 * d, middle + half, cy + 10 * d, 8 * d, 8 * d, paint)
        paint.color = -1
        if (playing) {
            canvas.drawRoundRect(middle - 4 * d, cy - 4 * d, middle - 1.5f * d, cy + 4 * d, d, d, paint)
            canvas.drawRoundRect(middle + 1.5f * d, cy - 4 * d, middle + 4 * d, cy + 4 * d, d, d, paint)
        } else {
            triangle(canvas, middle - 3 * d, cy, 7 * d)
        }
        paint.color = color
        val previous = left + step * 0.5f
        canvas.drawRect(previous - 4 * d, cy - 3.5f * d, previous - 2.5f * d, cy + 3.5f * d, paint)
        triangle(canvas, previous + 3 * d, cy, -5.5f * d)
        val next = left + step * 2.5f
        triangle(canvas, next - 3 * d, cy, 5.5f * d)
        canvas.drawRect(next + 2.5f * d, cy - 3.5f * d, next + 4 * d, cy + 3.5f * d, paint)

        val duration = controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val state = controller?.playbackState
        if (playing && duration > 0 && state != null) {
            val moved = if (playing) (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed else 0f
            val part = ((state.position + moved) / duration).coerceIn(0f, 1f)
            paint.color = color
            paint.alpha = 40
            canvas.drawRoundRect(left, 45 * d, right, 47.5f * d, 2 * d, 2 * d, paint)
            paint.color = accent
            canvas.drawRoundRect(left, 45 * d, left + (right - left) * part, 47.5f * d, 2 * d, 2 * d, paint)
        }

        if (playing) postInvalidateOnAnimation()
    }

    /** Segitiga play; lebar negatif menghadap ke kiri. */
    private fun triangle(canvas: Canvas, x: Float, y: Float, width: Float) {
        val path = Path()
        path.moveTo(x, y - abs(width) * 0.6f)
        path.lineTo(x + width, y)
        path.lineTo(x, y + abs(width) * 0.6f)
        path.close()
        canvas.drawPath(path, paint)
    }

    private fun blend(top: Int, base: Int, amount: Float): Int {
        fun mix(shift: Int) =
            (((top ushr shift) and 255) * amount + ((base ushr shift) and 255) * (1 - amount)).toInt() shl shift
        return mix(24) or mix(16) or mix(8) or mix(0)
    }

    private fun key(code: Int) {
        val current = controller
        if (current != null && code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (playing) current.transportControls.pause() else current.transportControls.play()
        } else {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        if (current == null) {
            // tidak ada pemutar yang dikenali: tampilan langsung kembali diam
            playing = false
            onPlaying(false)
            invalidate()
        }
        checkedAt = 0L
        postDelayed({ checkedAt = 0L; invalidate() }, 300)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val left = 45 * d
            val step = (width - 6 * d - left) / 3
            if (e.y < 19 * d && !allowed) {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else if (e.x > left) {
                key(
                    when (((e.x - left) / step).toInt()) {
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

/** Slider volume kapsul kaca; hanya tampil saat ada musik. */
class VolumeView(context: Context, color: Int) : View(context) {
    var color = color
        set(value) {
            field = value
            invalidate()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val d = resources.displayMetrics.density
    private var dragging = false
    private var wanted = false
    private var touchedAt = 0L

    init {
        visibility = INVISIBLE
        alpha = 0f
    }

    private var pending = false
    private val appear = Runnable {
        pending = false
        reveal(true)
    }

    fun show(show: Boolean) {
        if (show && !wanted) {
            if (!pending) {
                pending = true
                postDelayed(appear, 200)
            }
            return
        }
        if (!show) {
            removeCallbacks(appear)
            pending = false
        }
        reveal(show)
    }

    private fun reveal(show: Boolean) {
        val next = show || dragging
        if (next == wanted) {
            if (next) invalidate()
            return
        }
        wanted = next
        animate().cancel()
        if (next) visibility = VISIBLE
        animate().alpha(if (next) 1f else 0f).scaleY(if (next) 1f else 0.7f).setDuration(220)
            .withEndAction { if (!wanted) visibility = INVISIBLE }.start()
    }

    private fun maxVolume() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val level = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume()
        val dark = android.graphics.Color.red(color) > 128
        paint.style = Paint.Style.FILL

        val left = w / 2 - 4 * d
        val right = w / 2 + 4 * d
        val top = 10 * d
        val bottom = h - 24 * d
        paint.color = color
        paint.alpha = 45
        canvas.drawRoundRect(left, top, right, bottom, 4 * d, 4 * d, paint)

        // hangat saat volume 65% ke atas
        val hot = level >= 0.65f
        val fill = if (hot) 0xFFFF7A59.toInt() else if (dark) 0xFFFF9EA6.toInt() else 0xFF4F9C83.toInt()
        val y = bottom - (bottom - top) * level
        paint.color = fill
        paint.setShadowLayer(5 * d, 0f, 0f, fill)
        canvas.drawRoundRect(left, y, right, bottom, 4 * d, 4 * d, paint)
        paint.clearShadowLayer()

        // kenop berpendar; saat digeser muncul riak yang melebar
        paint.color = -1
        canvas.drawCircle(w / 2, y, if (dragging) 6 * d else 4.5f * d, paint)
        val since = SystemClock.uptimeMillis() - touchedAt
        if (dragging || since < 450) {
            val wave = (SystemClock.uptimeMillis() % 600) / 600f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * d
            paint.color = fill
            paint.alpha = (150 * (1 - wave)).toInt()
            canvas.drawCircle(w / 2, y, (6 + 8 * wave) * d, paint)
            paint.style = Paint.Style.FILL
            postInvalidateOnAnimation()
        }

        paint.color = color
        paint.textSize = 10 * d
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText((level * 100).toInt().toString(), w / 2, h - 9 * d, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val top = 10 * d
        val bottom = height - 24 * d
        val part = ((bottom - e.y) / (bottom - top)).coerceIn(0f, 1f)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (part * maxVolume() + 0.5f).toInt(), 0)
        dragging = e.actionMasked != MotionEvent.ACTION_UP && e.actionMasked != MotionEvent.ACTION_CANCEL
        scaleX = if (dragging) 1.1f else 1f
        touchedAt = SystemClock.uptimeMillis()
        invalidate()
        return true
    }
}

/** true hanya kalau ada sesi media yang benar-benar STATE_PLAYING (perlu izin akses notifikasi). */
fun Context.musicPlaying(): Boolean = runCatching {
    getSystemService(MediaSessionManager::class.java)
        .getActiveSessions(ComponentName(this, MediaListener::class.java))
        .any { it.playbackState?.state == PlaybackState.STATE_PLAYING }
}.getOrDefault(false)
