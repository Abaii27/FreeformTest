package com.example.freeformtest

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Berjalan di proses Shizuku (UID 2000). Shizuku memanggil constructor(Context). */
class VirtualDisplayService : IVirtualDisplayService.Stub() {

    private var error = ""
    override fun lastError() = error

    private val thread = HandlerThread("vd-thread").apply { start() }
    private val handler = Handler(thread.looper)
    private val displays = HashMap<Int, VirtualDisplay>()

    /** Context dibuat saat dibutuhkan, supaya service tetap bisa tersambung kalau ini gagal. */
    private val shellContext: Context by lazy {
        val cls = Class.forName("android.app.ActivityThread")
        var current = cls.getMethod("currentActivityThread").invoke(null)
        if (current == null) {
            val ctor = cls.getDeclaredConstructor()
            ctor.isAccessible = true
            current = ctor.newInstance()
            cls.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, current)
            cls.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(current, true)
        }
        val base = cls.getMethod("getSystemContext").invoke(current) as Context
        // Identitas harus com.android.shell agar cocok dengan UID 2000
        object : ContextWrapper(base) {
            override fun getPackageName() = "com.android.shell"
            override fun getOpPackageName() = "com.android.shell"
            override fun getAttributionSource(): AttributionSource =
                AttributionSource.Builder(2000).setPackageName("com.android.shell").build()
        }
    }

    private fun <T> onThread(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        handler.post(task)
        return task.get(10, TimeUnit.SECONDS)
    }

    override fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int): Int = try {
        onThread {
            val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            ctor.isAccessible = true
            val dm = ctor.newInstance(shellContext)
            // PUBLIC, PRESENTATION, OWN_CONTENT_ONLY, SUPPORTS_TOUCH, ROTATES_WITH_CONTENT,
            // DESTROY_CONTENT, TRUSTED, OWN_DISPLAY_GROUP, ALWAYS_UNLOCKED, TOUCH_FEEDBACK_DISABLED
            val flags = 1 or 2 or 8 or (1 shl 6) or (1 shl 7) or (1 shl 8) or
                (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 13)
            fun make(f: Int) =
                dm.createVirtualDisplay("SmartPanelVD", width, height, dpi, surface, f, null, handler)
            // kalau ROM menolak flag khusus, coba lagi dengan flag dasar
            val vd = runCatching { make(flags) }.getOrNull() ?: make(1 or 2 or 8 or (1 shl 6))
                ?: error("createVirtualDisplay mengembalikan null")
            val id = vd.display.displayId
            displays[id] = vd
            id
        }
    } catch (e: Exception) {
        Log.e(TAG, "createDisplay gagal", e)
        val cause = generateSequence<Throwable>(e) { it.cause }.last()
        error = "${cause.javaClass.simpleName}: ${cause.message}"
        -1
    }

    override fun startApp(component: String, displayId: Int): String = try {
        val process = ProcessBuilder(
            "am", "start", "--display", displayId.toString(), "-f", "0x10000000", "-n", component
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        "$output\n[exit ${process.waitFor()}]"
    } catch (e: Exception) {
        Log.e(TAG, "startApp gagal", e)
        "Error: ${e.message}"
    }

    /** Kalau keluaran tidak dikenali, anggap aplikasi masih ada supaya tidak diapa-apakan. */
    override fun hasVisibleApp(displayId: Int): Boolean = try {
        val process = ProcessBuilder("am", "stack", "list").redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        val tasks = output.split("RootTask id=").drop(1)
        tasks.isEmpty() || tasks.any {
            Regex("displayId=$displayId\\b").containsMatchIn(it) && it.contains("visible=true")
        }
    } catch (e: Exception) {
        Log.e(TAG, "hasVisibleApp gagal", e)
        true
    }

    override fun injectTouch(event: MotionEvent, displayId: Int) {
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        inject(event, displayId)
        event.recycle()
    }

    override fun sendBack(displayId: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val key = KeyEvent(now, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK, 0)
            key.source = InputDevice.SOURCE_KEYBOARD
            inject(key, displayId)
        }
    }

    private fun inject(event: InputEvent, displayId: Int) {
        try {
            event.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(event, displayId)
            val cls = Class.forName("android.hardware.input.InputManager")
            val manager = cls.getMethod("getInstance").invoke(null)
            cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
                .invoke(manager, event, 0) // 0 = async
        } catch (e: Exception) {
            Log.e(TAG, "inject gagal", e)
        }
    }

    override fun releaseDisplay(displayId: Int) {
        onThread { displays.remove(displayId)?.release() }
    }

    override fun destroy() {
        onThread { displays.values.forEach { it.release() }; displays.clear() }
        thread.quitSafely()
        exitProcess(0)
    }

    private companion object { const val TAG = "VirtualDisplayService" }
}
