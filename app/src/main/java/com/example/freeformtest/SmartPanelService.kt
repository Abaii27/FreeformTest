package com.example.freeformtest

import android.animation.ValueAnimator
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.*
import android.view.*
import android.view.animation.PathInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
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
    private lateinit var picker: AppPicker
    private val preview by lazy { ScreenshotPreview(this) }
    private var capturing = false
private fun isLeft() = prefs().getBoolean("panel_left", false)
    override fun onBind(i: Intent?): IBinder? = null

    companion object { const val ACTION_SHOW = "show" }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        picker = AppPicker(this) { showPanel(); settle() }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("panel", "Smart Panel", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "panel").setSmallIcon(R.drawable.ic_float)
            .setContentTitle("Smart Panel aktif").setContentIntent(open).setOngoing(true).build())
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (!android.provider.Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        if (handle == null) addHandle()
        if (i?.action == ACTION_SHOW) { showPanel(); settle() }
        return START_STICKY
    }

    private fun params(w: Int, h: Int, extra: Int = 0) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or extra,
        PixelFormat.TRANSLUCENT)

    private fun screenH() = resources.displayMetrics.heightPixels

    private fun addHandle() {
        val v = LayoutInflater.from(this).inflate(R.layout.handle, FrameLayout(this), false)
val lp = params(dp(26), dp(96)).apply {
            gravity = Gravity.TOP or if (isLeft()) Gravity.START else Gravity.END
            y = (screenH() * prefs().getFloat("handle_y", 0.35f)).toInt()
        }
        // Cegah gestur back merebut sentuhan di area pegangan
        v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
        }
        placeCapsule(v, isLeft())
        val grip = (v as FrameLayout).getChildAt(0)
        var x0 = 0f; var y0 = 0f; var startY = 0
        var side = false
        var mode = 0 // 0 belum tahu, 1 tarik buka panel, 2 pindahkan pegangan
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        fun startMove() {
            mode = 2
            side = isLeft()
            grip.animate().scaleX(1.8f).scaleY(1.15f).setDuration(120).start()
        }
        val longPress = Runnable {
            if (mode == 0 && v.isAttachedToWindow) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                startMove()
            }
        }
        v.setOnTouchListener { _, e ->
            val dx = e.rawX - x0; val dy = e.rawY - y0
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; startY = lp.y; mode = 0
                    main.postDelayed(longPress, 250)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                        main.removeCallbacks(longPress)
                        // buka panel hanya kalau jelas ditarik ke tengah layar
                        val inward = if (isLeft()) dx else -dx
                        if (inward > abs(dy) * 1.2f) {
                            mode = 1
                            showPanel()
                        } else startMove()
                    }
                    if (mode == 1) panel()?.translationX = if (isLeft()) (-dp(250) + dx).coerceAtMost(dp(14).toFloat()) else (dp(250) + dx).coerceAtLeast(-dp(14).toFloat())
                    if (mode == 2) {
                        // selalu menempel di tepi; sisi mengikuti posisi jari
                        val left = e.rawX < resources.displayMetrics.widthPixels / 2
                        lp.gravity = Gravity.TOP or if (left) Gravity.LEFT else Gravity.RIGHT
                        lp.x = 0
                        lp.y = (startY + dy.toInt()).coerceIn(0, screenH() - dp(96))
                        if (left != side) {
                            side = left
                            placeCapsule(v, left)
                        }
                        wm.updateViewLayout(v, lp)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    when (mode) {
                        0 -> if (up) { showPanel(); settle() }
                        1 -> if (up && (if (isLeft()) dx > dp(50) else dx < -dp(50))) settle() else hidePanel()
                        2 -> {
                            grip.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                            prefs().edit().putBoolean("panel_left", side)
                                .putFloat("handle_y", lp.y / screenH().toFloat()).apply()
                        }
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
            lp.y = (targetY.toInt() + dp(12)).coerceIn(0, screenH() - dp(96))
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
        val light = prefs().getBoolean("light", true)
        val fg = if (light) 0xFF1B2B24.toInt() else -1
        val rim = (if (light) 0xE6FFFFFFL else 0x80FFFFFFL).toInt()
        val chip = (if (light) 0x80FFFFFFL else 0x2BFFFFFFL).toInt()
        val p = r.findViewById<SwipeLayout>(R.id.panel)
        p.setBackgroundResource(when {
            light && blur -> R.drawable.glass_mint
            light -> R.drawable.glass_mint_solid
            blur -> R.drawable.glass
            else -> R.drawable.glass_solid
        })
        p.onClose = { hidePanel() }
        p.isClickable = true
val plp = p.layoutParams as FrameLayout.LayoutParams
        plp.gravity = (if (isLeft()) Gravity.START else Gravity.END) or Gravity.TOP
        if (isLeft()) { plp.marginStart = dp(0); plp.marginEnd = 0 } else { plp.marginEnd = dp(0); plp.marginStart = 0 }
        plp.topMargin = if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) (screenH() * 0.14f).toInt() else dp(8)
        p.layoutParams = plp
        // gelembung jam, suhu, baterai
        for (id in intArrayOf(R.id.clock, R.id.date, R.id.txtTemp, R.id.txtBattery))
            r.findViewById<TextView>(id).setTextColor(fg)
        r.findViewById<View>(R.id.grip).background = box(2, 0, fg and 0x66FFFFFF)
        listOf(R.id.bubbleClock, R.id.txtTemp, R.id.txtBattery).forEachIndexed { i, id ->
            val bubble = r.findViewById<View>(id)
            bubble.background = box(25, rim, chip)
            popIn(bubble, i)
            bouncy(bubble)
        }
        for (id in intArrayOf(R.id.txtTemp, R.id.txtBattery)) {
            val stat = r.findViewById<TextView>(id)
            stat.setBackgroundResource(R.drawable.stat_pill)
            stat.setTextColor(0xFF0B1F17.toInt())
        }
        watchBattery(r)
        val grid = r.findViewById<GridLayout>(R.id.grid)
        fillGrid(grid, fg)
        // batasi tinggi daftar; sisanya bisa di-scroll
        grid.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        // sisakan ruang untuk header dan bar bawah supaya keduanya selalu terlihat
        val maxList = minOf((screenH() * 0.36f).toInt(), screenH() - plp.topMargin - dp(170))
            .coerceAtLeast(dp(84))
        val scroll = r.findViewById<ScrollView>(R.id.scroll)
        scroll.layoutParams = scroll.layoutParams.also { it.height = minOf(grid.measuredHeight, maxList) }

        setupSubPanels(r, p, fg, rim, chip, light)
        // ketuk luar: tutup sub-panel dulu, baru panel
        r.setOnClickListener { if (!closeSubs(r)) hidePanel() }
        p.setOnClickListener { closeSubs(r) }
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
                        closeSubs(r)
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
        if (blur) lp.blurBehindRadius = 80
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
        closeSubs(r)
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
        val down = e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE
        val s = if (down) 0.9f else 1f
        view.animate().scaleX(s).scaleY(s).setDuration(130).start()
        false
    }

    /** Gelembung muncul membesar dengan sedikit pantulan. */
    private fun popIn(v: View, index: Int) {
        v.alpha = 0f
        v.scaleX = 0.6f
        v.scaleY = 0.6f
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(80L + index * 60L)
            .setInterpolator(OvershootInterpolator(2.2f)).setDuration(420).start()
    }

    /** Ditekan mengecil, dilepas memantul. */
    private fun bouncy(v: View) = v.setOnTouchListener { view, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                view.animate().alpha(1f).scaleX(0.9f).scaleY(0.86f).setStartDelay(0)
                    .setInterpolator(null).setDuration(100).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                view.animate().scaleX(1f).scaleY(1f).setStartDelay(0)
                    .setInterpolator(OvershootInterpolator(4f)).setDuration(380).start()
        }
        true
    }

    private fun setupSubPanels(r: FrameLayout, p: View, fg: Int, rim: Int, chip: Int, light: Boolean) {
        val tools = r.findViewById<LinearLayout>(R.id.subTools)
        val control = r.findViewById<LinearLayout>(R.id.subControl)
        val bar = r.findViewById<View>(R.id.bottomBar)

        for (panel in listOf(tools, control)) {
            panel.setBackgroundResource(if (light) R.drawable.glass_mint_solid else R.drawable.glass_solid)
            for (i in 0 until panel.childCount) {
                val row = panel.getChildAt(i) as LinearLayout
                row.background = RippleDrawable(
                    ColorStateList.valueOf(0x33000000), box(16, rim, chip), null)
                for (j in 0 until row.childCount) when (val child = row.getChildAt(j)) {
                    is ImageView -> child.imageTintList = ColorStateList.valueOf(fg)
                    is TextView -> child.setTextColor(fg)
                }
                press(row)
            }
        }

        fun capsuleButton(id: Int, target: View, other: View) {
            val button = r.findViewById<ImageView>(id)
            button.imageTintList = ColorStateList.valueOf(fg)
            button.background = RippleDrawable(ColorStateList.valueOf(0x33000000), box(17, rim, chip), null)
            press(button)
            button.setOnClickListener {
                hideSub(other)
                if (target.visibility == View.VISIBLE) hideSub(target) else showSub(target, p, bar)
            }
        }
        capsuleButton(R.id.btnTools, tools, control)
        capsuleButton(R.id.btnControl, control, tools)

        val floatState = r.findViewById<TextView>(R.id.txtFloatState)
        fun showFloatState() {
            val on = prefs().getBoolean("float", true)
            floatState.text = if (on) "On" else "Off"
            floatState.setTextColor(if (on) 0xFF12A364.toInt() else fg and 0x80FFFFFF.toInt())
        }
        showFloatState()
        r.findViewById<View>(R.id.btnFloat).setOnClickListener {
            prefs().edit().putBoolean("float", !prefs().getBoolean("float", true)).apply()
            showFloatState()
        }
        r.findViewById<View>(R.id.btnEdit).setOnClickListener { hidePanel(); picker.show() }
        r.findViewById<View>(R.id.btnShot).setOnClickListener { screenshot() }
        val record = r.findViewById<LinearLayout>(R.id.btnRecord)
        if (RecorderService.recording) (record.getChildAt(1) as TextView).text = "Stop rekam"
        record.setOnClickListener { toggleScreenRecord() }
    }

    /** Sub-panel melayang di samping panel, rata bawah dengan tombol kapsul. */
    private fun showSub(sub: View, panel: View, bar: View) {
        sub.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val lp = sub.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.TOP or if (isLeft()) Gravity.LEFT else Gravity.RIGHT
        val beside = panel.width + dp(6)
        lp.leftMargin = if (isLeft()) beside else 0
        lp.rightMargin = if (isLeft()) 0 else beside
        lp.topMargin = (panel.top + bar.bottom - sub.measuredHeight).coerceAtLeast(dp(8))
        sub.layoutParams = lp
        sub.animate().cancel()
        sub.visibility = View.VISIBLE
        sub.alpha = 0f
        sub.translationY = dp(12).toFloat()
        sub.animate().alpha(1f).translationY(0f).setInterpolator(DecelerateInterpolator())
            .setDuration(200).withEndAction(null).start()
    }

    private fun hideSub(sub: View) {
        if (sub.visibility != View.VISIBLE) return
        sub.animate().alpha(0f).translationY(dp(10).toFloat()).setDuration(150)
            .withEndAction { sub.visibility = View.GONE }.start()
    }

    /** true kalau tadi ada sub-panel yang terbuka. */
    private fun closeSubs(r: View): Boolean {
        val subs = listOf<View>(r.findViewById(R.id.subTools), r.findViewById(R.id.subControl))
        val wasOpen = subs.any { it.visibility == View.VISIBLE }
        subs.forEach { hideSub(it) }
        return wasOpen
    }

    /** Ditekan/ditahan: ikon mengecil dan gelembung kaca mengembang; dilepas: memantul. */
    private fun glassPress(item: View, icon: View, bubble: View) = item.setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                icon.animate().scaleX(0.86f).scaleY(0.86f).setInterpolator(DecelerateInterpolator())
                    .setDuration(110).start()
                bubble.alpha = 0f
                bubble.scaleX = 0.7f
                bubble.scaleY = 0.7f
                bubble.animate().alpha(1f).scaleX(1.12f).scaleY(1.12f)
                    .setInterpolator(OvershootInterpolator(2f)).setDuration(220).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                icon.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(4f))
                    .setDuration(320).start()
                bubble.animate().alpha(0f).scaleX(1.3f).scaleY(1.3f)
                    .setInterpolator(DecelerateInterpolator()).setDuration(260).start()
            }
        }
        false
    }

    /** Suhu dan baterai; receiver hanya aktif selama panel ada di layar. */
    private fun watchBattery(panelRoot: View) {
        val temp = panelRoot.findViewById<TextView>(R.id.txtTemp)
        val level = panelRoot.findViewById<TextView>(R.id.txtBattery)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val value = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                if (value >= 0 && scale > 0) level.text = "Baterai ${value * 100 / scale}%"
                if (tenths != Int.MIN_VALUE) temp.text = "%.1f°C".format(tenths / 10f)
            }
        }
        panelRoot.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }
            override fun onViewDetachedFromWindow(v: View) {
                runCatching { unregisterReceiver(receiver) }
            }
        })
    }

    private fun fillGrid(grid: GridLayout, fg: Int) {
        for (pkg in panelApps()) {
            val info = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: continue
            val item = LayoutInflater.from(this).inflate(R.layout.item_app, grid, false)
            val icon = item.findViewById<ImageView>(R.id.icon)
            val label = item.findViewById<TextView>(R.id.label)
            label.setTextColor(fg)
            label.text = packageManager.getApplicationLabel(info)
            icon.setImageDrawable(packageManager.getApplicationIcon(info))
            glassPress(item, icon, item.findViewById(R.id.bubble))
            item.setOnClickListener { main.postDelayed({ hidePanel(); launchApp(pkg) }, 180) }
            grid.addView(item)
        }
    }

    private fun launchApp(pkg: String?) {
        val intent = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
        if (intent == null) { toast("Aplikasi tidak bisa dibuka"); return }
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
        if (!Shell.ready()) {
            hidePanel()
            toast("Tangkap layar perlu Shizuku aktif")
            return
        }
        if (capturing) return
        capturing = true
        // singkirkan panel tanpa animasi supaya tidak ikut terfoto dan tidak menunggu
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
        preview.close()
        handle?.alpha = 0f
        main.postDelayed({
            Thread {
                val bitmap = capture()
                main.post {
                    handle?.alpha = 1f
                    if (bitmap == null) {
                        capturing = false
                        toast("Gagal menangkap layar")
                    } else {
                        flash()
                        preview.show(bitmap)
                        Thread {
                            val uri = preview.save(bitmap)
                            main.post { preview.saved(uri); capturing = false }
                        }.start()
                    }
                }
            }.start()
        }, 60)
    }

    /** Data mentah screencap jauh lebih cepat daripada PNG. */
    private fun capture(): Bitmap? = runCatching {
        val raw = Shell.bytes("screencap") ?: return@runCatching null
        val header = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val width = header.getInt(0)
        val height = header.getInt(4)
        val offset = raw.size - width * height * 4
        if (header.getInt(8) == 1 && offset in 12..16) {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(ByteBuffer.wrap(raw, offset, width * height * 4))
            }
        } else {
            // format lain: pakai PNG
            Shell.bytes("screencap", "-p")?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
    }.getOrNull()

private fun toggleScreenRecord() {
        hidePanel()
        if (RecorderService.recording) {
            startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
        } else {
            startActivity(Intent(this, RecordPermissionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
        picker.close()
        preview.close()
        root?.let { runCatching { wm.removeView(it) } }
        handle?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }
}