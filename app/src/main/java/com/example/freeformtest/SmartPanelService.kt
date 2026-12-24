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

    val cn = intent.component!!.flattenToString()
    Thread {
        // Tambahkan --display 0 dan -f 0x10008000 (NEW_TASK + MULTIPLE_TASK)
        // agar sistem mau membuka jendela freeform baru
        val ok = Shell.run(
            "am", "start",
            "--windowingMode", "5",
            "--display", "0",
            "-f", "0x10008000",
            "-n", cn
        )
        if (!ok) {
            main.post {
                toast("Floating gagal, dibuka normal")
                startActivity(intent)
            }
        }
    }.start()
}