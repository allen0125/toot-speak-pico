package com.allen0125.tootspeak.spatial

import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
    for ((key, value) in pairs) put(key, value)
}

internal enum class VoiceState { CONNECTING, LISTENING, THINKING, SPEAKING, REVIEWED, ERROR }

internal class RealtimeCoach(
    private val round: Round,
    private val show: (VoiceState, String) -> Unit,
    private val completed: (String) -> Unit
) : WebSocketListener(), SpeechCoach {
    private val main = Handler(Looper.getMainLooper())
    private val policy = TurnPolicy(round)
    private val audio = VoiceAudio()
    @Volatile private var closed = false
    private var socket: WebSocket? = null
    private var ready = false
    private var talking = false
    private var receivedAudio = false
    private var transcript = StringBuilder()
    private var outstanding: Runnable? = null

    override fun connect(secret: String) {
        show(VoiceState.CONNECTING, "正在连接语音教练…")
        if (secret.trim().any { it.code !in 33..126 }) {
            fail("凭据格式有误，请重新输入")
            return
        }
        val request = Request.Builder().url("wss://api.openai.com/v1/realtime?model=gpt-realtime")
            .header("Authorization", "Bearer ${secret.trim()}").build()
        socket = client.newWebSocket(request, this)
        main.postDelayed({ if (!ready && !closed) fail("连接超时，请检查网络后重试") }, 20000)
    }

    override fun onOpen(webSocket: WebSocket, response: Response) = dispatch {
        send(RealtimeProtocol.session(round))
    }

    override fun onMessage(webSocket: WebSocket, text: String) = dispatch {
        val event = JSONObject(text)
        when (event.getString("type")) {
            "session.updated" -> if (!ready) {
                ready = true
                audio.muted = true
                audio.start({ bytes ->
                    val appended = webSocket.send(json("type" to "input_audio_buffer.append",
                        "audio" to Base64.encodeToString(bytes, Base64.NO_WRAP)).toString())
                    if (!appended) dispatch { fail("音频连接已断开") }
                }, { dispatch { fail("无法采集麦克风音频") } })
                say("welcome", "Greet the learner in one short sentence, introduce this round of ${round.drill.label}, then invite them to start. Do not reveal the passage.")
            }
            "input_audio_buffer.speech_started" -> if (!talking && !policy.reviewing) {
                policy.started()
                show(VoiceState.LISTENING, "我在听…")
            }
            "input_audio_buffer.committed" -> if (!talking && !policy.reviewing) {
                policy.committed()
                if (policy.finishRequested) act("DONE") else scheduleAssessment()
            }
            "response.output_audio.delta" -> {
                val bytes = Base64.decode(event.getString("delta"), Base64.DEFAULT)
                if (bytes.isNotEmpty()) {
                    receivedAudio = true
                    audio.play(bytes) { dispatch { fail("无法播放教练语音") } }
                }
            }
            "response.output_audio_transcript.delta" -> {
                transcript.append(event.optString("delta"))
                show(VoiceState.SPEAKING, transcript.toString())
            }
            "response.done" -> responseDone(event.getJSONObject("response"))
            "error" -> fail("语音服务返回错误（${event.optJSONObject("error")?.optString("code") ?: "unknown"}）")
        }
    }

    private fun scheduleAssessment() {
        val revision = policy.revision
        val check = Runnable {
            if (!closed && !talking && !policy.speaking && revision == policy.revision) {
                send(RealtimeProtocol.assess(round, revision, policy.hints))
            }
        }
        outstanding?.let { main.removeCallbacks(it) }
        outstanding = check
        main.postDelayed(check, round.pauseMs)
    }

    override fun finish() {
        if (!ready || closed || talking || policy.reviewing) return
        if (!policy.heard && !policy.speaking) {
            show(VoiceState.LISTENING, "还没有听到练习内容，请先开始说。")
            return
        }
        policy.finish()
        if (!policy.speaking) act("DONE")
        else show(VoiceState.THINKING, "请说完最后一句，停顿后我来点评。")
    }

    private fun act(verdict: String, revision: Int = policy.revision) {
        if (talking) return
        when (policy.decision(revision, verdict)) {
            "review" -> say("review", round.review())
            "cue" -> say("cue", round.cue())
        }
    }

    private fun say(kind: String, instruction: String) {
        talking = true
        receivedAudio = false
        audio.muted = true
        transcript = StringBuilder()
        show(VoiceState.THINKING, if (kind == "review") "正在回顾你的表达…" else "啾啾准备说话…")
        send(RealtimeProtocol.speak(round, kind, instruction))
    }

    private fun responseDone(response: JSONObject) {
        val meta = response.optJSONObject("metadata") ?: return
        val kind = meta.optString("kind")
        if (response.optString("status") != "completed") {
            if (kind != "check") fail("教练回复未完成，请重试")
            return
        }
        if (kind == "check") {
            val text = response.optJSONArray("output")?.optJSONObject(0)?.optJSONArray("content")
                ?.optJSONObject(0)?.optString("text").orEmpty().trim().uppercase()
            act(text, meta.optInt("revision", -1))
        } else {
            if (!receivedAudio) { fail("本次回复缺少语音，请重试"); return }
            audio.drained({ dispatch { fail("设备播放中断，请重试") } }) {
                dispatch {
                    if (kind == "review") {
                        val feedback = transcript.toString()
                        close()
                        show(VoiceState.REVIEWED, feedback)
                        completed(feedback)
                    } else {
                        talking = false
                        audio.muted = false
                        show(VoiceState.LISTENING, "轮到你了")
                    }
                }
            }
        }
    }

    private fun send(event: String) {
        if (socket?.send(event) != true) fail("语音连接已断开")
    }
    private fun dispatch(action: () -> Unit) {
        main.post { if (!closed) try { action() } catch (_: Exception) { fail("语音会话异常，请检查麦克风或重试") } }
    }
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = dispatch {
        fail(when (response?.code) {
            401, 403 -> "凭据无效、已过期或无权访问 Realtime"
            429 -> "语音服务额度或速率受限"
            else -> "连接失败，请检查网络和 API 访问权限"
        })
    }
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dispatch { fail("语音会话已关闭") }
    private fun fail(message: String) { close(); show(VoiceState.ERROR, message) }
    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        socket?.cancel()
        audio.close()
    }
    companion object {
        private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    }
}
