package com.example.freeformtest

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Panel tema Minimalist: desain assets/minimal.html, disambungkan ke fungsi asli. */
class MinimalPanel(private val context: Context, private val host: Host) {
    interface Host {
        fun isLeft(): Boolean
        fun launch(pkg: String, area: android.graphics.Rect)
        fun cancelLaunch()
        fun edit()
        fun shot()
        fun record()
        fun leave(dark: Boolean)
        fun closed()
        fun link(url: String)
        fun moved()
    }

    private val wm = context.getSystemService(WindowManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    val shown get() = web != null
    private var launchedAt = 0L
    private var cached: WebView? = null
    private var ready = false
    private var dragging = false
    private var rawX = 0f
    private var rawY = 0f
    private var fromX = 0f
    private var fromY = 0f

    private val poll = object : Runnable {
        override fun run() {
            push()
            main.postDelayed(this, 700)
        }
    }

    private fun controller() = runCatching {
        val list = context.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(context, MediaListener::class.java))
        list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
    }.getOrNull()

    private fun js(code: String) {
        web?.evaluateJavascript(code, null)
    }

    private fun push() {
        val media = controller()
        val state = JSONObject()
            .put("playing", media?.playbackState?.state == PlaybackState.STATE_PLAYING)
            .put("title", media?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Tidak ada musik")
            .put("artist", media?.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "")
            .put("pos", media?.playbackState?.position ?: 0L)
            .put("dur", media?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
            .put("vol", audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 /
                audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
            .put("recording", RecorderService.recording)
        LocalMusic.player?.let { player ->
            val song = LocalMusic.songs.getOrNull(LocalMusic.index) ?: return@let
            runCatching {
                state.put("playing", player.isPlaying).put("title", song.title).put("artist", song.artist)
                    .put("pos", player.currentPosition).put("dur", player.duration)
            }
        }
        js("window.sync && sync($state)")
    }

    private fun apps(): String {
        val pm = context.packageManager
        val list = JSONArray()
        for (pkg in context.panelApps()) runCatching {
            val info = pm.getApplicationInfo(pkg, 0)
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            pm.getApplicationIcon(info).apply { setBounds(0, 0, 96, 96) }.draw(Canvas(bitmap))
            val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            list.put(
                JSONObject().put("pkg", pkg).put("label", pm.getApplicationLabel(info).toString())
                    .put("icon", "data:image/png;base64," + Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP))
            )
        }
        return list.toString()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun show() {
        if (web != null) return
        val view = cached ?: create().also { cached = it }
        view.alpha = 0f // baru terlihat setelah ukurannya final
        view.onResume()
        val params = WindowManager.LayoutParams(
            -1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            windowAnimations = 0
        }
        wm.addView(view, params)
        web = view
        if (ready) layout()
    }

    /** Muat halaman lebih dulu supaya buka pertama tidak tersendat. */
    fun preload() {
        if (cached == null) cached = create()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): WebView {
        val view = object : WebView(context) {
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                rawX = event.rawX
                rawY = event.rawY
                if (!dragging) return super.dispatchTouchEvent(event)
                val params = layoutParams as WindowManager.LayoutParams
                if (event.actionMasked == android.view.MotionEvent.ACTION_MOVE) {
                    params.x = (rawX - fromX).toInt()
                    params.y = (rawY - fromY).toInt()
                    wm.updateViewLayout(this, params)
                    return true
                }
                if (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                    event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                    dragging = false
                    dock(this, params)
                }
                return super.dispatchTouchEvent(event)
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) close()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        view.setBackgroundColor(Color.TRANSPARENT)
        view.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.addJavascriptInterface(Bridge(), "Android")
        view.loadUrl("file:///android_asset/minimal.html")
        return view
    }

    /** Ukuran, posisi, dan tinggi mengikuti panel Light/Dark terakhir. */
    private fun layout() {
        val metrics = context.resources.displayMetrics
        val screen = wm.maximumWindowMetrics.bounds.height()
        val top = context.prefs().getInt("panel_top", (screen * 0.14f).toInt()) / metrics.density
        val height = context.prefs().getInt("panel_h", (screen * 0.62f).toInt()) / metrics.density
        js("setApps(${apps()});place(${!host.isLeft()},${top.toInt()},${height.toInt()})")
        main.removeCallbacks(poll)
        main.post(poll)
    }

    /** Lepas: panel menempel ke sisi terdekat di ketinggian baru (sama seperti Light/Dark). */
    private fun dock(view: WebView, params: WindowManager.LayoutParams) {
        val screen = wm.maximumWindowMetrics.bounds
        val d = context.resources.displayMetrics.density
        val oldTop = context.prefs().getInt("panel_top", (screen.height() * 0.14f).toInt())
        val top = (oldTop + params.y).coerceIn((24 * d).toInt(), (screen.height() * 0.4f).toInt())
        context.prefs().edit()
            .putBoolean("panel_left", rawX < screen.width() / 2)
            .putInt("panel_top", top)
            .putFloat("handle_y", (top + 100 * d) / screen.height())
            .apply()
        view.alpha = 0f
        params.x = 0
        params.y = 0
        wm.updateViewLayout(view, params)
        layout()
        host.moved()
    }

    fun destroy() {
        close()
        cached?.destroy()
        cached = null
        ready = false
    }

    fun close() {
        val view = web ?: return
        web = null
        dragging = false
        main.removeCallbacks(poll)
        view.evaluateJavascript("window.reset && reset()", null)
        view.onPause()
        runCatching { wm.removeViewImmediate(view) }
        host.closed()
    }

    inner class Bridge {
        private fun ui(action: () -> Unit) {
            main.post(action)
        }

        @JavascriptInterface fun ready() = ui {
            ready = true
            if (web != null) layout()
        }
        @JavascriptInterface fun shown() = ui {
            web?.animate()?.alpha(1f)?.setDuration(140)?.start()
        }
        @JavascriptInterface fun drag() = ui {
            fromX = rawX
            fromY = rawY
            dragging = true
        }
        @JavascriptInterface fun songs() {
            Thread {
                val list = LocalMusic.load(context)
                ui { js("setSongs($list)") }
            }.start()
        }
        @JavascriptInterface fun permit() = ui {
            this@MinimalPanel.close()
            context.startActivity(android.content.Intent(context, AudioPermissionActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        @JavascriptInterface fun play(index: Int) = ui { LocalMusic.play(context, index) }
        @JavascriptInterface fun speed(index: Int) = ui {
            val song = LocalMusic.songs.getOrNull(index) ?: return@ui
            LocalMusic.stop()
            this@MinimalPanel.close()
            context.openInSpeedChanger(song)
        }
        @JavascriptInterface fun eq(values: String) = ui {
            val array = JSONArray(values)
            val bands = FloatArray(array.length()) { array.getDouble(it).toFloat() }
            if (!LocalMusic.equalize(bands)) js("eqNote()")
        }
        // panel tetap terbuka; jendela muncul di sampingnya
        @JavascriptInterface fun launch(pkg: String, left: Int, width: Int) = ui {
            val d = context.resources.displayMetrics.density
            launchedAt = android.os.SystemClock.elapsedRealtime()
            host.launch(pkg, android.graphics.Rect((left * d).toInt(), 0, ((left + width) * d).toInt(), 0))
        }
        @JavascriptInterface fun edit() = ui { close(); host.edit() }
        @JavascriptInterface fun shot() = ui { close(); host.shot() }
        @JavascriptInterface fun record() = ui { close(); host.record() }
        @JavascriptInterface fun leave(dark: Boolean) = ui { host.leave(dark) }
        @JavascriptInterface fun close() = ui {
            // diketuk di luar saat jendela baru saja dibuka: batalkan juga
            if (android.os.SystemClock.elapsedRealtime() - launchedAt < 900) host.cancelLaunch()
            this@MinimalPanel.close()
        }
        @JavascriptInterface fun link(url: String) = ui { host.link(url) }
        @JavascriptInterface fun haptic() = ui {
            web?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
        @JavascriptInterface fun toggleFloat() = ui {
            context.prefs().edit().putBoolean("float", !context.prefs().getBoolean("float", true)).apply()
            android.widget.Toast.makeText(
                context, "Floating window " + if (context.prefs().getBoolean("float", true)) "aktif" else "mati",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
        @JavascriptInterface fun media(index: Int) = ui {
            // lagu dari daftar panel dikendalikan langsung
            if (LocalMusic.player != null) {
                if (index == 1) LocalMusic.toggle() else LocalMusic.play(context, LocalMusic.index + index - 1)
                return@ui
            }
            val codes = intArrayOf(
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT
            )
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, codes[index]))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, codes[index]))
        }
        @JavascriptInterface fun seek(part: Float) = ui {
            LocalMusic.player?.let { it.seekTo((it.duration * part).toInt()); return@ui }
            val media = controller() ?: return@ui
            val length = media.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: return@ui
            media.transportControls.seekTo((length * part).toLong())
        }
        @JavascriptInterface fun volume(percent: Int) = ui {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (percent * max + 50) / 100, 0)
        }
        @JavascriptInterface fun ask(ai: String, prompt: String) {
            Thread {
                val reply = AiHelper.ask(context, ai == "groq", prompt, null)
                ui { js("aiReply(${JSONObject.quote(reply)})") }
            }.start()
        }
    }
}
