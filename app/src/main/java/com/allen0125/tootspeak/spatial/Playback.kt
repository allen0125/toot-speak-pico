package com.allen0125.tootspeak.spatial

import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import java.io.File

class Playback(private val stopped: (String?) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null

    fun play(file: File, start: Double = 0.0, end: Double? = null) {
        stop()
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(file.path)
            mp.setOnErrorListener { _, _, _ -> stop("无法播放此音频"); true }
            mp.setOnCompletionListener { if (player === mp) stop() }
            mp.setOnPreparedListener {
                if (player !== mp) return@setOnPreparedListener
                fun begin() {
                    mp.start()
                    if (end != null) handler.postDelayed({ if (player === mp) stop() },
                        ((end - start) * 1000).toLong().coerceAtLeast(1))
                }
                if (start > 0) {
                    mp.setOnSeekCompleteListener { if (player === mp) begin() }
                    mp.seekTo((start * 1000).toLong(), MediaPlayer.SEEK_CLOSEST)
                } else begin()
            }
            mp.prepareAsync()
        } catch (_: Exception) { stop("无法读取音频") }
    }

    fun stop(error: String? = null) {
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        stopped(error)
    }
}
