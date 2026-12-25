package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import com.example.freeformtest.ChibiMascotView.Pose
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Maskot bebas di layar: bisa diangkat, dijatuhkan, lalu jalan-jalan sendiri. */
class PetOverlay(private val context: Context) : Choreographer.FrameCallback {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val width = context.dp(88)
    private val height = width * 144 / 130

    private var box: FrameLayout? = null
    private var mascot: ChibiMascotView? = null
    private lateinit var params: WindowManager.LayoutParams

    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var pose = Pose.FALLING
    private var direction = 1
    private var timer = 0f
    private var duration = 0f
    private var bounced = false
    private var last = 0L
    private var running = false

    private fun screenWidth() = wm.maximumWindowMetrics.bounds.width()
    private fun maxX() = max(0, screenWidth() - width).toFloat()

    /** Posisi y saat kaki menyentuh tepi bawah (di atas tombol navigasi). */
    private fun floorY(): Float {
        val metrics = wm.maximumWindowMetrics
        val nav = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        return max(0f, metrics.bounds.height() - nav - height * 132f / 144f)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(startX: Int, startY: Int) {
        if (box != null) return
        val view = runCatching { ChibiMascotView(context, petMode = true) }.getOrNull() ?: return
        val holder = FrameLayout(context)
        holder.addView(view, FrameLayout.LayoutParams(-1, -1))
        x = startX.toFloat().coerceIn(0f, maxX())
        y = startY.toFloat().coerceIn(0f, floorY())
        params = WindowManager.LayoutParams(
            width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            this.x = this@PetOverlay.x.roundToInt()
            this.y = this@PetOverlay.y.roundToInt()
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }

        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f; var downY = 0f
        var lastX = 0f; var lastY = 0f; var lastT = 0L
        var speedX = 0f; var speedY = 0f
        var held = false
        holder.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    lastX = e.rawX; lastY = e.rawY; lastT = e.eventTime
                    speedX = 0f; speedY = 0f
                    held = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!held && (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop)) {
                        held = true
                        change(Pose.PICKED_UP, 0f)
                    }
                    val dt = (e.eventTime - lastT).coerceAtLeast(1L)
                    speedX = (e.rawX - lastX) / dt * 1000f
                    speedY = (e.rawY - lastY) / dt * 1000f
                    lastX = e.rawX; lastY = e.rawY; lastT = e.eventTime
                    fingerX = e.rawX; fingerY = e.rawY
                    if (held) mascot?.swing(speedX / density)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (held) {
                        // dilempar pelan sesuai gerakan jari terakhir
                        val fresh = e.eventTime - lastT < 90
                        val limit = 900f * density
                        vx = if (fresh) (speedX * 0.5f).coerceIn(-limit, limit) else 0f
                        vy = if (fresh) (speedY * 0.5f).coerceIn(-limit, limit) else 0f
                        bounced = false
                        change(Pose.FALLING, 0f)
                    } else if (e.actionMasked == MotionEvent.ACTION_UP && pose != Pose.FALLING) {
                        change(Pose.HOP, 0.7f)
                    }
                    held = false
                }
            }
            true
        }

        wm.addView(holder, params)
        box = holder
        mascot = view
        vx = 0f
        vy = 0f
        bounced = false
        change(Pose.FALLING, 0f)
        setActive(true)
    }

    private fun change(next: Pose, seconds: Float) {
        pose = next
        timer = 0f
        duration = seconds
        mascot?.setPose(next, direction)
    }

    /** Pilih kegiatan berikutnya secara acak. */
    private fun roam() {
        val roll = Random.nextInt(100)
        when {
            roll < 45 -> {
                direction = if (Random.nextBoolean()) 1 else -1
                change(Pose.ROAM_WALK, 2f + Random.nextFloat() * 3f)
            }
            roll < 60 -> change(Pose.STAND, 1f + Random.nextFloat())
            roll < 70 -> change(Pose.PEEK, 2.2f)
            roll < 80 -> change(Pose.DOZE, 4f + Random.nextFloat() * 2f)
            roll < 92 -> change(Pose.SIT, 3f + Random.nextFloat() * 3f)
            else -> change(Pose.HOP, 0.7f)
        }
    }

    override fun doFrame(now: Long) {
        if (!running) return
        val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
        last = now
        timer += dt
        val floor = floorY()
        when (pose) {
            Pose.PICKED_UP -> {
                // titik pegang di kerah baju
                val k = 1f - exp(-30f * dt)
                x += (fingerX - width / 2f - x) * k
                y += (fingerY - height * 0.55f - y) * k
                x = x.coerceIn(0f, maxX())
                y = y.coerceIn(0f, floor)
            }
            Pose.FALLING -> {
                vy += 2200f * density * dt
                x += vx * dt
                y += vy * dt
                if (x <= 0f || x >= maxX()) {
                    x = x.coerceIn(0f, maxX())
                    vx = -vx * 0.4f
                }
                if (y < 0f) {
                    y = 0f
                    vy = 0f
                }
                if (y >= floor) {
                    y = floor
                    if (!bounced && vy > 700f * density) {
                        bounced = true
                        vy = -vy * 0.2f
                    } else {
                        vx = 0f
                        vy = 0f
                        change(Pose.LANDING, 0.55f)
                    }
                }
            }
            Pose.ROAM_WALK -> {
                x += direction * 38f * density * dt
                if (x <= 0f || x >= maxX()) {
                    x = x.coerceIn(0f, maxX())
                    direction = if (x <= 0f) 1 else -1
                    mascot?.setPose(pose, direction)
                }
                y = floor
                if (timer >= duration) roam()
            }
            Pose.HOP -> {
                y = floor - sin(PI.toFloat() * (timer / duration).coerceAtMost(1f)) * 26f * density
                if (timer >= duration) change(Pose.LANDING, 0.3f)
            }
            else -> {
                y = floor
                if (timer >= duration) {
                    if (pose == Pose.LANDING) change(Pose.STAND, 0.8f) else roam()
                }
            }
        }
        move()
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun move() {
        val view = box ?: return
        val nx = x.roundToInt()
        val ny = y.roundToInt()
        if (nx != params.x || ny != params.y) {
            params.x = nx
            params.y = ny
            runCatching { wm.updateViewLayout(view, params) }
        }
    }

    /** false saat layar mati, supaya hemat baterai. */
    fun setActive(on: Boolean) {
        if (box == null || on == running) return
        running = on
        mascot?.setPlaying(on)
        if (on) {
            last = 0L
            Choreographer.getInstance().postFrameCallback(this)
        } else {
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    /** Rotasi layar: tarik kembali ke dalam batas. */
    fun onScreenChanged() {
        if (box == null) return
        x = x.coerceIn(0f, maxX())
        y = if (pose == Pose.FALLING || pose == Pose.PICKED_UP) y.coerceIn(0f, floorY()) else floorY()
        move()
    }

    fun destroy() {
        setActive(false)
        box?.let { runCatching { wm.removeViewImmediate(it) } }
        box = null
        mascot?.destroy()
        mascot = null
    }
}
