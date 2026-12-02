package com.allen0125.tootspeak.spatial

import kotlinx.serialization.json.*

/** GA Realtime command payloads. Only audible replies enter the default conversation. */
internal object RealtimeProtocol {
    private val audio = buildJsonArray { add("audio") }
    private val pcm = buildJsonObject { put("type", "audio/pcm"); put("rate", 24000) }

    fun session(round: Round) = buildJsonObject {
        put("type", "session.update")
        putJsonObject("session") {
            put("type", "realtime")
            put("instructions", round.instructions)
            put("output_modalities", audio)
            putJsonObject("audio") {
                putJsonObject("input") {
                    put("format", pcm)
                    putJsonObject("turn_detection") {
                        put("type", "server_vad")
                        put("create_response", false)
                        put("interrupt_response", false)
                        put("silence_duration_ms", 650)
                    }
                }
                putJsonObject("output") { put("format", pcm); put("voice", "marin") }
            }
        }
    }.toString()

    fun assess(round: Round, revision: Int, hintsUsed: Int) = buildJsonObject {
        put("type", "response.create")
        putJsonObject("response") {
            put("conversation", "none")
            putJsonObject("metadata") { put("kind", "check"); put("revision", revision.toString()) }
            putJsonArray("output_modalities") { add("text") }
            put("instructions", round.instructions + "\n" + round.classify(round.hintLimit - hintsUsed))
        }
    }.toString()

    fun speak(round: Round, kind: String, instruction: String) = buildJsonObject {
        put("type", "response.create")
        putJsonObject("response") {
            putJsonObject("metadata") { put("kind", kind) }
            put("output_modalities", audio)
            put("instructions", round.instructions + "\n" + instruction)
        }
    }.toString()
}
