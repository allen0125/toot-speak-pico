package com.allen0125.tootspeak.spatial

import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Personal BYOK client. Only user-entered credentials are used by this native transport. */
internal class LiveCoach(
    round: Round,
    private val show: (VoiceState, String) -> Unit,
    private val learnerCaption: (String) -> Unit,
    private val completed: (String) -> Unit,
) : WebSocketListener(), SpeechCoach {
    private val session = LivePractice(round)
    private val main = Handler(Looper.getMainLooper())
    private val audio = VoiceAudio()
    private var socket: WebSocket? = null
    private var check: Call? = null
    private var checkId: String? = null
    private val seenDelegations = mutableSetOf<String>()
    private var credential = ""
    @Volatile private var stopped = false
    @Volatile private var ending = false
    private var started = false
    private var finalized = false
    private var coachLine = StringBuilder()
    private var lastCaptionEnd = -1L
    private val listenAgain = Runnable {
        if (!stopped && !ending && !session.reviewing) show(VoiceState.LISTENING, coachLine.toString())
    }
    private val reviewTimeout = Runnable { fail("没有收到完整点评，本轮未保存。请重新练习。") }

    override fun connect(secret: String) {
        credential = secret.trim()
        if (credential.isEmpty() || credential.any { it.code !in 33..126 }) {
            fail("请填写可访问 GPT-Live 的个人项目 API 密钥")
            return
        }
        show(VoiceState.CONNECTING, "正在连接 GPT-Live…")
        val request = Request.Builder().url(LiveProtocol.endpoint)
            .header("Authorization", "Bearer $credential").build()
        socket = client.newWebSocket(request, this)
        main.postDelayed({ if (!stopped && !started) fail("GPT-Live 连接超时") }, 20000)
    }

    override fun onOpen(webSocket: WebSocket, response: Response) = dispatch {
        send(LiveProtocol.start(session.round))
    }

    override fun onMessage(webSocket: WebSocket, text: String) = dispatch {
        val event = JSONObject(text)
        when (event.getString("type")) {
            "session.started" -> if (!started) {
                started = true
                audio.start({ bytes ->
                    if (!ending && !stopped) {
                        val eventText = LiveProtocol.microphoneFrame(Base64.encodeToString(bytes, Base64.NO_WRAP))
                        if (!webSocket.send(eventText)) dispatch { fail("麦克风连接已断开") }
                    }
                }, { dispatch { fail("无法采集麦克风音频") } }, echoCancellation = true)
                show(VoiceState.LISTENING, "用自己的话讲讲这个故事吧。")
            }
            "session.input_transcript.delta" -> {
                session.hear(event.getString("delta"))
                learnerCaption(session.learner.takeLast(240).toString())
            }
            "session.output_audio.delta" -> {
                val bytes = Base64.decode(event.getString("delta"), Base64.DEFAULT)
                if (bytes.isNotEmpty()) {
                    session.audio(if (event.has("end_ms")) event.getLong("end_ms") else null)
                    audio.play(bytes) { dispatch { fail("无法播放啾啾的声音") } }
                }
                maybeEnd()
            }
            "session.output_transcript.delta" -> {
                val start = event.getLong("start_ms")
                if (start - lastCaptionEnd > 1300) coachLine = StringBuilder()
                lastCaptionEnd = event.getLong("end_ms")
                val delta = event.getString("delta")
                coachLine.append(delta)
                session.caption(start, lastCaptionEnd, delta)
                show(VoiceState.SPEAKING, coachLine.takeLast(480).toString())
                main.removeCallbacks(listenAgain)
                main.postDelayed(listenAgain, 1400)
                maybeEnd()
            }
            "session.delegation.created" -> {
                val d = event.getJSONObject("delegation")
                if (d.getString("target") == "client" && seenDelegations.add(d.getString("id"))) {
                    delegated(d.getString("id"), event.getLong("offset_ms"))
                }
            }
            "session.instructions.appended" -> if (event.optString("client_event_id") == LiveProtocol.reviewCommand) {
                session.acknowledged(event.getLong("end_ms"))
                maybeEnd()
            }
            "session.closed" -> {
                if (ending && event.optString("reason") == "close_requested" && session.feedback.isNotBlank()) {
                    if (finalized) return@dispatch
                    finalized = true
                    main.removeCallbacks(reviewTimeout)
                    audio.drained({ dispatch { fail("点评播放中断") } }) {
                        dispatch {
                            val feedback = session.feedback
                            close()
                            show(VoiceState.REVIEWED, feedback)
                            completed(feedback)
                        }
                    }
                } else fail("GPT-Live 会话结束，本轮未保存")
            }
            "error" -> fail("GPT-Live 服务错误（${event.optJSONObject("error")?.optString("code") ?: "unknown"}）")
        }
    }

    private fun delegated(id: String, offset: Long) {
        if (ending) return
        if (session.reviewing) {
            session.markSpokenReviewComplete(offset)
            maybeEnd()
            return
        }
        if (check != null || session.learner.isBlank()) {
            send(LiveProtocol.instruction("Wait and listen; do not interrupt.", id))
            return
        }
        val revision = session.revision
        val body = LiveProtocol.assess(session.round, session.learner.toString(), session.coach.toString())
        val request = Request.Builder().url("https://api.openai.com/v1/responses")
            .header("Authorization", "Bearer $credential")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        checkId = id
        check = client.newCall(request).also { call ->
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = dispatch { assessFailed(id) }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.isSuccessful) LiveProtocol.decision(it.body.string()) else null
                        }
                    }.getOrNull()
                    dispatch {
                        if (checkId != id) return@dispatch
                        if (result == null) { assessFailed(id); return@dispatch }
                        check = null
                        checkId = null
                        val instruction = session.resolve(id, revision, result.first, result.second)
                        if (session.reviewing) beginReview(instruction) else send(instruction)
                    }
                }
            })
        }
    }

    private fun assessFailed(id: String) {
        if (checkId != id) return
        check = null
        checkId = null
        send(LiveProtocol.instruction("Keep listening. The content check is unavailable. Let the learner finish; they can request a review.", id))
        show(VoiceState.LISTENING, "本次内容核对暂不可用。可以继续说，或选择「我说完了」请啾啾点评。")
    }

    override fun finish() {
        if (!started || stopped || ending || session.reviewing) return
        val instruction = session.beginReview()
        if (instruction == null) { show(VoiceState.LISTENING, "还没听到转述，请先开始说。"); return }
        checkId = null
        check?.cancel()
        check = null
        beginReview(instruction)
    }

    private fun beginReview(instruction: String) {
        main.removeCallbacks(listenAgain)
        main.postDelayed(reviewTimeout, 90000)
        show(VoiceState.THINKING, "啾啾正在回顾这次转述…")
        send(instruction)
    }

    private fun maybeEnd() {
        if (ending || !session.readyToClose) return
        ending = true
        send(json("type" to "session.close").toString())
        main.postDelayed({ if (!stopped && !finalized) fail("未收到 Live 会话结束确认") }, 12000)
    }

    private fun send(message: String) {
        if (socket?.send(message) != true) fail("GPT-Live 连接已断开")
    }

    private fun dispatch(action: () -> Unit) {
        main.post { if (!stopped) try { action() } catch (_: Exception) { fail("GPT-Live 会话异常，请重试") } }
    }
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = dispatch {
        if (!finalized) fail(when (response?.code) {
            401, 403 -> "密钥无效或无权使用 GPT-Live"
            429 -> "GPT-Live 额度或速率受限"
            else -> "GPT-Live 连接中断，请检查网络"
        })
    }
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dispatch {
        if (!finalized) fail("GPT-Live 连接已关闭，本轮未保存")
    }
    private fun fail(message: String) {
        close()
        show(VoiceState.ERROR, message)
    }
    override fun close() {
        if (stopped) return
        stopped = true
        main.removeCallbacksAndMessages(null)
        checkId = null
        check?.cancel()
        audio.close()
        credential = ""
        if (started && !ending && !finalized) socket?.send(json("type" to "session.close").toString())
        if (started) socket?.close(1000, "practice ended") else socket?.cancel()
    }
    private companion object {
        val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS).build()
    }
}
