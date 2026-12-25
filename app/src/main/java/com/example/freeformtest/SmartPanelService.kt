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
    private var handleLp: WindowManager.LayoutParams? = null
    private var dock: View? = null
    private var dockLp: WindowManager.LayoutParams? = null
    private var dockMover: WindowMover? = null
    private var root: FrameLayout? = null
    private val spring = PathInterpolator(0.34f, 1.5f, 0.5f, 1f)
    private val virtualWindow by lazy { VirtualWindow(this) }
private var isRecording = false
    private var recordPath = ""
private fun isLeft() = prefs().getBoolean("panel_left", false)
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
val lp = params(dp(16), dp(80)).apply {
            gravity = Gravity.TOP or if (isLeft()) Gravity.START else Gravity.END
            y = (screenH() * prefs().getFloat("handle_y", 0.35f)).toInt()
        }
        // Cegah gestur back merebut sentuhan di area pegangan
        v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
        }
        placeCapsule(v, isLeft())
        var x0 = 0f; var y0 = 0f; var startY = 0
        var mode = 0 // 1 tarik buka, 2 geser naik-turun, 3 pindah bebas
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val longPress = Runnable {
            if (mode == 0 && v.isAttachedToWindow) {
                mode = 3
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                v.alpha = 0f
                dockStart(x0, y0)
            }
        }
        v.setOnTouchListener { _, e ->
            val dx = e.rawX - x0; val dy = e.rawY - y0
            val maxY = screenH() - dp(80)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; startY = lp.y; mode = 0
                    main.postDelayed(longPress, 300)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                        main.removeCallbacks(longPress)
                        mode = if (abs(dy) > abs(dx)) 2 else 1
                        if (mode == 1) showPanel()
                    }
                    if (mode == 2) {
                        lp.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        wm.updateViewLayout(v, lp)
                    }
                    if (mode == 3) dockMove(e.rawX, e.rawY)
                    if (mode == 1) panel()?.translationX = if (isLeft()) (-dp(250) + dx).coerceAtMost(dp(14).toFloat()) else (dp(250) + dx).coerceAtLeast(-dp(14).toFloat())
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    when (mode) {
                        1 -> if (up && (if (isLeft()) dx > dp(50) else dx < -dp(50))) settle() else hidePanel()
                        2 -> prefs().edit().putFloat("handle_y", lp.y / screenH().toFloat()).apply()
                        3 -> {
                            v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                            dockEnd(e.rawX, e.rawY)
                        }
                        else -> if (up) { showPanel(); settle() }
                    }
                }
            }
            true
        }
        wm.addView(v, lp)
        handle = v
        handleLp = lp
    }

    private fun placeCapsule(v: View, left: Boolean) {
        val capsule = (v as FrameLayout).getChildAt(0)
        val clp = capsule.layoutParams as FrameLayout.LayoutParams
        clp.gravity = Gravity.CENTER_VERTICAL or if (left) Gravity.LEFT else Gravity.RIGHT
        clp.leftMargin = dp(2); clp.rightMargin = dp(2)
        clp.marginStart = dp(2); clp.marginEnd = dp(2)
        capsule.layoutParams = clp
    }

    private fun dockStart(rawX: Float, rawY: Float) {
        removeDock()
        val card = FrameLayout(this).apply {
            background = box(16, 0x40FFFFFF, 0xF23C3C40.toInt())
            addView(View(context).apply { background = box(2, 0, 0x99FFFFFF.toInt()) },
                FrameLayout.LayoutParams(dp(20), dp(3), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                    .apply { topMargin = dp(8) })
            scaleX = 0.6f; scaleY = 0.6f; alpha = 0f
        }
        val lp = params(dp(44), dp(104), WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = rawX.toInt() - dp(22)
            y = rawY.toInt() - dp(12)
        }
        wm.addView(card, lp)
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start()
        dock = card; dockLp = lp
        dockMover = WindowMover(wm, card, lp).apply { sync() }
    }

    private fun dockMove(rawX: Float, rawY: Float) {
        dockMover?.to(rawX - dp(22), (rawY - dp(12)).coerceAtLeast(0f))
    }

    /** Lepas: kapsul meluncur ke tepi terdekat lalu berubah jadi pegangan. */
    private fun dockEnd(rawX: Float, rawY: Float) {
        val screenW = resources.displayMetrics.widthPixels
        val left = rawX < screenW / 2
        val targetY = (rawY - dp(12)).coerceIn(0f, (screenH() - dp(104)).toFloat())
        val card = dock ?: return
        dockMover?.to(if (left) 0f else (screenW - dp(44)).toFloat(), targetY, 18f)
        card.animate().scaleX(0.2f).alpha(0f).setStartDelay(160).setDuration(160).start()
        val oldPanel = root
        root = null
        main.postDelayed({
            if (dock === card) removeDock()
            oldPanel?.let { runCatching { wm.removeView(it) } }
            val v = handle ?: return@postDelayed
            val lp = handleLp ?: return@postDelayed
            lp.gravity = Gravity.TOP or if (left) Gravity.LEFT else Gravity.RIGHT
            lp.x = 0
            lp.y = (targetY.toInt() + dp(12)).coerceIn(0, screenH() - dp(80))
            placeCapsule(v, left)
            wm.updateViewLayout(v, lp)
            v.animate().alpha(1f).setDuration(150).start()
            prefs().edit().putBoolean("panel_left", left)
                .putFloat("handle_y", lp.y / screenH().toFloat()).apply()
        }, 330)
    }

    private fun removeDock() {
        dock?.let { runCatching { wm.removeView(it) } }
        dock = null; dockLp = null; dockMover = null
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
val plp = p.layoutParams as FrameLayout.LayoutParams
        plp.gravity = (if (isLeft()) Gravity.START else Gravity.END) or Gravity.TOP
        if (isLeft()) { plp.marginStart = dp(0); plp.marginEnd = 0 } else { plp.marginEnd = dp(0); plp.marginStart = 0 }
        plp.topMargin = if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) (screenH() * 0.2f).toInt() else dp(8)
        p.layoutParams = plp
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
        style(floating, prefs().getBoolean("float", true))
        floating.setOnClickListener {
            val on = !prefs().getBoolean("float", true)
            prefs().edit().putBoolean("float", on).apply()
            style(floating, on)
            toast("Floating window " + if (on) "aktif" else "mati")
        }
val shot = r.findViewById<LinearLayout>(R.id.btnShot)
        style(shot, false); shot.setOnClickListener { screenshot() }
        val record = r.findViewById<LinearLayout>(R.id.btnRecord)
        style(record, isRecording); record.setOnClickListener { toggleScreenRecord() }
        val close = r.findViewById<LinearLayout>(R.id.btnClose)
        style(close, false); close.setOnClickListener { hidePanel() }
        r.setOnClickListener { hidePanel() }
        val drag = r.findViewById<View>(R.id.btnDragPanel)
        var downX = 0f; var downY = 0f; var docking = false
        val dragSlop = ViewConfiguration.get(this).scaledTouchSlop
        drag.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    drag.parent.requestDisallowInterceptTouchEvent(true)
                    downX = e.rawX; downY = e.rawY; docking = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!docking && (abs(e.rawX - downX) > dragSlop || abs(e.rawY - downY) > dragSlop)) {
                        docking = true
                        // panel mengecil ke arah jari; jendelanya tetap ada agar sentuhan tidak putus
                        p.animate().cancel()
                        p.pivotX = p.width / 2f; p.pivotY = 0f
                        p.animate().alpha(0f).scaleX(0.25f).scaleY(0.4f)
                            .setInterpolator(null).setDuration(160).start()
                        (r.layoutParams as? WindowManager.LayoutParams)?.let {
                            it.flags = it.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                            wm.updateViewLayout(r, it)
                        }
                        dockStart(e.rawX, e.rawY)
                    }
                    if (docking) dockMove(e.rawX, e.rawY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (docking) {
                    docking = false
                    dockEnd(e.rawX, e.rawY)
                }
            }
            true
        }
        val lp = params(-1, -1, if (blur) WindowManager.LayoutParams.FLAG_BLUR_BEHIND else 0)
        if (blur) lp.blurBehindRadius = 52
