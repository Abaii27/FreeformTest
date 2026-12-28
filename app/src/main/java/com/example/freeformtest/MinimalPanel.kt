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
        fun leave()
        fun closed()
        fun link(url: String)
    }

    private val wm = context.getSystemService(WindowManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    val shown get() = web != null
    private var launchedAt = 0L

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
        val view = object : WebView(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) close()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        view.setBackgroundColor(Color.TRANSPARENT)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.addJavascriptInterface(Bridge(), "Android")
        view.loadUrl("file:///android_asset/minimal.html")
        val params = WindowManager.LayoutParams(
            -1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply { softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE }
        wm.addView(view, params)
        web = view
    }

    fun close() {
        val view = web ?: return
        web = null
        main.removeCallbacks(poll)
        runCatching { wm.removeView(view) }
        view.destroy()
        host.closed()
    }

    inner class Bridge {
        private fun ui(action: () -> Unit) {
            main.post(action)
        }

        @JavascriptInterface fun ready() = ui {
            val height = wm.maximumWindowMetrics.bounds.height() / context.resources.displayMetrics.density
            js("setApps(${apps()});place(${!host.isLeft()},${(height * 0.1f).toInt()})")
            main.removeCallbacks(poll)
            main.post(poll)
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
        @JavascriptInterface fun leave() = ui { host.leave() }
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
            val codes = intArrayOf(
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT
            )
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, codes[index]))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, codes[index]))
        }
        @JavascriptInterface fun seek(part: Float) = ui {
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
