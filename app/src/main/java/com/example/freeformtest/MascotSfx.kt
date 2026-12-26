package com.example.freeformtest

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock

class MascotSfx(context: Context) {
    private val pool = SoundPool.Builder()
        .setMaxStreams(1)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private val day = load(context, "momi_pip")
    private val night = load(context, "nova_chime")
    private var lastPlay = 0L

    private fun load(context: Context, name: String): Int {
        val id = context.resources.getIdentifier(name, "raw", context.packageName)
        return if (id != 0) pool.load(context, id, 1) else 0
    }

    fun play(dark: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPlay < 500) return
        lastPlay = now
        pool.play(if (dark) night else day, 0.6f, 0.6f, 1, 0, 1f)
    }

    fun pause() = pool.autoPause()
    fun resume() = pool.autoResume()
    fun release() = pool.release()
}