p.translationX = (if (isLeft()) -dp(250) else dp(250)).toFloat()
        wm.addView(r, lp)
        root = r
        handle?.alpha = 0f
    }

    private fun settle() {
        panel()?.animate()?.translationX(0f)?.scaleX(1f)?.scaleY(1f)?.setInterpolator(spring)?.setDuration(550)?.start()
    }

    private fun hidePanel() {
        val r = root ?: return
        root = null
        handle?.alpha = 1f
r.findViewById<View>(R.id.panel).animate().translationX((if (isLeft()) -dp(260) else dp(260)).toFloat()).scaleX(0.9f).scaleY(1.04f)
            .setInterpolator(spring).setDuration(380).withEndAction { runCatching { wm.removeView(r) } }.start()
    }

    private fun box(radius: Int, stroke: Int, vararg colors: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        if (colors.size == 1) setColor(colors[0]) else {
            orientation = GradientDrawable.Orientation.TL_BR
            setColors(colors, floatArrayOf(0f, 0.55f, 0.8f, 1f))
        }
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun press(v: View) = v.setOnTouchListener { view, e ->
        val s = if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) 0.86f else 1f
        view.animate().scaleX(s).scaleY(s).setDuration(130).start()
        false
    }

    private fun fillGrid(grid: GridLayout, fg: Int) {
        for (i in 0..SLOTS.size) {
            val item = LayoutInflater.from(this).inflate(R.layout.item_app, grid, false)
            val icon = item.findViewById<ImageView>(R.id.icon)
            val label = item.findViewById<TextView>(R.id.label)
            val slot = SLOTS.getOrNull(i)
            val pkg = if (slot != null) slotPackage(i) else null
            val custom = if (slot != null && prefs().contains("pkg_$i"))
                runCatching { packageManager.getApplicationInfo(pkg!!, 0) }.getOrNull() else null
            label.setTextColor(fg)
            if (custom != null) {
                label.text = packageManager.getApplicationLabel(custom)
                icon.setImageDrawable(packageManager.getApplicationIcon(custom))
                icon.setPadding(dp(6), dp(6), dp(6), dp(6))
            } else {
                label.text = slot?.name ?: "Tambah"
                icon.setImageResource(slot?.icon ?: R.drawable.ic_add)
            }
            icon.background = box(18, 0, (slot?.color ?: 0xFF8A63FF).toInt())
            icon.foreground = RippleDrawable(ColorStateList.valueOf(0x66FFFFFF), null, box(18, 0, -1))
            icon.clipToOutline = true
            press(icon)
            icon.setOnClickListener {
                if (slot == null) {
                    hidePanel()
                    startActivity(Intent(this, PickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else main.postDelayed({ hidePanel(); launchApp(pkg) }, 180)
            }
            grid.addView(item)
        }
    }

    private fun launchApp(pkg: String?) {
        val intent = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
        if (intent == null) { toast("Aplikasi belum dipilih. Ketuk Tambah."); return }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        if (!prefs().getBoolean("float", true)) {
            startActivity(intent)
            return
        }
        if (!Shell.ready()) {
            toast("Shizuku belum aktif/diizinkan!")
            startActivity(intent)
            return
        }

        if (!virtualWindow.open(intent.component!!)) startActivity(intent)
    }

private fun screenshot() {
        hidePanel()
        if (!Shell.ready()) {
            toast("Tangkap layar perlu Shizuku aktif")
            return
        }
        main.postDelayed({
            Thread {
                val dir = "/sdcard/Pictures/Screenshots"
                val fullPath = "$dir/SmartPanel_${System.currentTimeMillis()}.png"
                Shell.run("mkdir", "-p", dir)
                val ok = Shell.run("screencap", "-p", fullPath)
                if (ok) {
                    android.media.MediaScannerConnection.scanFile(
                        this,
                        arrayOf(fullPath),
                        arrayOf("image/png"),
                        null
                    )
                }
                main.post {
                    if (ok) flash()
                    toast(if (ok) "Tersimpan di Screenshots" else "Gagal menangkap layar")
                }
            }.start()
        }, 120)
    }
private fun toggleScreenRecord() {
        hidePanel()
        if (!Shell.ready()) {
            toast("Rekam layar perlu Shizuku aktif")
            return
        }
        if (!isRecording) {
            isRecording = true
            val dir = "/sdcard/Movies/ScreenRecords"
            recordPath = "$dir/SmartPanel_${System.currentTimeMillis()}.mp4"
            toast("Perekaman dimulai... Tekan lagi untuk stop")
            Thread {
                Shell.run("mkdir", "-p", dir)
                Shell.run("screenrecord", "--time-limit", "180", recordPath)
            }.start()
        } else {
            isRecording = false
            Thread {
                Shell.run("pkill", "-2", "screenrecord")
                Thread.sleep(600)
                if (recordPath.isNotEmpty()) {
                    android.media.MediaScannerConnection.scanFile(
                        this,
                        arrayOf(recordPath),
                        arrayOf("video/mp4"),
                        null
                    )
                }
                main.post {
                    toast("Rekaman tersimpan di Movies/ScreenRecords")
                }
            }.start()
        }
    }
    private fun flash() {
        val v = View(this).apply { setBackgroundColor(-1) }
        wm.addView(v, params(-1, -1, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply { alpha = 0.7f })
        ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 350
            addUpdateListener { v.alpha = it.animatedValue as Float
                if (it.animatedFraction >= 1f && v.isAttachedToWindow) wm.removeView(v) }
            start()
        }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        hidePanel()
        handle?.let { wm.removeView(it); handle = null; addHandle() }
    }

    override fun onDestroy() {
        virtualWindow.destroy()
        main.removeCallbacksAndMessages(null)
        removeDock()
        root?.let { runCatching { wm.removeView(it) } }
        handle?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }
}