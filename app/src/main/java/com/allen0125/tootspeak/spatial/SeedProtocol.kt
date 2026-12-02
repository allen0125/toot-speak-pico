package com.allen0125.tootspeak.spatial

import kotlinx.serialization.json.*

internal object SeedProtocol {
    const val endpoint = "wss://openspeech.bytedance.com/api/v3/realtime"
    const val inputRate = 16000
    const val reviewPrefix = "本轮点评"

    fun session(round: Round) = buildJsonObject {
        put("type", "session.create")
        putJsonObject("session") {
            put("model", "1.3.0.0")
            val timing = if (round.drill == Drill.RECITE)
                "Let the learner recite the entire passage. Wait through ordinary pauses. Offer a tiny cue only if clearly stuck."
            else "Ask a brief question or correct a key fact at a natural pause. Yield when the learner corrects themselves."
            put("instructions", listOf(round.instructions, timing,
                "Give at most ${round.hintLimit} proactive cues this round. All interaction is spoken.",
                "When the learner completes the story or says 我说完了, give the final review. Begin that reply with exactly 本轮点评. Use those words only to begin a final review.",
                "Only for that final reply, follow these instructions: " + round.review()).joinToString("\n"))
            putJsonObject("audio") {
                putJsonObject("input") {
                    putJsonObject("format") { put("type", "pcm"); put("rate", inputRate) }
                }
                putJsonObject("output") {
                    putJsonObject("format") { put("type", "pcm_s16le"); put("rate", 24000) }
                    put("voice", "zh_female_vv_jupiter_bigtts")
                }
            }
        }
    }.toString()

    fun microphoneFrame(base64: String) = buildJsonObject {
        put("type", "input_audio_buffer.append")
        put("audio", base64)
    }.toString()
}

/** Only a naturally completed, audible review may advance the round. */
internal class SeedReply {
    var active = false
        private set
    private val text = StringBuilder()
    private var audible = false

    fun start() {
        active = true
        text.clear()
        audible = false
    }
    fun append(delta: String) { if (active) text.append(delta) }
    fun audio() { if (active) audible = true }
    fun cancel() { active = false }
    fun done(): String? {
        if (!active) return null
        active = false
        val reply = text.toString().trim()
        return reply.takeIf { audible && it.startsWith(SeedProtocol.reviewPrefix) &&
            it.removePrefix(SeedProtocol.reviewPrefix).any(Char::isLetterOrDigit) }
    }
}
