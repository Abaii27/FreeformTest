package com.example.freeformtest

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Bundle
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

/** Encoder H.264 + AAC ke satu file MP4. Audio: suara internal, cadangan mikrofon, atau tanpa suara. */
class ScreenEncoder(
    context: Context,
    output: FileDescriptor,
    width: Int,
    height: Int,
    projection: MediaProjection,
    private val onError: () -> Unit
) {
    enum class Audio { INTERNAL, MIC, NONE }

    private class Sample(val video: Boolean, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private val video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val surface: Surface
    private val muxer: MediaMuxer
    private var audio: MediaCodec? = null
    private var record: AudioRecord? = null
    private var sampleRate = 44100
    private var channels = 2
    var audioMode = Audio.NONE
        private set

    @Volatile private var paused = false
    @Volatile private var stopping = false
    @Volatile private var needKeyFrame = false
    @Volatile private var pausedUs = 0L
    private var pauseStartUs = 0L
    private var startUs = 0L

    private val lock = Any()
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var videoFormatAt = 0L
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxing = false
    private var wroteVideo = false
    private val pending = ArrayList<Sample>()
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    init {
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 14_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                // layar diam tetap menghasilkan frame
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            }
            video.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = video.createInputSurface()
            muxer = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            video.release()
            throw e
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            setupAudio(projection)
        }
    }

    /** Gagal di sini tidak boleh menggagalkan rekaman video. */
    private fun setupAudio(projection: MediaProjection) {
        record = runCatching { openInternal(projection) }.getOrNull()
        if (record != null) {
            audioMode = Audio.INTERNAL
        } else {
            record = runCatching { openMic() }.getOrNull()
            if (record != null) audioMode = Audio.MIC
        }
        if (record == null) return
        var codec: MediaCodec? = null
        try {
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 64_000 * channels)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audio = codec
        } catch (e: Exception) {
            codec?.release()
            record?.release()
            record = null
            audioMode = Audio.NONE
        }
    }

    private fun pcm(mask: Int) = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(sampleRate)
        .setChannelMask(mask)
        .build()

    private fun bufferSize(mask: Int) =
        max(AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT) * 4, 32_768)

    @SuppressLint("MissingPermission")
    private fun openInternal(projection: MediaProjection): AudioRecord {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        channels = 2
        val mask = AudioFormat.CHANNEL_IN_STEREO
        return checked(
            AudioRecord.Builder()
                .setAudioFormat(pcm(mask))
                .setBufferSizeInBytes(bufferSize(mask))
                .setAudioPlaybackCaptureConfig(config)
                .build()
        )
    }

    @SuppressLint("MissingPermission")
    private fun openMic(): AudioRecord {
        channels = 1
        val mask = AudioFormat.CHANNEL_IN_MONO
        return checked(
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(pcm(mask))
                .setBufferSizeInBytes(bufferSize(mask))
                .build()
        )
    }

    private fun checked(candidate: AudioRecord): AudioRecord {
        try {
            check(candidate.state == AudioRecord.STATE_INITIALIZED)
            candidate.startRecording()
            check(candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        } catch (e: Exception) {
            candidate.release()
            throw e
        }
        return candidate
    }

    private fun nowUs() = System.nanoTime() / 1000

    fun start() {
        video.start()
        if (audio != null && runCatching { audio?.start() }.isFailure) {
            audio?.release()
            audio = null
            record?.release()
            record = null
            audioMode = Audio.NONE
        }
        startUs = nowUs()
        videoThread = thread(name = "rec-video") { guard { drainVideo() } }
        if (audio != null) audioThread = thread(name = "rec-audio") { guard { captureAudio() } }
    }

    private fun guard(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            if (!stopping) onError()
        }
    }

    fun pause() {
        if (paused) return
        pauseStartUs = nowUs()
        paused = true
    }

    fun resume() {
        if (!paused) return
        pausedUs += nowUs() - pauseStartUs
        // video harus dilanjutkan dari key frame supaya tidak rusak
        needKeyFrame = true
        runCatching {
            video.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }
        paused = false
    }

    private fun drainVideo() {
        val info = MediaCodec.BufferInfo()
        var shift: Long? = null
        var last = -1L
        var deadline = 0L
        while (true) {
            if (stopping) {
                if (deadline == 0L) deadline = nowUs() + 1_500_000
                if (nowUs() > deadline) return
            }
            val index = video.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(lock) {
                    videoFormat = video.outputFormat
                    videoFormatAt = nowUs()
                    tryStartMuxer(false)
                }
            } else if (index >= 0) {
                val buffer = video.getOutputBuffer(index)
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                if (buffer != null && !config && info.size > 0 && !paused && (!needKeyFrame || key)) {
                    needKeyFrame = false
                    // samakan jam frame dengan jam audio
                    val offset = shift ?: (nowUs() - info.presentationTimeUs).also { shift = it }
                    last = max(info.presentationTimeUs + offset - startUs - pausedUs, last + 1)
                    info.presentationTimeUs = last
                    write(true, buffer, info)
                }
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                video.releaseOutputBuffer(index, false)
                if (end) return
            } else {
                synchronized(lock) { tryStartMuxer(false) }
            }
        }
    }

    private fun captureAudio() {
        val source = record ?: return
        val codec = audio ?: return
        val chunk = ByteArray(4096)
        val info = MediaCodec.BufferInfo()
        val bytesPerFrame = 2 * channels
        var anchor = -1L
        var frames = 0L
        var last = -1L

        fun drain(untilEnd: Boolean) {
            var idle = 0
            while (true) {
                val index = codec.dequeueOutputBuffer(info, if (untilEnd) 10_000L else 0L)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(lock) {
                        audioFormat = codec.outputFormat
                        tryStartMuxer(false)
                    }
                } else if (index >= 0) {
                    val buffer = codec.getOutputBuffer(index)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && !config && info.size > 0) {
                        last = max(info.presentationTimeUs, last + 1)
                        info.presentationTimeUs = last
                        write(false, buffer, info)
                    }
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, false)
                    if (end) return
                } else if (!untilEnd || ++idle > 50) {
                    return
                }
            }
        }

        while (!stopping) {
            val read = source.read(chunk, 0, chunk.size, AudioRecord.READ_NON_BLOCKING)
            if (read > 0 && !paused) {
                val count = read / bytesPerFrame
                val clock = nowUs() - startUs - pausedUs - count * 1_000_000L / sampleRate
                // hitung dari jumlah sampel; sinkronkan ulang kalau melenceng
                if (anchor < 0 || abs(anchor + frames * 1_000_000L / sampleRate - clock) > 150_000) {
                    anchor = max(clock, 0L)
                    frames = 0
                }
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    codec.getInputBuffer(index)?.apply {
                        clear()
                        put(chunk, 0, read)
                    }
                    codec.queueInputBuffer(index, 0, read, anchor + frames * 1_000_000L / sampleRate, 0)
                    frames += count
                }
            }
            drain(false)
            if (read <= 0) Thread.sleep(5)
        }
        val index = codec.dequeueInputBuffer(100_000)
        if (index >= 0) {
            codec.queueInputBuffer(index, 0, 0, max(last + 1, 0L), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
        }
    }

    /** Muxer mulai setelah format video (dan audio) diketahui; audio ditunggu paling lama 2 detik. */
    private fun tryStartMuxer(force: Boolean) {
        if (muxing) return
        val v = videoFormat ?: return
        val waiting = audio != null && audioFormat == null && nowUs() - videoFormatAt < 2_000_000
        if (waiting && !force) return
        videoTrack = muxer.addTrack(v)
        audioFormat?.let { audioTrack = muxer.addTrack(it) }
        muxer.start()
        muxing = true
        pending.forEach { put(it.video, it.data, it.info) }
        pending.clear()
    }

    private fun write(isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            if (muxing) {
                put(isVideo, buffer, info)
            } else {
                val copy = ByteBuffer.allocateDirect(info.size)
                copy.put(buffer)
                copy.flip()
                val copyInfo = MediaCodec.BufferInfo()
                copyInfo.set(0, info.size, info.presentationTimeUs, info.flags)
                pending.add(Sample(isVideo, copy, copyInfo))
                tryStartMuxer(false)
            }
        }
    }

    private fun put(isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        val track = if (isVideo) videoTrack else audioTrack
        if (track < 0) return
        muxer.writeSampleData(track, buffer, info)
        if (isVideo) wroteVideo = true
    }

    /** true kalau file MP4 selesai dengan benar. */
    fun stop(): Boolean {
        stopping = true
        runCatching { video.signalEndOfInputStream() }
        runCatching { videoThread?.join(3000) }
        runCatching { audioThread?.join(3000) }
        return synchronized(lock) {
            runCatching {
                tryStartMuxer(true)
                check(muxing && wroteVideo)
                muxer.stop()
            }.isSuccess
        }
    }

    fun release() {
        stopping = true
        runCatching { record?.stop() }
        runCatching { record?.release() }
        runCatching { audio?.stop() }
        runCatching { audio?.release() }
        runCatching { video.stop() }
        runCatching { video.release() }
        runCatching { surface.release() }
        runCatching { muxer.release() }
    }
}
