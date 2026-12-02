package com.allen0125.tootspeak.spatial

import android.annotation.SuppressLint
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Mono PCM16 capture and 24 kHz PCM16 playback. */
internal class VoiceAudio(private val inputRate: Int = 24000) {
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
        val inputSize = AudioRecord.getMinBufferSize(inputRate, AudioFormat.CHANNEL_IN_MONO, format)
        val outputSize = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, format)
        require(inputSize > 0 && outputSize > 0) { "设备不支持所需语音采样率" }
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, inputRate,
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
            val buffer = ByteArray(inputRate / 50 * 2)
            try {
                while (running.get()) {
                    val size = mic.read(buffer, 0, buffer.size)
                    if (size <= 0) { if (running.get()) fail(); break }
                    if (!muted) send(buffer.copyOf(size))
                }
            } catch (_: Exception) { if (running.get()) fail() }
        }, "toot-microphone").also { it.start() }
    }

    @Volatile private var frames = 0L
    @Volatile private var generation = 0
    private val outputLock = Any()

    fun interruptPlayback() {
        synchronized(outputLock) {
            generation++
            output?.apply { pause(); flush(); play() }
            frames = 0
        }
    }

    fun play(bytes: ByteArray, fail: () -> Unit) {
        val turn = generation
        speaker.execute {
            val track = output ?: return@execute
            try {
                var offset = 0
                while (running.get() && offset < bytes.size) {
                    val n = synchronized(outputLock) {
                        if (turn != generation) return@execute
                        track.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_NON_BLOCKING).also {
                            check(it >= 0) { "Audio output stopped" }
                            frames += it / 2
                        }
                    }
                    offset += n
                    if (n == 0) Thread.sleep(4)
                }
            } catch (_: Exception) { if (running.get()) fail() }
        }
    }
    fun drained(fail: () -> Unit, action: () -> Unit) {
        val turn = generation
        speaker.execute {
            val track = output ?: return@execute
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            while (running.get() && turn == generation && (track.playbackHeadPosition.toLong() and 0xffffffffL) < frames) {
                if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                    fail()
                    return@execute
                }
                Thread.sleep(15)
            }
            if (running.get() && turn == generation) action()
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
