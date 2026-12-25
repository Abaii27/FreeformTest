package com.example.freeformtest

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle

/** Meminta izin rekam layar dari sistem, lalu menyalakan RecorderService. */
class RecordPermissionActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (s == null) {
            val manager = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(manager.createScreenCaptureIntent(), 1)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && data != null) {
            startForegroundService(
                Intent(this, RecorderService::class.java)
                    .putExtra("code", resultCode).putExtra("data", data)
            )
        }
        finish()
    }
}
