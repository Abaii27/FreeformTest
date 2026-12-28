package com.example.freeformtest

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.*
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

/** Satu jendela mengambang berisi satu aplikasi. Panggil dari main thread. */
class VirtualWindow(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var root: View? = null
    private var service: IVirtualDisplayService? = null
    private var surface: Surface? = null
    @Volatile private var displayId = -1
    private var width = 0
    private var height = 0
    private var dpi = 0
    private var component: ComponentName? = null
    private var status: TextView? = null
    private var bound = false

    private val args = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, VirtualDisplayService::class.java.name)
    ).daemon(false).processNameSuffix("vd").version(5)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) return fail("Service Shizuku tidak merespons")
            service = IVirtualDisplayService.Stub.asInterface(binder)
            say("2/4 Service Shizuku tersambung")
            startDisplay()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            close()
        }
    }

    /** Geseran posisi awal untuk jendela kedua. */
    var offset = 0
    /** Ruang di samping panel Minimalist (null = posisi biasa). */
    var slot: android.graphics.Rect? = null
    val isOpen get() = root != null
    fun holds(target: ComponentName) = isOpen && component?.packageName == target.packageName

    fun open(target: ComponentName): Boolean {
        close()
        val ready = runCatching {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!ready) return false
        component = target
        show(target)
        if (service?.asBinder()?.pingBinder() == true) {
            startDisplay()
            return true
        }
        val opened = root
        main.postDelayed({
            if (root === opened && service == null) say(
                "Service tidak tersambung setelah 10 detik.\nStop lalu Start Shizuku, kemudian coba lagi."
            )
        }, 10_000)
        runCatching { Shizuku.bindUserService(args, connection); bound = true }
            .onFailure { say("Gagal menyambung: ${it.message}") }
        return true
    }

    private fun say(text: String) {
        status?.apply { visibility = View.VISIBLE; this.text = text }
    }

    fun destroy() {
        close()
        if (bound) runCatching { Shizuku.unbindUserService(args, connection, true) }
        bound = false
        service = null
    }

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    private fun show(target: ComponentName) {
        val metrics = context.resources.displayMetrics
        val screen = wm.maximumWindowMetrics.bounds
        val landscape = screen.width() > screen.height()
        // 70dp = bar judul + bar tombol
        val normalW = (screen.width() * if (landscape) 0.35f else 0.65f).toInt()
        val viewW = slot?.let { minOf(normalW, maxOf(dp(150), it.width() - dp(20))) } ?: normalW
        val viewH = (screen.height() * if (landscape) 0.88f else 0.43f).toInt() - dp(70)
        width = maxOf(viewW, 720)
        height = width * viewH / viewW
        // aplikasi melihat layar selebar 360dp, sehingga hurufnya tidak gepeng
        dpi = width * 160 / 360

        val card = LayoutInflater.from(context).inflate(R.layout.virtual_window, FrameLayout(context), false)
        // ruang di sekeliling kartu untuk bayangan lembut
        focusedInside = true
        ghost = 1f
        hidden = false
        val view = object : FrameLayout(context) {
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) focusedInside = true
                // sentuhan di luar saat keyboard belum muncul = fokus pindah ke luar
                else if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && !keyboardShown) focusedInside = false
                applyGhost(this)
                return super.dispatchTouchEvent(e)
            }
        }.apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            clipToPadding = false
            addView(card)
        }
        val blurOk = wm.isCrossWindowBlurEnabled
        frame = card
        applyStyle()
        card.elevation = dp(7).toFloat()
        card.clipToOutline = true

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // sisi kiri; di portrait sedikit di bawah bagian atas
            x = slot?.let { maxOf(0, it.left - dp(8) + offset / 3) } ?: offset
            // tanpa animasi keluar bawaan sistem, supaya tidak berkedip saat ditutup
            windowAnimations = 0
            y = (if (landscape) dp(4) else (screen.height() * 0.09f).toInt()) + offset
        }

        val pm = context.packageManager
        runCatching {
            val info = pm.getApplicationInfo(target.packageName, 0)
            view.findViewById<ImageView>(R.id.appIcon).setImageDrawable(pm.getApplicationIcon(info))
            view.findViewById<TextView>(R.id.appTitle).text = pm.getApplicationLabel(info)
        }

        status = view.findViewById(R.id.status)
        status?.layoutParams = status?.layoutParams?.also { it.width = viewW }
        say("1/4 Menyambung ke Shizuku...")

        val mover = WindowMover(wm, view, params)
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        var lastX = 0f; var lastY = 0f; var lastT = 0L; var vx = 0f; var vy = 0f
        fun limitX(value: Float) =
            value.coerceIn(dp(48).toFloat() - view.width, (metrics.widthPixels - dp(48)).toFloat())
        fun limitY(value: Float) = value.coerceIn(0f, (metrics.heightPixels - dp(48)).toFloat())
        view.findViewById<View>(R.id.titleBar).setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mover.sync()
                    startX = params.x; startY = params.y; touchX = e.rawX; touchY = e.rawY
                    lastX = e.rawX; lastY = e.rawY; lastT = e.eventTime; vx = 0f; vy = 0f
                    view.animate().scaleX(0.94f).scaleY(0.94f).alpha(0.92f).setDuration(150).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dt = (e.eventTime - lastT).coerceAtLeast(1L)
                    vx = (e.rawX - lastX) / dt * 1000f
                    vy = (e.rawY - lastY) / dt * 1000f
                    lastX = e.rawX; lastY = e.rawY; lastT = e.eventTime
                    mover.to(limitX(startX + e.rawX - touchX), limitY(startY + e.rawY - touchY))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // lemparan: meluncur sedikit sesuai kecepatan jari
                    val fling = if (e.eventTime - lastT < 80) 0.1f else 0f
                    mover.to(
                        limitX(startX + e.rawX - touchX + vx * fling),
                        limitY(startY + e.rawY - touchY + vy * fling), 14f
                    )
                    view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220).start()
                }
            }
            true
        }

        val body = view.findViewById<View>(R.id.body)
        view.findViewById<View>(R.id.btnMin).setOnClickListener {
            body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        view.findViewById<View>(R.id.btnClose).setOnClickListener { button ->
            button.isEnabled = false
            view.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(180)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction {
                    view.visibility = View.INVISIBLE
                    // beri satu-dua frame sebelum jendela dilepas
                    view.postDelayed({ if (root === view) close() }, 40)
                }.start()
        }

        val texture = view.findViewById<TextureView>(R.id.texture)
        texture.layoutParams = texture.layoutParams.also { it.width = viewW; it.height = viewH }
        val ratio = viewW.toFloat() / viewH
        fun resize(wanted: Float) {
            val bounds = wm.maximumWindowMetrics.bounds
            val maxW = minOf(bounds.width() * 0.96f, (bounds.height() * 0.92f - dp(70)) * ratio)
            val minW = minOf(maxOf(dp(150).toFloat(), dp(130) * ratio), maxW)
            val w = wanted.coerceIn(minW, maxW)
            texture.layoutParams = texture.layoutParams.also {
                it.width = w.toInt()
                it.height = (w / ratio).toInt()
            }
        }
        onResizeNeeded = {
            resize(texture.layoutParams.width.toFloat())
            val bounds = wm.maximumWindowMetrics.bounds
            params.x = params.x.coerceIn(0, maxOf(0, bounds.width() - texture.layoutParams.width))
            params.y = params.y.coerceIn(0, maxOf(0, bounds.height() - texture.layoutParams.height - dp(70)))
            runCatching { wm.updateViewLayout(view, params) }
        }
        var startWidth = 0f; var fromX = 0f; var fromY = 0f
        view.findViewById<View>(R.id.btnResize).setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startWidth = texture.layoutParams.width.toFloat()
                    fromX = e.rawX; fromY = e.rawY
                }
                // geser mendatar maupun tegak mengubah lebar dan tinggi serentak
                MotionEvent.ACTION_MOVE ->
                    resize(startWidth + ((e.rawX - fromX) + (e.rawY - fromY) * ratio) / 2)
            }
            true
        }
        view.findViewById<View>(R.id.btnBigger).setOnClickListener { resize(texture.layoutParams.width * 1.15f) }
        view.findViewById<View>(R.id.btnSmaller).setOnClickListener { resize(texture.layoutParams.width * 0.87f) }

        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                st.setDefaultBufferSize(width, height)
                surface = Surface(st)
                startDisplay()
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                st.setDefaultBufferSize(width, height)
            }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                status?.visibility = View.GONE // gambar sudah masuk
            }
        }
        texture.setOnTouchListener { v, e -> forward(e, v); true }

        wm.addView(view, params)
        root = view
        watchKeyboard(view)
        // animasi morph: mekar dari ikon kecil
        view.alpha = 0f
        view.scaleX = 0.2f
        view.scaleY = 0.12f
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(340)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.1f)).start()
    }

    private var onResizeNeeded: () -> Unit = {}

    private var focusedInside = true
    private var keyboardShown = false
    private var ghost = 1f

    /** Mengetik di luar jendela: jendela jadi tembus pandang. */
    private var area: android.graphics.Rect? = null
    private var hidden = false
    private var frame: View? = null

    /** Saat menutupi baris yang diketik: jadi liquid glass tembus pandang, tetap terlihat. */
    private fun applyGhost(view: View) {
        val outside = keyboardShown && !focusedInside
        val covering = outside && if (PanelAccessibilityService.connected) {
            area?.let { typing ->
                val at = IntArray(2)
                frame?.getLocationOnScreen(at)
                val box = android.graphics.Rect(at[0], at[1], at[0] + (frame?.width ?: 0), at[1] + (frame?.height ?: 0))
                android.graphics.Rect.intersects(box, typing)
            } == true
        } else true
        if (covering != hidden) {
            hidden = covering
            applyStyle()
        }
        val target = if (covering) 0.42f else 1f
        if (target != ghost) {
            ghost = target
            view.animate().alpha(target).setStartDelay(0).setDuration(240).start()
        }
    }

    /** Bingkai mengikuti tema, saklar Liquid Glass, dan slider Blur. */
    fun applyStyle() {
        val card = frame ?: return
        val dark = !context.prefs().getBoolean("light", true)
        val liquid = hidden || context.prefs().getBoolean("liquid", false)
        val strength = context.prefs().getInt("blur", 55)
        val alpha = if (liquid) (if (dark) 0xA6 else 0x99) else 0xF2 - strength * 7 / 10
        card.background = android.graphics.drawable.GradientDrawable().apply {
            setColor((alpha shl 24) or (if (dark) 0x121317 else 0xEDEFF4))
            cornerRadius = dp(24).toFloat()
        }
        val density = context.resources.displayMetrics.density
        card.foreground = if (liquid) {
            GlassDrawable(dark, dp(24).toFloat(), density, liquid = true, rimOnly = true)
        } else context.getDrawable(R.drawable.window_frame)
        val ink = if (dark) -1 else 0xFF1B1F2A.toInt()
        fun tint(view: View) {
            if (view is TextView && view.id != R.id.status) view.setTextColor(ink)
            if (view is ViewGroup) for (i in 0 until view.childCount) tint(view.getChildAt(i))
        }
        tint(card)
    }

    // tema bisa diganti dari panel maupun halaman pengaturan
    private val styleListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "light" || key == "liquid" || key == "blur") frame?.post { applyStyle() }
    }

    init {
        context.prefs().registerOnSharedPreferenceChangeListener(styleListener)
    }

    private fun watchKeyboard(view: View) {
        Thread {
            while (root === view) {
                val output = Shell.bytes("sh", "-c", "dumpsys input_method | grep -m1 mInputShown")
                val shown = output != null && String(output).contains("mInputShown=true")
                val typing = if (shown) PanelAccessibilityService.typingArea() else null
                view.post {
                    keyboardShown = shown
                    area = typing
                    if (root === view) applyGhost(view)
                }
                Thread.sleep(350)
            }
        }.start()
    }

    /** Layar diputar: jendela disesuaikan tanpa mengubah rasionya. */
    fun onScreenChanged() {
        if (root != null) onResizeNeeded()
    }

    /** Dipanggil dua kali (service siap dan surface siap); jalan saat keduanya ada. */
    private fun startDisplay() {
        val svc = service ?: return
        val out = surface ?: return
        val target = component ?: return
        if (displayId >= 0) return
        displayId = runCatching { svc.createDisplay(out, width, height, dpi) }.getOrDefault(-1)
        if (displayId < 0) return say("Gagal membuat Virtual Display:\n" +
            runCatching { svc.lastError() }.getOrDefault("tidak diketahui"))
        say("3/4 Display #$displayId dibuat, membuka aplikasi...")
        val id = displayId
        Thread {
            val result = runCatching { svc.startApp(target.flattenToString(), id) }
                .getOrElse { "Error: ${it.message}" }
            main.post {
                if (displayId == id && status?.visibility == View.VISIBLE) {
                    say("4/4 Display #$id, menunggu gambar.\n$result")
                }
            }
        }.start()
    }

    /** Ubah koordinat view menjadi koordinat Virtual Display, termasuk multi-touch. */
    private fun forward(e: MotionEvent, view: View) {
        val svc = service ?: return
        if (displayId < 0 || view.width == 0) return
        val props = Array(e.pointerCount) { i ->
            MotionEvent.PointerProperties().also { e.getPointerProperties(i, it) }
        }
        val coords = Array(e.pointerCount) { i ->
            MotionEvent.PointerCoords().also {
                e.getPointerCoords(i, it)
                it.x *= width.toFloat() / view.width
                it.y *= height.toFloat() / view.height
            }
        }
        val copy = MotionEvent.obtain(
            e.downTime, e.eventTime, e.action, e.pointerCount, props, coords,
            e.metaState, e.buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        runCatching { svc.injectTouch(copy, displayId) }
        copy.recycle()
    }

    private fun fail(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        close()
    }

    fun close() {
        val svc = service
        val view = root; root = null
        if (view != null) runCatching { wm.removeViewImmediate(view) }
        if (displayId >= 0) {
            val id = displayId
            displayId = -1
            Thread { runCatching { svc?.releaseDisplay(id) } }.start()
        }
        // surface lama harus dibuang, kalau tidak jendela berikutnya kosong
        surface?.release()
        surface = null
        status = null
    }
}
