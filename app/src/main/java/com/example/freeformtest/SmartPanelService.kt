package com.example.freeformtest

import android.animation.ValueAnimator
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
import kotlin.math.roundToInt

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

    private val minimal: MinimalPanel by lazy {
        MinimalPanel(this, object : MinimalPanel.Host {
            override fun isLeft() = this@SmartPanelService.isLeft()
            override fun launch(pkg: String, area: android.graphics.Rect) {
                // tanpa floating window aplikasinya layar penuh, jadi panel harus ditutup
                if (!prefs().getBoolean("float", true) || !Shell.ready()) minimal.close()
                launchApp(pkg, area)
            }
            override fun cancelLaunch() {
                lastWindow?.close()
                lastWindow = null
            }
            override fun edit() = picker.show()
            override fun shot() { main.postDelayed({ screenshot() }, 120) }
            override fun record() = toggleScreenRecord()
            override fun link(url: String) = webWindow.open(url)
            override fun closed() { handle?.alpha = 1f }
            override fun dragStart(x: Float, y: Float) = dockStart(x, y)
            override fun dragMove(x: Float, y: Float) = dockMove(x, y)
            override fun dragEnd(x: Float, y: Float) {
                dockEnd(x, y)
                // tunggu pegangan menempel, lalu munculkan panel di tempat baru
                main.postDelayed({
                    if (!minimal.shown) return@postDelayed
                    handle?.alpha = 0f
                    val top = (screenH() * prefs().getFloat("handle_y", 0.35f) - dp(100)).toInt()
                        .coerceIn(dp(56), (screenH() * 0.28f).toInt())
                    prefs().edit().putInt("panel_top", top).apply()
                    minimal.relayout()
                }, 380)
            }
            override fun leave(dark: Boolean) {
                prefs().edit().putBoolean("light", !dark).apply()
                setMinimal(false)
            }
        })
    }

    private fun minimalWanted() = prefs().getBoolean("minimal", false) &&
        resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /** Pindah tema dari/ke Minimalist; Light/Dark sebelumnya tetap tersimpan. */
    private fun setMinimal(on: Boolean) {
        prefs().edit().putBoolean("minimal", on).apply()
        if (on) hidePanel() else minimal.close()
        main.postDelayed({ showPanel(); settle() }, if (on) 160 else 30)
    }
    private val secondWindow by lazy { VirtualWindow(this).also { it.offset = dp(36) } }
    private val webWindow by lazy { WebWindow(this) }
    private val aiChat by lazy {
        AiChat(this, { url ->
            if (virtualWindow.isOpen && secondWindow.isOpen) secondWindow.close() // maksimal 2 jendela
            webWindow.open(url)
        }) { done -> shootForAi(done) }
    }
    private val preview by lazy { ScreenshotPreview(this) }
    private var capturing = false
