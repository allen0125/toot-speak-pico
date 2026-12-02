package com.allen0125.tootspeak.spatial

import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal class SeedCoach(
    private val round: Round,
    private val show: (VoiceState, String) -> Unit,
    private val complete: (String) -> Unit
) : WebSocketListener(), SpeechCoach {
    private val main = Handler(Looper.getMainLooper())
    private val audio = VoiceAudio(SeedProtocol.inputRate)
    private val reply = SeedReply()
    private var socket: WebSocket? = null
    private var ready = false
    @Volatile private var closed = false
    private var playbackRevision = 0
    private val listenPrompt = "直接开始${round.drill.label}，讲完可说「我说完了」。"

    override fun connect(secret: String) {
        val key = secret.trim()
        if (key.isEmpty() || key.any { it.code !in 33..126 }) {
            fail("请填写火山引擎豆包语音 API Key")
            return
        }
        show(VoiceState.CONNECTING, "正在连接豆包语音…")
        val request = Request.Builder().url(SeedProtocol.endpoint).header("X-Api-Key", key).build()
        socket = client.newWebSocket(request, this)
        main.postDelayed({ if (!closed && !ready) fail("豆包语音连接超时") }, 20000)
    }

    override fun onOpen(webSocket: WebSocket, response: Response) = dispatch {
        check(webSocket.send(SeedProtocol.session(round)))
    }

    override fun onMessage(webSocket: WebSocket, text: String) = dispatch {
        val event = JSONObject(text)
        when (event.getString("type")) {
            "session.created" -> if (!ready) {
                ready = true
                audio.start({ pcm ->
                    val encoded = Base64.encodeToString(pcm, Base64.NO_WRAP)
                    if (!closed && !webSocket.send(SeedProtocol.microphoneFrame(encoded)))
                        dispatch { fail("豆包语音上传中断") }
                }, { dispatch { fail("麦克风采集失败") } }, echoCancellation = true)
                show(VoiceState.LISTENING, listenPrompt)
            }
            "response.created" -> {
                playbackRevision++
                reply.start()
                show(VoiceState.SPEAKING, "")
            }
            "response.output_text.delta" -> reply.append(event.getString("delta"))
            "response.output_audio.delta" -> if (reply.active) {
                val pcm = Base64.decode(event.getString("delta"), Base64.DEFAULT)
                if (pcm.isNotEmpty()) {
                    reply.audio()
                    audio.play(pcm) { dispatch { fail("无法播放豆包语音") } }
                }
            }
            "response.canceled" -> {
                playbackRevision++
                reply.cancel()
                audio.interruptPlayback()
                show(VoiceState.LISTENING, listenPrompt)
            }
            "response.done" -> if (reply.active) {
                val review = reply.done()
                val revision = playbackRevision
                show(VoiceState.LISTENING, listenPrompt)
                if (review != null) audio.drained({ dispatch { fail("点评播放中断") } }) {
                    dispatch {
                        if (revision == playbackRevision) {
                            close()
                            show(VoiceState.REVIEWED, review)
                            complete(review)
                        }
                    }
                }
            }
            "session.closed" -> fail("豆包会话已结束，本轮未保存")
            "error" -> fail("豆包语音请求失败，请检查服务开通状态、密钥和额度")
        }
    }

    override fun finish() {
        if (ready && !closed) show(if (reply.active) VoiceState.SPEAKING else VoiceState.LISTENING,
            "请直接说「我说完了」，啾啾会给你语音点评。")
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = dispatch {
        fail(when (response?.code) {
            401, 403 -> "豆包语音鉴权失败，请检查火山引擎密钥和模型权限"
            429 -> "豆包语音额度或并发受限"
            else -> "豆包语音连接中断，请检查网络"
        })
    }
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dispatch { fail("豆包语音已断开") }
    private fun dispatch(action: () -> Unit) {
        main.post { if (!closed) try { action() } catch (_: Exception) { fail("豆包语音会话异常，请重试") } }
    }
    private fun fail(message: String) {
        close()
        show(VoiceState.ERROR, message)
    }
    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        audio.close()
        if (ready) {
            socket?.send("""{"type":"session.close"}""")
            socket?.close(1000, "practice ended")
        } else socket?.cancel()
    }
    private companion object {
        val client = OkHttpClient.Builder().followRedirects(false)
            .pingInterval(20, TimeUnit.SECONDS).build()
    }
}
