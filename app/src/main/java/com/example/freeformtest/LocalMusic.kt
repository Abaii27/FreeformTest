package com.example.freeformtest

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import org.json.JSONArray
import kotlin.math.roundToInt

/** Lagu lokal dari MediaStore, pemutar bawaan panel, dan ekualizer. */
object LocalMusic {
    class Song(val uri: Uri, val title: String, val artist: String)

    var songs = listOf<Song>()
        private set
    var index = -1
        private set
    var player: MediaPlayer? = null
        private set
    private var own: Equalizer? = null
    private var global: Equalizer? = null
    private var bands: FloatArray? = null

    val permission get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun allowed(c: Context) = c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun load(c: Context): String {
        if (!allowed(c)) return "null"
        val list = ArrayList<Song>()
        runCatching {
            c.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST),
                "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} ASC"
            )?.use {
                while (it.moveToNext() && list.size < 300) {
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it.getLong(0))
                    list.add(Song(uri, it.getString(1) ?: "Tanpa judul", it.getString(2) ?: ""))
                }
            }
        }
        songs = list
        return JSONArray(list.map { JSONArray().put(it.title).put(it.artist) }).toString()
    }

    fun play(c: Context, position: Int) {
        if (songs.isEmpty()) return
        stop()
        index = (position + songs.size) % songs.size
        val next = MediaPlayer()
        runCatching {
            next.setDataSource(c.applicationContext, songs[index].uri)
            next.setOnPreparedListener { it.start() }
            next.setOnCompletionListener { play(c, index + 1) }
            next.prepareAsync()
            player = next
            own = runCatching { Equalizer(0, next.audioSessionId) }.getOrNull()
            apply(own)
        }.onFailure { next.release() }
    }

    fun toggle() {
        val current = player ?: return
        if (current.isPlaying) current.pause() else current.start()
    }

    fun stop() {
        own?.release()
        own = null
        player?.release()
        player = null
    }

    private fun apply(equalizer: Equalizer?) {
        val wanted = bands ?: return
        val e = equalizer ?: return
        runCatching {
            val count = e.numberOfBands.toInt()
            val (low, high) = e.bandLevelRange.let { it[0].toInt() to it[1].toInt() }
            for (i in 0 until count) {
                val source = (i * (wanted.size - 1f) / maxOf(1, count - 1)).roundToInt()
                e.setBandLevel(i.toShort(), (wanted[source] * 100).roundToInt().coerceIn(low, high).toShort())
            }
            e.enabled = true
        }
    }

    /** false = sesi audio global ditolak, ekualizer hanya berlaku untuk lagu dari daftar. */
    fun equalize(values: FloatArray): Boolean {
        bands = values
        apply(own)
        if (player != null) return true
        if (global == null) global = runCatching { Equalizer(0, 0) }.getOrNull()
        apply(global)
        return global != null
    }
}

class AudioPermissionActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (s == null) requestPermissions(arrayOf(LocalMusic.permission), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        finish()
    }
}

/** Buka lagu di Music Speed Changer kalau ada, kalau tidak di pemutar lain. */
fun Context.openInSpeedChanger(song: LocalMusic.Song) {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(song.uri, "audio/*")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { startActivity(Intent(intent).setPackage("com.smp.musicspeed")) }
        .onFailure { runCatching { startActivity(intent) } }
}
