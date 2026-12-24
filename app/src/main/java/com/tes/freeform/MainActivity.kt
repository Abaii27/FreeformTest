package com.tes.freeform

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var forceStop: CheckBox
    private var shell: IShellService? = null
    private var binding = false

    private val serviceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, ShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .version(1)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            binding = false
            if (binder != null && binder.pingBinder()) shell = IShellService.Stub.asInterface(binder)
            refresh()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binding = false
            shell = null
            refresh()
        }
    }

    private val onBinder = Shizuku.OnBinderReceivedListener { connect() }
    private val onDead = Shizuku.OnBinderDeadListener {
        shell = null
        binding = false
        refresh()
    }
    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, _ -> connect() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        status = TextView(this).apply { textSize = 16f }
        root.addView(status)

        button(root, "Minta Izin Shizuku") { requestShizuku() }
        button(root, "Aktifkan Mode Freeform") {
            run(
                "settings put global enable_freeform_support 1",
                "settings put global force_resizable_activities 1",
                "settings put global enable_non_resizable_multi_window 1",
                "settings get global enable_freeform_support"
            )
        }
        button(root, "Kembalikan Setelan (hapus)") {
            run(
                "settings delete global enable_freeform_support",
                "settings delete global force_resizable_activities",
                "settings delete global enable_non_resizable_multi_window"
            )
        }

        forceStop = CheckBox(this).apply { text = "Tutup paksa aplikasi target dulu (-S)" }
        root.addView(forceStop)

        button(root, "Buka WhatsApp (freeform)") { openFreeform("com.whatsapp") }
        button(root, "Buka Pengaturan (freeform)") { openFreeform("com.android.settings") }
        button(root, "Buka Browser (freeform)") { openFreeform(browserPackage()) }
        button(root, "Tes Jendela Overlay") { showOverlay() }

        log = TextView(this).apply {
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(0, 24, 0, 0)
        }
        root.addView(log)
        setContentView(ScrollView(this).apply { addView(root) })

        Shizuku.addBinderReceivedListenerSticky(onBinder)
        Shizuku.addBinderDeadListener(onDead)
        Shizuku.addRequestPermissionResultListener(onPermission)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        connect()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(onBinder)
        Shizuku.removeBinderDeadListener(onDead)
        Shizuku.removeRequestPermissionResultListener(onPermission)
        if (Shizuku.pingBinder()) Shizuku.unbindUserService(serviceArgs, connection, true)
        super.onDestroy()
    }

    private fun button(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
        })
    }

    private fun hasPermission() =
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    private fun connect() {
        if (shell == null && !binding && hasPermission()) {
            binding = true
            Shizuku.bindUserService(serviceArgs, connection)
        }
        refresh()
    }

    private fun refresh() {
        val state = when {
            !Shizuku.pingBinder() -> "Belum Terhubung (Shizuku tidak berjalan)"
            !hasPermission() -> "Belum Terhubung (izin belum diberikan)"
            shell == null -> "Menghubungkan..."
            else -> "Terhubung"
        }
        val feature = packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
        status.text = "Shizuku: $state\nAndroid ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})" +
            "\nFitur freeform dilaporkan sistem: ${if (feature) "Ya" else "Tidak"}"
    }

    private fun requestShizuku() {
        when {
            !Shizuku.pingBinder() -> toast("Jalankan dulu aplikasi Shizuku")
            hasPermission() -> connect()
            else -> Shizuku.requestPermission(1)
        }
    }

    private fun run(vararg commands: String) {
        val service = shell ?: return toast("Shizuku belum terhubung")
        thread {
            val result = commands.joinToString("\n\n") {
                try { service.exec(it) } catch (e: Exception) { "GAGAL: ${e.message}" }
            }
            runOnUiThread { log.text = result }
        }
    }

    private fun browserPackage(): String? {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        val name = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
        // "android" berarti belum ada browser default
        return if (name == null || name == "android") "com.android.chrome" else name
    }

    private fun openFreeform(pkg: String?) {
        val component = pkg?.let { packageManager.getLaunchIntentForPackage(it)?.component }
            ?: return toast("Aplikasi $pkg tidak ditemukan")
        val stop = if (forceStop.isChecked) "-S " else ""
        // 5 = WINDOWING_MODE_FREEFORM, 0x10000000 = FLAG_ACTIVITY_NEW_TASK
        run("am start $stop--windowingMode 5 -f 0x10000000 -n '${component.flattenToString()}'")
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Izinkan 'Tampil di atas aplikasi lain', lalu ketuk lagi")
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        startService(Intent(this, OverlayService::class.java))
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}