private fun isLeft() = prefs().getBoolean("panel_left", false)
    override fun onBind(i: Intent?): IBinder? = null

    companion object { const val ACTION_SHOW = "show"
        const val ACTION_APPLY = "apply"
        const val ACTION_RESET = "reset" }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        main.postDelayed(watchdog, 4000)
        main.postDelayed({ preloadBuddy() }, 600)
        main.postDelayed({ if (minimalWanted()) minimal.preload() }, 300)
        picker = AppPicker(this) { showPanel(); settle() }
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        goForeground()
    }

    /** Notifikasi senyap prioritas rendah; dipanggil di onCreate dan onStartCommand. */
    private fun goForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("panel_low", "Smart Panel", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "panel_low").setSmallIcon(R.drawable.ic_float)
            .setContentTitle("Smart Panel aktif").setContentIntent(open).setOngoing(true)
            .setOnlyAlertOnce(true).build())
        // channel lama (prioritas MIN) dibuang setelah tidak dipakai
        runCatching { manager.deleteNotificationChannel("panel") }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        goForeground()
        if (!android.provider.Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        scheduleRestart(60_000)
        startGuard()
        if (i?.action == BootReceiver.ACTION_RESTART) {
            // denyut berkala: cukup periksa pegangan, jangan ubah apa pun
            checkHandle()
            return START_STICKY
        }
        if (i?.action == ACTION_RESET) {
            prefs().edit().putFloat("handle_y", 0.35f).apply()
            rebuildOverlay()
        } else ensureHandle()
        syncPet()
        if (i?.action == ACTION_SHOW) { hidePanel(); showPanel(); settle() }
        return START_STICKY
    }

    private fun params(w: Int, h: Int, extra: Int = 0) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or extra,
        PixelFormat.TRANSLUCENT)

    private fun screenH() = wm.maximumWindowMetrics.bounds.height()
    private fun screenW() = wm.maximumWindowMetrics.bounds.width()

    /** Menempel di tepi asli layar: tidak digeser oleh poni, tapi tetap menghindari tombol navigasi. */
    private fun WindowManager.LayoutParams.stickToEdge() {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = WindowInsets.Type.navigationBars()
    }

    private fun maxHandleY() = maxOf(0, screenH() - handleWindowHeight())

    /** Pastikan pegangan ada, terlihat, berukuran benar, dan di dalam layar. */
    private fun ensureHandle() {
        if (handle?.parent == null) {
            handle = null
            addHandle()
        }
        if (dock != null || capturing) return
        if (root == null && !minimal.shown) handle?.alpha = 1f
        applyHandleSize()
    }

    /** Bangun ulang semua jendela overlay dari awal. */
    private fun rebuildOverlay() {
        main.removeCallbacks(dockTimeout)
        removeDock()
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
        handle?.let { runCatching { wm.removeViewImmediate(it) } }
        handle = null
        addHandle()
    }

    // kalau sentuhan "hilang" saat memindah, jangan biarkan jendela tak terlihat menutupi layar
    private val dockTimeout = Runnable {
        removeDock()
        hidePanel()
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                pet?.setActive(false)
                return
            }
            pet?.setActive(true)
            if (android.provider.Settings.canDrawOverlays(this@SmartPanelService)) ensureHandle()
        }
    }

    /** Dijadwalkan hidup lagi kalau aplikasi disapu dari daftar aplikasi terbaru. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        scheduleRestart(1_000)
    }

    private var guardStarted = false

    /**
     * Penjaga di proses shell Shizuku (tidak ikut tersapu pembersih memori):
     * tiap 2 detik, kalau proses aplikasi mati, BootReceiver dipanggil lagi.
     */
    private fun startGuard() {
        if (guardStarted || !Shell.ready()) return
        guardStarted = true
        val pid = "/data/local/tmp/smartpanel_guard.pid"
        val script = "kill \$(cat $pid) 2>/dev/null; setsid sh -c 'echo \$\$ > $pid; " +
            "while true; do sleep 2; pidof $packageName >/dev/null || " +
            "am broadcast -f 32 -a $packageName.RESTART -n $packageName/.BootReceiver >/dev/null; done' " +
            ">/dev/null 2>&1 </dev/null &"
        Thread { guardStarted = Shell.run("sh", "-c", script) }.start()
    }

    private fun stopGuard() {
        if (!Shell.ready()) return
        Thread { Shell.run("sh", "-c", "kill \$(cat /data/local/tmp/smartpanel_guard.pid) 2>/dev/null") }.start()
    }

    /** Alarm cadangan: kalau proses dimatikan, service dinyalakan lagi. */
    private fun scheduleRestart(delay: Long) {
        if (!prefs().getBoolean("enabled", false)) return
        val restart = PendingIntent.getBroadcast(
            this, 3, Intent(this, BootReceiver::class.java).setAction(BootReceiver.ACTION_RESTART),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        getSystemService(AlarmManager::class.java)
            .set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + delay, restart)
    }

    private fun addHandle() {
        val v = LayoutInflater.from(this).inflate(R.layout.handle, FrameLayout(this), false)
val lp = params(handleWindowWidth(), handleWindowHeight()).apply {
            gravity = Gravity.TOP or if (isLeft()) Gravity.START else Gravity.END
            // posisi tersimpan di luar layar (mis. setelah rotasi) dikembalikan ke dalam
            y = (screenH() * prefs().getFloat("handle_y", 0.35f)).toInt().coerceIn(0, maxHandleY())
            stickToEdge()
            // tetap tampil di atas game layar penuh tanpa mengambil sentuhan di luar pegangan
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        // Cegah gestur back merebut sentuhan di area pegangan
        v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
        }
        placeCapsule(v, isLeft())
        val grip = (v as FrameLayout).getChildAt(0)
        var x0 = 0f; var y0 = 0f; var startY = 0
        var side = false
        var mode = 0 // 0 belum tahu, 1 panel dibuka, 2 dipindah (setelah ditahan), 3 diabaikan
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val longPress = Runnable {
            if (mode == 0 && v.isAttachedToWindow) {
                mode = 2
                side = isLeft()
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                grip.animate().scaleX(1.8f).scaleY(1.15f).setDuration(120).start()
            }
        }
        v.setOnTouchListener { _, e ->
            val dx = e.rawX - x0; val dy = e.rawY - y0
            val inward = if (mode != 2 && isLeft()) dx else -dx
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; startY = lp.y; mode = 0
                    main.postDelayed(longPress, 500)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == 0 && abs(dx) > slop) main.removeCallbacks(longPress)
                    if (mode == 0 && inward >= dp(12) && inward > abs(dy) * 0.7f) {
                        main.removeCallbacks(longPress)
                        mode = 1
                        showPanel()
                        settle()
                    } else if (mode == 0 && abs(dy) > dp(32) && abs(dy) > abs(dx) * 1.5f) {
                        main.removeCallbacks(longPress)
                        mode = 3
                    }
                    if (mode == 2) {
                        val left = e.rawX < screenW() / 2
                        lp.gravity = Gravity.TOP or if (left) Gravity.LEFT else Gravity.RIGHT
                        lp.x = 0
                        lp.y = (startY + dy.toInt()).coerceIn(0, maxHandleY())
                        if (left != side) {
                            side = left
                            placeCapsule(v, left)
                        }
                        wm.updateViewLayout(v, lp)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    if (mode == 2) {
                        grip.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                        prefs().edit().putBoolean("panel_left", side)
                            .putFloat("handle_y", lp.y / screenH().toFloat()).apply()
                    }
                }
            }
            true
        }
        wm.addView(v, lp)
        handle = v
        handleLp = lp
    }

    /** Terapkan ukuran pegangan yang baru tanpa memasang ulang. */
    private fun applyHandleSize() {
        val v = handle ?: return
        val lp = handleLp ?: return
        lp.width = handleWindowWidth()
        lp.height = handleWindowHeight()
        lp.y = (screenH() * prefs().getFloat("handle_y", 0.35f)).toInt().coerceIn(0, maxHandleY())
        lp.x = 0
        lp.gravity = Gravity.TOP or if (isLeft()) Gravity.LEFT else Gravity.RIGHT
        (v as FrameLayout).getChildAt(0).apply {
            animate().cancel()
            scaleX = 1f
            scaleY = 1f
        }
        placeCapsule(v, isLeft())
        wm.updateViewLayout(v, lp)
    }

    private fun placeCapsule(v: View, left: Boolean) {
        val capsule = (v as FrameLayout).getChildAt(0)
        val clp = capsule.layoutParams as FrameLayout.LayoutParams
        clp.width = dp(handleThickness())
        clp.height = dp(handleLength())
        clp.gravity = Gravity.CENTER_VERTICAL or if (left) Gravity.LEFT else Gravity.RIGHT
        clp.leftMargin = dp(2); clp.rightMargin = dp(2)
        clp.marginStart = dp(2); clp.marginEnd = dp(2)
        capsule.layoutParams = clp
    }

    private fun dockStart(rawX: Float, rawY: Float) {
        removeDock()
        val w = dp(handleThickness() + 2)
        val h = dp(handleLength())
        val line = View(this).apply { background = box(4, 0, 0xCCFFFFFF.toInt()) }
        val lp = params(w, h, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = rawX.toInt() - w / 2
            y = rawY.toInt() - h / 2
            stickToEdge()
        }
        wm.addView(line, lp)
        dock = line; dockLp = lp
        dockMover = WindowMover(wm, line, lp).apply { sync() }
        main.postDelayed(dockTimeout, 8000)
    }

    private fun dockMove(rawX: Float, rawY: Float) {
        main.removeCallbacks(dockTimeout)
        main.postDelayed(dockTimeout, 8000)
        dockMover?.to(rawX - dp(handleThickness() + 2) / 2, (rawY - dp(handleLength()) / 2).coerceAtLeast(0f))
    }

    /** Lepas: garis meluncur ke tepi terdekat lalu berubah jadi pegangan. */
    private fun dockEnd(rawX: Float, rawY: Float) {
        main.removeCallbacks(dockTimeout)
        val line = dock ?: return
        val left = rawX < screenW() / 2
        val targetY = (rawY.toInt() - handleWindowHeight() / 2).coerceIn(0, maxHandleY())
        dockMover?.to(
            if (left) 0f else (screenW() - dp(handleThickness() + 2)).toFloat(),
            (targetY + dp(20)).toFloat(), 18f
        )
        line.animate().alpha(0f).setStartDelay(180).setDuration(140).start()
        val oldPanel = root
        root = null
        prefs().edit().putBoolean("panel_left", left)
            .putFloat("handle_y", targetY / screenH().toFloat()).apply()
        main.postDelayed({
            if (dock === line) removeDock()
            oldPanel?.let { runCatching { wm.removeView(it) } }
            ensureHandle()
        }, 330)
    }

    private fun removeDock() {
        dock?.let { runCatching { wm.removeView(it) } }
        dock = null; dockLp = null; dockMover = null
    }

    private fun panel(): SwipeLayout? = root?.findViewById(R.id.panel)

    private fun showPanel() {
        if (minimalWanted()) {
            if (root == null) {
                handle?.alpha = 0f
                minimal.show()
            }
            return
        }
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
        p.edgeLeft = isLeft()
        p.layoutParams.width = dp(panelWidth())
        p.isClickable = true
val plp = p.layoutParams as FrameLayout.LayoutParams
        plp.gravity = (if (isLeft()) Gravity.START else Gravity.END) or Gravity.TOP
        if (isLeft()) { plp.marginStart = dp(0); plp.marginEnd = 0 } else { plp.marginEnd = dp(0); plp.marginStart = 0 }
        plp.topMargin = if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) (screenH() * prefs().getFloat("handle_y", 0.35f) - dp(100)).toInt()
            .coerceIn(dp(56), (screenH() * 0.28f).toInt()) else dp(8)
        p.layoutParams = plp
        for (id in intArrayOf(R.id.date, R.id.slot))
            r.findViewById<TextView>(id).setTextColor(fg)
        // hanya satu pegangan (dari addGrabBar), di tepi paling atas
        r.findViewById<View>(R.id.grip).visibility = View.GONE
        // ukuran mengikuti desain: kartu jam 196 x 84, ruang di atasnya 76
        val card = dp(panelWidth()) - dp(12)
        val cardHeight = card * 3 / 7
        val buddyOn = prefs().getBoolean("mascot", true) && !petWanted()
        val header = if (buddyOn) card * 76 / 196 else dp(22)
        r.findViewById<View>(R.id.btnDragPanel).layoutParams.height = header
        // ruang ekstra di atas angka supaya tangan maskot tidak menimpanya
        val pawRoom = if (buddyOn) card * 18 / 196 else 0
        r.findViewById<View>(R.id.bubbleClock).apply {
            layoutParams.height = cardHeight + pawRoom
            setPadding(0, pawRoom, 0, 0)
        }
        listOf(R.id.bubbleClock, R.id.slot).forEachIndexed { i, id ->
            val bubble = r.findViewById<View>(id)
            bubble.background = box(18, rim, chip)
            popIn(bubble, i)
            bouncy(bubble)
        }
        fillSlot(r.findViewById(R.id.slot))

        // jam dot-matrix menggantikan TextClock
        val oldClock = r.findViewById<View>(R.id.clock)
        val clockBox = oldClock.parent as ViewGroup
        val at = clockBox.indexOfChild(oldClock)
        clockBox.removeView(oldClock)
        clockBox.addView(DotClockView(this, fg), at, LinearLayout.LayoutParams(card * 150 / 196, card * 42 / 196))

        val slotView = r.findViewById<View>(R.id.slot)
        val column = slotView.parent as ViewGroup
        val music = MusicView(this, fg)
        column.addView(music, column.indexOfChild(slotView) + 1,
            LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(4) })
        val grid = r.findViewById<GridLayout>(R.id.grid)
        fillGrid(r, grid, fg)
        // batasi tinggi daftar; sisanya bisa di-scroll
        grid.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        // sisakan ruang untuk header dan bar bawah supaya keduanya selalu terlihat
        val maxList = minOf((screenH() * 0.36f).toInt(), screenH() - plp.topMargin - dp(274) - (header - dp(22)) - (cardHeight - dp(44)))
            .coerceAtLeast(dp(84))
        val scroll = r.findViewById<ScrollView>(R.id.scroll)
        scroll.layoutParams = scroll.layoutParams.also { it.height = minOf(grid.measuredHeight, maxList) }

        setupSubPanels(r, p, fg, rim, chip, light)
        // ketuk luar: tutup sub-panel dulu, baru panel
        r.setOnClickListener { if (!closeSubs(r)) hidePanel() }
        p.setOnClickListener { closeSubs(r) }
        val drag = r.findViewById<View>(R.id.btnDragPanel)
        var downX = 0f; var downY = 0f; var lastX = 0f; var lastY = 0f; var docking = false
        var armed = false
        val dragSlop = ViewConfiguration.get(this).scaledTouchSlop
        val holdBar = Runnable {
            if (root !== r) return@Runnable
            armed = true
            drag.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        fun startDocking() {
            docking = true
            closeSubs(r)
        buddy?.hide()
            // panel mengecil ke arah jari; jendelanya tetap ada agar sentuhan tidak putus
            p.animate().cancel()
            p.pivotX = p.width / 2f; p.pivotY = 0f
            p.animate().alpha(0f).scaleX(0.25f).scaleY(0.4f)
                .setInterpolator(null).setDuration(160).start()
            (r.layoutParams as? WindowManager.LayoutParams)?.let {
                it.flags = it.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                wm.updateViewLayout(r, it)
            }
            dockStart(lastX, lastY)
        }
        drag.setOnTouchListener { _, e ->
            lastX = e.rawX; lastY = e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    drag.parent.requestDisallowInterceptTouchEvent(true)
                    downX = e.rawX; downY = e.rawY; docking = false; armed = false
                    main.postDelayed(holdBar, 250)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (docking) dockMove(e.rawX, e.rawY)
                    else if (abs(e.rawX - downX) > dragSlop * 2 || abs(e.rawY - downY) > dragSlop * 2) {
                        if (armed) startDocking() else main.removeCallbacks(holdBar)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(holdBar)
                    if (docking) {
                        docking = false
                        dockEnd(e.rawX, e.rawY)
                    }
                }
            }
            true
        }
        attachBuddy(r, p)
        addGrabBar(r, p, drag, fg)
        addAiButton(r, p)
        attachVolume(r, p, music, fg)

        val lp = params(-1, -1, if (blur) WindowManager.LayoutParams.FLAG_BLUR_BEHIND else 0)
        if (blur) lp.blurBehindRadius = blurRadius()
        applyGlass(p)
