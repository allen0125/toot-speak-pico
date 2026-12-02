package com.allen0125.tootspeak.spatial

import android.annotation.SuppressLint
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 24 kHz, mono, signed little-endian PCM for both Realtime streams. */
internal class VoiceAudio {
    private val running = AtomicBoolean(false)
    private val speaker = Executors.newSingleThreadExecutor()
    private var output: AudioTrack? = null
    private var input: AudioRecord? = null
    private var echo: AcousticEchoCanceler? = null
    private var capture: Thread? = null
    @Volatile var muted = false

    @SuppressLint("MissingPermission")
    fun start(send: (ByteArray) -> Unit, fail: () -> Unit, echoCancellation: Boolean = false) {
        val rate = 24000
        val format = AudioFormat.ENCODING_PCM_16BIT
        val inputSize = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, format)
        val outputSize = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, format)
        require(inputSize > 0 && outputSize > 0) { "设备不支持 24 kHz 语音" }
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
            AudioFormat.CHANNEL_IN_MONO, format, maxOf(inputSize, 4800))
        input = mic
        val track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(format).setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(outputSize, 4800)).build()
        output = track
        check(mic.state == AudioRecord.STATE_INITIALIZED && track.state == AudioTrack.STATE_INITIALIZED)
        if (echoCancellation && AcousticEchoCanceler.isAvailable()) {
            echo = runCatching { AcousticEchoCanceler.create(mic.audioSessionId) }.getOrNull()
            echo?.let { runCatching { it.enabled = true } }
        }
        mic.startRecording()
        track.play()
        running.set(true)
        capture = Thread({
            val buffer = ByteArray(960)
            try {
                while (running.get()) {
                    val size = mic.read(buffer, 0, buffer.size)
                    if (size <= 0) { if (running.get()) fail(); break }
                    if (!muted) send(buffer.copyOf(size))
                }
            } catch (_: Exception) { if (running.get()) fail() }
        }, "toot-microphone").also { it.start() }
    }

    private var frames = 0L
    fun play(bytes: ByteArray, fail: () -> Unit) {
        speaker.execute {
            val track = output ?: return@execute
            try {
                var offset = 0
                while (running.get() && offset < bytes.size) {
                    val n = track.write(bytes, offset, bytes.size - offset)
                    check(n > 0) { "Audio output stopped" }
                    offset += n
                    frames += n / 2
                }
            } catch (_: Exception) { if (running.get()) fail() }
        }
    }
    fun drained(fail: () -> Unit, action: () -> Unit) {
        speaker.execute {
            val track = output ?: return@execute
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            while (running.get() && (track.playbackHeadPosition.toLong() and 0xffffffffL) < frames) {
                if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                    fail()
                    return@execute
                }
                Thread.sleep(15)
            }
            if (running.get()) action()
        }
    }
    fun close() {
        running.set(false)
        runCatching { input?.stop() }
        runCatching { output?.pause() }
        runCatching { output?.flush() }
        echo?.release()
        val mic = input
        val reader = capture
        Thread { reader?.join(); mic?.release() }.start()
        speaker.execute { output?.release(); output = null }
        speaker.shutdown()
    }
}
