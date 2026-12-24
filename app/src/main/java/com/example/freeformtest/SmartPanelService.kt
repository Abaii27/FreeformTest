package com.example.freeformtest

import android.animation.ValueAnimator
import android.app.*
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.*
import android.view.*
import android.view.animation.PathInterpolator
import android.widget.*
import kotlin.math.abs

class SmartPanelService : Service() {
    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var handle: View? = null
    private var root: FrameLayout? = null
    private val spring = PathInterpolator(0.34f, 1.5f, 0.5f, 1f)
    private val virtualWindow by lazy { VirtualWindow(this) }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("panel", "Smart Panel", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "panel").setSmallIcon(R.drawable.ic_float)
            .setContentTitle("Smart Panel aktif").setContentIntent(open).setOngoing(true).build())
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (!android.provider.Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        if (handle == null) addHandle()
        return START_STICKY
    }

    private fun params(w: Int, h: Int, extra: Int = 0) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or extra,
        PixelFormat.TRANSLUCENT)

    private fun screenH() = resources.displayMetrics.heightPixels

    private fun addHandle() {
        val v = LayoutInflater.from(this).inflate(R.layout.handle, FrameLayout(this), false)
        val lp = params(dp(28), dp(110)).apply {
            gravity = Gravity.TOP or Gravity.END
            y = (screenH() * prefs().getFloat("handle_y", 0.35f)).toInt()
        }
        // Cegah gestur back merebut sentuhan di area pegangan
        v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
        }
        var x0 = 0f; var y0 = 0f; var startY = 0; var mode = 0 // 1 tarik, 2 pindah
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        v.setOnTouchListener { _, e ->
            val dx = e.rawX - x0; val dy = e.rawY - y0
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; startY = lp.y; mode = 0 }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                        mode = if (abs(dy) > abs(dx)) 2 else 1
                        if (mode == 1) showPanel()
                    }
                    if (mode == 2) {
                        lp.y = (startY + dy.toInt()).coerceIn(0, screenH() - dp(110))
                        wm.updateViewLayout(v, lp)
                    }
                    if (mode == 1) panel()?.translationX = (dp(250) + dx).coerceAtLeast(-dp(14).toFloat())
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> when {
                    mode == 2 -> prefs().edit().putFloat("handle_y", lp.y / screenH().toFloat()).apply()
                    mode == 1 -> if (dx < -dp(50) && e.actionMasked == MotionEvent.ACTION_UP) settle() else hidePanel()
                    e.actionMasked == MotionEvent.ACTION_UP -> { showPanel(); settle() }
                }
            }
            true
        }
        wm.addView(v, lp)
        handle = v
    }

    private fun panel(): SwipeLayout? = root?.findViewById(R.id.panel)

    private fun showPanel() {
        if (root != null) return
        val r = LayoutInflater.from(this).inflate(R.layout.panel, FrameLayout(this), false) as FrameLayout
        val blur = wm.isCrossWindowBlurEnabled
        val light = prefs().getBoolean("light", false)
        val fg = if (light) 0xFF141A2E.toInt() else -1
        val rim = (if (light) 0xF2FFFFFFL else 0x80FFFFFFL).toInt()
        val chip = (if (light) 0x8CFFFFFFL else 0x2BFFFFFFL).toInt()
        // Gradasi kaca; lebih pekat kalau ROM tidak mendukung blur
        val (g1, g2) = when {
            blur && light -> 0xCCFFFFFFL to 0x73FFFFFFL
            blur -> 0x52FFFFFFL to 0x14FFFFFFL
            light -> 0xFAFFFFFFL to 0xF0E9ECF8L
            else -> 0xF2514A7CL to 0xEE1F1A45L
        }
        val p = r.findViewById<SwipeLayout>(R.id.panel)
        p.background = box(28, rim, *intArrayOf(g1.toInt(), g2.toInt(), g2.toInt(), g1.toInt()))
        p.elevation = dp(12).toFloat()
        p.onClose = { hidePanel() }
        p.isClickable = true
        (p.layoutParams as FrameLayout.LayoutParams).topMargin =
            if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) (screenH() * 0.2f).toInt() else dp(8)
        r.findViewById<TextView>(R.id.title).setTextColor(fg)
        r.findViewById<TextView>(R.id.subtitle).setTextColor(fg)
        r.findViewById<View>(R.id.line).setBackgroundColor(rim and 0x80FFFFFF.toInt())
        fillGrid(r.findViewById(R.id.grid), fg)

        val floating = r.findViewById<LinearLayout>(R.id.btnFloat)
        fun style(v: LinearLayout, on: Boolean) {
            val c = if (on) -1 else fg
            v.background = RippleDrawable(ColorStateList.valueOf(0x55FFFFFF),
                box(18, rim, if (on) 0xD95B7CFF.toInt() else chip), null)
            (v.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(c)
            (v.getChildAt(1) as TextView).setTextColor(c)
            press(v)
        }
        style(floating, prefs().getBoolean("float", true