p.translationX = (if (isLeft()) -dp(250) else dp(250)).toFloat()
        skin(r)
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        wm.addView(r, lp)
        r.postDelayed({
            val panel = r.findViewById<View>(R.id.panel)
            if (panel.height > 0 && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                val at = IntArray(2)
                panel.getLocationOnScreen(at)
                prefs().edit().putInt("panel_top", at[1]).putInt("panel_h", panel.height).apply()
            }
        }, 600)
        root = r
        handle?.alpha = 0f
    }

    private fun settle() {
        panel()?.animate()?.translationX(0f)?.scaleX(1f)?.scaleY(1f)?.setInterpolator(spring)?.setDuration(550)?.start()
    }

    private fun hidePanel() {
        minimal.close()
        val r = root ?: return
        root = null
        aiChat.close()
        main.removeCallbacks(dockTimeout)
        buddy?.hide()
        removeDock()
        handle?.alpha = 1f
        applyHandleSize()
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
        r.findViewById<View>(R.id.btnTheme).setOnClickListener { setMinimal(true) }
        r.findViewById<View>(R.id.btnShot).setOnClickListener { screenshot() }
        val record = r.findViewById<LinearLayout>(R.id.btnRecord)
        if (RecorderService.recording) (record.getChildAt(1) as TextView).text = "Stop rekam"
        record.setOnClickListener { toggleScreenRecord() }
        setupRecordRows(r)
        setupBlurRows(r)
    }

    /** Jeda/Lanjutkan dan pilihan kapsul timer; muncul hanya saat merekam. */
    private fun setupRecordRows(r: View) {
        val pause = r.findViewById<LinearLayout>(R.id.btnRecPause)
        val capsule = r.findViewById<LinearLayout>(R.id.btnCapsule)
        if (!RecorderService.recording) return
        pause.visibility = View.VISIBLE
        capsule.visibility = View.VISIBLE

        val pauseText = pause.getChildAt(1) as TextView
        val capsuleText = capsule.getChildAt(1) as TextView
        var paused = RecorderService.isPaused
        pauseText.text = if (paused) "Lanjutkan" else "Jeda rekam"
        capsuleText.text = if (prefs().getBoolean("capsule", false)) "Kapsul: tampil" else "Kapsul: sembunyi"

        fun send(action: String) {
            startService(Intent(this, RecorderService::class.java).setAction(action))
        }
        pause.setOnClickListener {
            send(RecorderService.ACTION_PAUSE)
            if (paused) {
                // dilanjutkan: panel ditutup supaya tidak ikut terekam
                hidePanel()
            } else {
                paused = true
                pauseText.text = "Lanjutkan"
            }
        }
        capsule.setOnClickListener {
            val show = !prefs().getBoolean("capsule", false)
            prefs().edit().putBoolean("capsule", show).apply()
            capsuleText.text = if (show) "Kapsul: tampil" else "Kapsul: sembunyi"
            send(RecorderService.ACTION_CAPSULE)
        }
    }

    // cek berkala: pasang ulang pegangan kalau terlepas
    private val watchdog = object : Runnable {
        override fun run() {
            checkHandle()
            main.postDelayed(this, 4000)
        }
    }

    /** Sengaja tidak menyentuh posisi, supaya tidak mengganggu saat pegangan sedang digeser. */
    private fun checkHandle() {
        if (!android.provider.Settings.canDrawOverlays(this)) return
        if (root != null || dock != null || capturing || minimal.shown) return
        val view = handle
        val lp = handleLp
        val alive = view != null && lp != null && view.isAttachedToWindow &&
            runCatching { wm.updateViewLayout(view, lp) }.isSuccess
        if (alive) {
            view?.alpha = 1f
            view?.visibility = View.VISIBLE
        } else {
            view?.let { runCatching { wm.removeViewImmediate(it) } }
            handle = null
            runCatching { addHandle() }
        }
    }

    /** Sub-panel melayang di samping panel, rata bawah dengan tombol kapsul. */
    private fun showSub(sub: View, panel: View, bar: View) {
        sub.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val lp = sub.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.TOP or if (isLeft()) Gravity.LEFT else Gravity.RIGHT
        // beri jalan untuk slider volume yang berada di samping panel
        val beside = panel.width + dp(if (volumeShown(panel.rootView)) 45 else 6)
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

    private fun volumeShown(v: View): Boolean =
        (v is VolumeView && v.visibility == View.VISIBLE) ||
            (v is ViewGroup && (0 until v.childCount).any { volumeShown(v.getChildAt(it)) })

    /** true kalau tadi ada sub-panel yang terbuka. */
    private fun closeSubs(r: View): Boolean {
        val subs = listOf<View>(r.findViewById(R.id.subTools), r.findViewById(R.id.subControl))
        val wasOpen = subs.any { it.visibility == View.VISIBLE }
        subs.forEach { hideSub(it) }
        return wasOpen
    }

    private var mascot: ChibiMascotView? = null
    private var pet: PetOverlay? = null

    private fun petWanted() = prefs().getBoolean("pet", false) && prefs().getBoolean("mascot", true)

    /** Samakan jendela Free Roam dengan pilihan mode. */
    private fun syncPet(startX: Int = -1, startY: Int = 0) {
        if (petWanted() && android.provider.Settings.canDrawOverlays(this)) {
            if (pet == null) {
                val x = if (startX >= 0) startX else screenW() / 2
                pet = PetOverlay(this).also { it.show(x, maxOf(startY, 0)) }
            }
        } else {
            pet?.destroy()
            pet = null
        }
        mascot?.away = petWanted()
    }

    /** Ketuk 1x: panggil/pulangkan. Ketuk 2x: ganti mode Panel <-> Main. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun mascotTaps(tab: View, view: ChibiMascotView) {
        tab.setOnClickListener { if (!prefs().getBoolean("pet", false)) view.toggle() }
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                tab.performClick()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val on = !prefs().getBoolean("pet", false)
                prefs().edit().putBoolean("pet", on).apply()
                tab.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                toast(if (on) "Mode Main Aktif" else "Kembali ke Panel")
                val at = IntArray(2)
                tab.getLocationOnScreen(at)
                syncPet(at[0], at[1] - dp(60))
                return true
            }
        })
        tab.setOnTouchListener { _, e -> detector.onTouchEvent(e) }
    }

    /**
     * Pasang maskot di atas panel. Skala SVG mengikuti lebar kartu jam (270 satuan),
     * dan posisinya ikut bergerak bersama panel. Panel di tepi kanan: dicerminkan.
     */
    private fun attachMascot(r: FrameLayout, p: View) {
        if (!prefs().getBoolean("mascot", true)) return
        val view = mascot ?: runCatching { ChibiMascotView(this) }.getOrNull() ?: return
        mascot = view
        (view.parent as? ViewGroup)?.removeView(view)

        val bubble = r.findViewById<View>(R.id.bubbleClock)
        val tab = r.findViewById<View>(R.id.btnMascot)
        val mirrored = !isLeft()
        val cardWidth = dp(panelWidth()) - dp(12)
        val unit = cardWidth / 270f
        // rasio kartu 3:1 seperti di pratinjau
        bubble.layoutParams.height = cardWidth / 3

        tab.visibility = View.VISIBLE
        tab.scaleX = if (mirrored) -1f else 1f
        mascotTaps(tab, view)
        view.away = petWanted()
        // dirender 2x ukuran tampil lalu diperkecil supaya garisnya lebih halus
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = if (mirrored) -0.5f else 0.5f
        view.scaleY = 0.5f
        r.addView(view, FrameLayout.LayoutParams(
            (752 * unit).toInt(), (520 * unit).toInt(), Gravity.TOP or Gravity.LEFT
        ))

        r.viewTreeObserver.addOnPreDrawListener {
            val top = p.top + p.translationY + bubble.top
            val x = p.translationX +
                if (mirrored) p.left + bubble.right - 364 * unit + 376 * unit else p.left + bubble.left - 12 * unit
            view.translationX = x.roundToInt().toFloat()
            view.translationY = (top - 110 * unit).roundToInt().toFloat()
            tab.translationX = p.translationX + if (mirrored) p.left - dp(30) else p.right
            tab.translationY = top + bubble.height
            view.alpha = p.alpha
            tab.alpha = p.alpha
            true
        }
    }

    private var buddy: BuddyView? = null
    private val appCache = HashMap<String, Pair<CharSequence, android.graphics.drawable.Drawable>>()

    private fun buddyCardDp() = (dp(panelWidth()) - dp(12)) / resources.displayMetrics.density

    /** Muat maskot lebih dulu supaya panel terbuka tanpa jeda. */
    private fun preloadBuddy() {
        if (buddy != null || !prefs().getBoolean("mascot", true) || petWanted()) return
        if (!android.provider.Settings.canDrawOverlays(this)) return
        buddy = runCatching { BuddyView(this, !prefs().getBoolean("light", true), buddyCardDp()) }.getOrNull()
    }
    private val sfx by lazy { MascotSfx(this) }

    /** Maskot di atas kartu jam; ketuk kepalanya untuk ganti tema. Free Roam tetap seperti semula. */
    private fun attachBuddy(r: FrameLayout, p: View) {
        if (!prefs().getBoolean("mascot", true) || petWanted()) return
        val dark = !prefs().getBoolean("light", true)
        val bubble = r.findViewById<View>(R.id.bubbleClock)
        val card = dp(panelWidth()) - dp(12)
        val density = resources.displayMetrics.density
        preloadBuddy()
        val view = buddy ?: return
        (view.parent as? ViewGroup)?.removeView(view)
        view.update(dark, card / density)
        val head = View(this)
        head.contentDescription = "Ganti tema terang atau gelap"
        head.setOnClickListener { swapTheme(p) }
        view.elevation = dp(13).toFloat()
        view.outlineProvider = null
        head.elevation = dp(13).toFloat()
        head.outlineProvider = null
        r.addView(view, FrameLayout.LayoutParams(card * 6 / 5, card, Gravity.TOP or Gravity.LEFT))
        r.addView(head, FrameLayout.LayoutParams(card / 3, card / 4, Gravity.TOP or Gravity.LEFT))
        r.viewTreeObserver.addOnPreDrawListener {
            val left = p.left + p.translationX + bubble.left
            val top = p.top + p.translationY + bubble.top
            view.translationX = left - card * 0.1f
            view.translationY = top - card * 0.6f
            head.translationX = left + card / 3f
            head.translationY = top - card / 4f
            view.alpha = p.alpha
            true
        }
    }

    private fun swapTheme(p: View) {
        if (p.width == 0 || p.height == 0) return
        val old = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
        p.draw(android.graphics.Canvas(old))
        val light = !prefs().getBoolean("light", true)
        prefs().edit().putBoolean("light", light).apply()
        sfx.play(!light)

        val r = root ?: return
        val cover = WaveCover(this, old)
        // di atas panel, tetapi tetap di bawah maskot
        cover.elevation = dp(12) + 0.5f
        cover.outlineProvider = null
        cover.translationX = p.left + p.translationX
        cover.translationY = p.top + p.translationY
        r.addView(cover, FrameLayout.LayoutParams(old.width, old.height, Gravity.TOP or Gravity.LEFT))
        skin(r)
        buddy?.setTheme(!light)
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700
            interpolator = PathInterpolator(0.45f, 0f, 0.25f, 1f)
            addUpdateListener { cover.progress = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    r.removeView(cover)
                    old.recycle()
                }
            })
            start()
        }
    }

    /** Semua warna bergantung tema diatur di sini, dipakai saat buka panel dan saat ganti tema. */
    private fun skin(r: FrameLayout) {
        val dark = !prefs().getBoolean("light", true)
        val ink = (if (dark) 0xFFF2F4F8 else 0xFF1B1F2A).toInt()
        val sub = (if (dark) 0xFFA5ABBD else 0xFF596074).toInt()
        val density = resources.displayMetrics.density
        fun glass(radius: Int, card: Boolean = false) =
            GlassDrawable(dark, dp(radius).toFloat(), density, card, liquidOn())
        fun ripple(radius: Int) = RippleDrawable(ColorStateList.valueOf(0x33808080), glass(radius, true), null)
        val tint = ColorStateList.valueOf(ink)

        val p = r.findViewById<View>(R.id.panel)
        p.background = glass(28)
        p.elevation = dp(12).toFloat()
        applyGlass(p)
        for (id in intArrayOf(R.id.bubbleClock, R.id.slot)) {
            val card = r.findViewById<View>(id)
            card.background = glass(20, true)
        }
        r.findViewById<TextView>(R.id.date).apply {
            setTextColor(sub)
            // senada dengan jam dot-matrix
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
            letterSpacing = 0.14f
        }
        r.findViewById<View>(R.id.lens).background =
            GlassDrawable(dark, dp(18).toFloat(), density, card = true, liquid = true)
        virtualWindow.applyStyle()
        for (id in intArrayOf(R.id.btnShot, R.id.btnRecord)) {
            val button = r.findViewById<ViewGroup>(id)
            button.background = ripple(14)
            (button.getChildAt(0) as ImageView).imageTintList = tint
            (button.getChildAt(1) as TextView).setTextColor(ink)
            press(button)
        }
        r.findViewById<TextView>(R.id.txtLiquidState).text = if (liquidOn()) "On" else "Off"
        r.findViewById<TextView>(R.id.slot).setTextColor(ink)

        val grid = r.findViewById<ViewGroup>(R.id.grid)
        for (i in 0 until grid.childCount) {
            ((grid.getChildAt(i) as? ViewGroup)?.getChildAt(1) as? TextView)?.setTextColor(ink)
        }
        for (id in intArrayOf(R.id.btnTools, R.id.btnControl)) {
            val button = r.findViewById<ImageView>(id)
            button.imageTintList = tint
            button.background = ripple(17)
        }
        for (id in intArrayOf(R.id.subTools, R.id.subControl)) {
            val menu = r.findViewById<ViewGroup>(id)
            menu.background = glass(22)
            menu.elevation = dp(14).toFloat()
            for (i in 0 until menu.childCount) {
                val row = menu.getChildAt(i) as? ViewGroup ?: continue
                row.background = ripple(16)
                for (j in 0 until row.childCount) when (val child = row.getChildAt(j)) {
                    is ImageView -> child.imageTintList = tint
                    is TextView -> if (child.id != R.id.txtFloatState) child.setTextColor(ink)
                }
            }
        }
        fun widgets(v: View) {
            when (v) {
                is DotClockView -> v.color = ink
                is MusicView -> v.color = ink
                is VolumeView -> {
                    v.color = ink
                    v.background = glass(100)
                }
                is ViewGroup -> for (i in 0 until v.childCount) widgets(v.getChildAt(i))
            }
            if (v.tag == "grabpill") v.background = box(3, if (dark) 0x40FFFFFF else -1, ink)
        }
        widgets(r)
    }

    private fun blurStrength() = prefs().getInt("blur", 55)
    private fun blurRadius() = dp(blurStrength()) * 11 / 10 + 1
    private fun liquidOn() = prefs().getBoolean("liquid", false)

    /** Makin kuat blur, makin tembus kacanya. */
    private fun applyGlass(p: View) {
        val v = blurStrength()
        (p.background as? GlassDrawable)?.opacity =
            if (liquidOn()) (if (prefs().getBoolean("light", true)) 0.34f else 0.66f)
            else if (wm.isCrossWindowBlurEnabled) (95 - v * 0.75f) / 100f else (98 - v * 0.5f) / 100f
    }

    private fun setupBlurRows(r: FrameLayout) {
        val slider = r.findViewById<android.widget.SeekBar>(R.id.seekBlur)
        val row = r.findViewById<View>(R.id.rowBlurSlider)
        slider.progress = blurStrength()
        r.findViewById<View>(R.id.btnLiquid).setOnClickListener {
            prefs().edit().putBoolean("liquid", !liquidOn()).apply()
            skin(r)
        }
        r.findViewById<View>(R.id.btnBlur).setOnClickListener {
            row.visibility = if (row.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        slider.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: android.widget.SeekBar, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                prefs().edit().putInt("blur", value).apply()
                virtualWindow.applyStyle()
                applyGlass(r.findViewById(R.id.panel))
                val lp = r.layoutParams as? WindowManager.LayoutParams ?: return
                if (wm.isCrossWindowBlurEnabled) {
                    lp.blurBehindRadius = blurRadius()
                    wm.updateViewLayout(r, lp)
                }
            }
            override fun onStartTrackingTouch(s: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(s: android.widget.SeekBar) {}
        })
    }

    /** Bar geser di atas maskot; sentuhannya diteruskan ke bar asli panel. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun addGrabBar(r: FrameLayout, p: View, drag: View, fg: Int) {
        val bar = FrameLayout(this)
        bar.addView(View(this).apply { tag = "grabpill"; background = box(3, 0x99FFFFFF.toInt(), fg or 0xFF000000.toInt()) },
            FrameLayout.LayoutParams(dp(32), dp(4), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(6) })
        bar.setOnTouchListener { _, e -> drag.dispatchTouchEvent(e) }
        bar.elevation = dp(16).toFloat()
        bar.outlineProvider = null
        r.addView(bar, FrameLayout.LayoutParams(dp(panelWidth()), dp(20), Gravity.TOP or Gravity.LEFT))
        r.viewTreeObserver.addOnPreDrawListener {
            bar.translationX = p.left + p.translationX
            bar.translationY = p.top + p.translationY
            bar.alpha = p.alpha
            true
        }
    }

    /** Slider volume melayang di luar panel, di sisi yang menghadap tengah layar. */
    private fun attachVolume(r: FrameLayout, p: View, music: MusicView, fg: Int) {
        val holder = FrameLayout(this)
        holder.clipChildren = false
        val volume = VolumeView(this, fg)
        holder.addView(volume, FrameLayout.LayoutParams(-1, -1))
        // kaca yang sama dengan panel, termasuk tingkat tembus dari slider Blur
        volume.background = p.background?.constantState?.newDrawable()?.mutate()?.apply {
            alpha = (255 * (100 - blurStrength() * 0.55f) / 100).toInt()
        }
        val width = dp(30)
        val height = dp(184)
        r.addView(holder, 1, FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.LEFT))
        music.onPlaying = { volume.show(it) }
        r.viewTreeObserver.addOnPreDrawListener {
            val left = p.left + p.translationX
            holder.translationX = if (isLeft()) left + p.width + dp(9) else left - dp(9) - width
            holder.translationY = p.top + p.translationY + (p.height - height) / 2f
            holder.alpha = p.alpha
            true
        }
    }

    /** Ikon sparkle di kanan maskot: ketuk 1x chat, 2x pilih AI. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun addAiButton(r: FrameLayout, p: View) {
        val button = TextView(this).apply {
            text = "✦"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(if (prefs().getBoolean("light", true)) 0xFF1B1F2A.toInt() else -1)
            contentDescription = "Asisten AI"
            elevation = dp(15).toFloat()
            outlineProvider = null
        }
        // area chat: kanan slider volume, dari atas panel sampai bawah tombol Rekam
        fun area(): android.graphics.Rect {
            val at = IntArray(2)
            p.getLocationOnScreen(at)
            val row = IntArray(2)
            val quick = r.findViewById<View>(R.id.quickRow)
            quick.getLocationOnScreen(row)
            val gap = dp(46)
            val space = if (isLeft()) screenW() - (at[0] + p.width + gap) else at[0] - gap
            val width = minOf(space - dp(4), dp(300))
            val left = if (isLeft()) at[0] + p.width + gap else at[0] - gap - width
            return android.graphics.Rect(left, at[1], left + width, row[1] + quick.height)
        }
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (aiChat.shown) aiChat.close() else aiChat.show(area())
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val box = area()
                aiChat.choose(box.left, box.top, box.width(), listOf(
                    "Gemini\nCocok untuk baca tangkapan layar (screenshot), gambar, dan pertanyaan detail.",
                    "Groq\nSuper cepat untuk chat teks, merangkum, dan terjemahan bahasa."
                )) { pick ->
                    prefs().edit().putString("ai", if (pick == 1) "groq" else "gemini").apply()
                    aiChat.show(area())
                }
                return true
            }
        })
        button.setOnTouchListener { _, e -> detector.onTouchEvent(e) }
        r.addView(button, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.TOP or Gravity.LEFT))
        r.viewTreeObserver.addOnPreDrawListener {
            button.translationX = p.left + p.translationX + p.width - dp(34)
            button.translationY = p.top + p.translationY + dp(24)
            button.alpha = p.alpha
            true
        }
    }

    /** Sembunyikan panel sebentar, tangkap layar, kembalikan sebagai JPEG base64. */
    private fun shootForAi(done: (String?) -> Unit) {
        if (!Shell.ready()) { toast("Tangkap layar perlu Shizuku"); done(null); return }
        val panel = root
        panel?.visibility = View.INVISIBLE
        aiChat.setVisible(false)
        main.postDelayed({
            Thread {
                val data = capture()?.let { full ->
                    val scale = minOf(1f, 1024f / maxOf(full.width, full.height))
                    val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
                    val out = java.io.ByteArrayOutputStream()
                    small.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                }
                main.post {
                    panel?.visibility = View.VISIBLE
                    aiChat.setVisible(true)
                    done(data)
                }
            }.start()
        }, 150)
    }

    /** Area opsional di bawah jam, dipilih di halaman pengaturan. */
    private fun fillSlot(view: TextView) {
        val text = when (prefs().getInt("slot", 0)) {
            1 -> {
                val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
                if (level < 0 || scale <= 0) ""
                else "Baterai ${level * 100 / scale}%" + if (charging) " · mengisi" else ""
            }
            2 -> SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
            3 -> prefs().getString("note", "").orEmpty()
            else -> ""
        }
        view.text = text
        view.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun fillGrid(r: View, grid: GridLayout, fg: Int) {
        val lens = r.findViewById<View>(R.id.lens)
        val scroll = r.findViewById<ScrollView>(R.id.scroll)
        val itemWidth = (dp(panelWidth()) - dp(12)) / 2
        val iconSize = dp(40) * panelWidth() / 156
        // saat digulir, ScrollView mengambil sentuhan: kapsul tetap mengikuti dari sini
        val follower = LensSpring(lens)
        scroll.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_MOVE && lens.width > 0) {
                follower.follow(e.x - lens.width / 2f, e.y + scroll.scrollY - lens.height / 2f)
            } else if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                follower.hide()
            }
            false
        }
        for (pkg in panelApps()) {
            // nama & ikon disimpan supaya panel berikutnya langsung tampil
            val cached = appCache[pkg] ?: runCatching {
                val info = packageManager.getApplicationInfo(pkg, 0)
                Pair(packageManager.getApplicationLabel(info), packageManager.getApplicationIcon(info))
            }.getOrNull()?.also { appCache[pkg] = it } ?: continue
            val item = LayoutInflater.from(this).inflate(R.layout.item_app, grid, false)
            val icon = item.findViewById<ImageView>(R.id.icon)
            val label = item.findViewById<TextView>(R.id.label)
            item.layoutParams.width = itemWidth
            icon.layoutParams.width = iconSize
            icon.layoutParams.height = iconSize
            label.setTextColor(fg)
            label.text = cached.first
            icon.setImageDrawable(cached.second)
            item.setOnClickListener { main.postDelayed({ hidePanel(); launchApp(pkg) }, 180) }
            glideTouch(item, grid, scroll, lens)
            grid.addView(item)
        }
    }

    /**
     * Ketuk: buka aplikasi. Tahan lalu geser: kotak kaca meluncur mengikuti jari,
     * dan aplikasi yang tersorot dibuka saat jari dilepas.
     */
    private fun glideTouch(item: View, grid: GridLayout, scroll: ScrollView, lens: View) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f
        var holding = false
        var moved = false
        var target: View? = null
        val bubble = LensSpring(lens)

        fun enlarge(view: View?, scale: Float) {
            (view as? ViewGroup)?.getChildAt(0)?.animate()?.scaleX(scale)?.scaleY(scale)
                ?.setInterpolator(OvershootInterpolator(3f))?.setDuration(220)?.start()
        }
        fun lensX(view: View) = (grid.left + view.left + dp(2)).toFloat()
        fun lensY(view: View) = (grid.top + view.top).toFloat()
        fun showLens(view: View) {
            lens.layoutParams = lens.layoutParams.also {
                it.width = view.width - dp(4)
                it.height = view.height
            }
            bubble.show(lensX(view), lensY(view))
        }
        fun glide(view: View) {
            lens.animate().cancel()
            lens.alpha = 1f
            bubble.moveTo(lensX(view), lensY(view))
        }
        fun hideLens() = bubble.hide()
        val hold = Runnable {
            if (!moved && item.isAttachedToWindow) {
                holding = true
                // cegah scroll dan geser-tutup mengambil sentuhan
                item.parent.requestDisallowInterceptTouchEvent(true)
                item.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                enlarge(item, 1.14f)
            }
        }
        item.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    holding = false; moved = false; target = item
                    showLens(item)
                    enlarge(item, 0.9f)
                    main.postDelayed(hold, 220)
                }
                MotionEvent.ACTION_MOVE -> if (holding) {
                    val at = IntArray(2)
                    grid.getLocationOnScreen(at)
                    val x = e.rawX - at[0]
                    val y = e.rawY - at[1]
                    val next = (0 until grid.childCount).map { grid.getChildAt(it) }
                        .firstOrNull { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
                    if (next !== target) {
                        enlarge(target, 1f)
                        target = next
                        if (next != null) {
                            glide(next)
                            enlarge(next, 1.14f)
                            next.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        } else hideLens()
                    }
                    // gulir otomatis di dekat ujung daftar
                    scroll.getLocationOnScreen(at)
                    if (e.rawY < at[1] + dp(20)) scroll.scrollBy(0, -dp(5))
                    else if (e.rawY > at[1] + scroll.height - dp(20)) scroll.scrollBy(0, dp(5))
                } else if (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop) {
                    moved = true
                    main.removeCallbacks(hold)
                    val at = IntArray(2)
                    grid.getLocationOnScreen(at)
                    bubble.follow(
                        e.rawX - at[0] + grid.left - lens.width / 2f,
                        e.rawY - at[1] + grid.top - lens.height / 2f
                    )
                    enlarge(item, 1f)
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(hold)
                    val chosen = target
                    enlarge(chosen, 1f)
                    hideLens()
                    if (!moved) chosen?.performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(hold)
                    enlarge(target, 1f)
                    hideLens()
                }
            }
            true
        }
    }

    private var lastWindow: VirtualWindow? = null

    private fun launchApp(pkg: String?, area: android.graphics.Rect? = null) {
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

        val target = intent.component!!
        val window = if (!virtualWindow.isOpen || virtualWindow.holds(target)) virtualWindow else {
            webWindow.close()
            secondWindow
        }
        window.slot = area
        lastWindow = window
        if (!window.open(target)) startActivity(intent)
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
        minimal.close()
        rebuildOverlay()
        pet?.onScreenChanged()
        virtualWindow.onScreenChanged()
        secondWindow.onScreenChanged()
        // sebagian ROM terlambat memperbarui ukuran layar saat rotasi
        main.postDelayed({ ensureHandle(); pet?.onScreenChanged() }, 400)
    }

    override fun onDestroy() {
        if (!prefs().getBoolean("enabled", false)) stopGuard()
        scheduleRestart(2_000) // tidak melakukan apa-apa kalau panel sengaja dimatikan
        runCatching { unregisterReceiver(screenReceiver) }
        virtualWindow.destroy()
        minimal.destroy()
        LocalMusic.stop()
        secondWindow.destroy()
        webWindow.close()
        aiChat.close()
        minimal.close()
        main.removeCallbacksAndMessages(null)
        removeDock()
        mascot?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        mascot = null
        buddy?.destroy()
        buddy = null
        pet?.destroy()
        pet = null
        picker.close()
        preview.close()
        root?.let { runCatching { wm.removeView(it) } }
        handle?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }
}