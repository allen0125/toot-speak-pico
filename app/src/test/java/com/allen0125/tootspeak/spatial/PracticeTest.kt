package com.allen0125.tootspeak.spatial

import com.allen0125.tootspeak.importing.CoursePack
import com.allen0125.tootspeak.model.DictationDiffEngine
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PracticeTest {
    private fun round(mode: Drill = Drill.RECITE, n: Int = 1) =
        Round(mode, n, "We waited.\nIt rained.", "")

    @Test fun newestPauseOwnsAdvice() {
        val turn = TurnPolicy(round())
        turn.started(); turn.committed()
        val old = turn.revision
        turn.started()
        assertNull(turn.decision(old, "CUE"))
        turn.committed()
        assertNull(turn.decision(old, "DONE"))
        assertNull(turn.decision(turn.revision, "WAIT"))
        assertEquals("cue", turn.decision(turn.revision, "CUE"))
        assertEquals(1, turn.hints)
    }
    @Test fun finishWaitsForAudioAndReviewsOnce() {
        val turn = TurnPolicy(round())
        turn.finish()
        assertNull(turn.decision(turn.revision, "DONE"))
        turn.started()
        assertNull(turn.decision(turn.revision, "DONE"))
        turn.committed()
        assertEquals("review", turn.decision(turn.revision, "WAIT"))
        assertNull(turn.decision(turn.revision, "DONE"))
    }
    @Test fun independentRoundsFadeAndRetellingRespondsSooner() {
        assertTrue(round().pauseMs > round(Drill.RETELL).pauseMs)
        for (mode in Drill.entries) {
            val limits = (1..5).map { round(mode, it).hintLimit }
            assertTrue(limits.zipWithNext().all { (a,b) -> b <= a })
            assertEquals(0, limits.last())
            val turn = TurnPolicy(round(mode, 5))
            turn.committed()
            assertNull(turn.decision(turn.revision, "CUE"))
            assertEquals("review", turn.decision(turn.revision, "DONE"))
        }
        val anchors = listOf("rain", "bus")
        assertEquals("rain · bus", round(Drill.RETELL).visibleCue(anchors))
        assertEquals("rain", round(Drill.RETELL, 2).visibleCue(anchors))
        assertEquals("脱稿练习", round(Drill.RETELL, 3).visibleCue(anchors))
    }
    @Test fun realtimeAudioAndSilentAssessmentsUseDifferentOutputChannels() {
        val round = round(Drill.RETELL)
        val session = Json.parseToJsonElement(RealtimeProtocol.session(round))
            .jsonObject.getValue("session").jsonObject
        val audio = session.getValue("audio").jsonObject
        val input = audio.getValue("input").jsonObject
        assertEquals(24000, input.getValue("format").jsonObject.getValue("rate").jsonPrimitive.int)
        assertEquals(input.getValue("format"), audio.getValue("output").jsonObject.getValue("format"))
        assertFalse(input.getValue("turn_detection").jsonObject.getValue("create_response").jsonPrimitive.boolean)
        val assess = Json.parseToJsonElement(RealtimeProtocol.assess(round, 27, 1))
            .jsonObject.getValue("response").jsonObject
        assertEquals("none", assess.getValue("conversation").jsonPrimitive.content)
        assertEquals("27", assess.getValue("metadata").jsonObject.getValue("revision").jsonPrimitive.content)
        assertEquals("text", assess.getValue("output_modalities").jsonArray.single().jsonPrimitive.content)
        val review = Json.parseToJsonElement(RealtimeProtocol.speak(round, "review", round.review()))
            .jsonObject.getValue("response").jsonObject
        assertEquals("audio", review.getValue("output_modalities").jsonArray.single().jsonPrimitive.content)
        assertFalse(review.containsKey("conversation"))
        assertTrue(review.getValue("instructions").jsonPrimitive.content.contains(round.passage))
    }

    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun liveSessionAndMicrophoneUsePrimarySocketFormats() {
        val start = obj(LiveProtocol.start(round(Drill.RETELL)))
        assertEquals("session.start", start["type"]?.jsonPrimitive?.content)
        val session = start.getValue("session").jsonObject
        assertEquals("gpt-live-1.1", session["model"]?.jsonPrimitive?.content)
        val format = session.getValue("audio").jsonObject.getValue("format").jsonObject
        assertEquals("audio/pcm", format["type"]?.jsonPrimitive?.content)
        assertEquals(24000, format["rate"]?.jsonPrimitive?.int)
        assertEquals("client", session["delegation"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertEquals(obj("""{"type":"session.input_audio.append","audio":"AQACAA=="}"""),
            obj(LiveProtocol.microphoneFrame("AQACAA==")))
    }

    @Test fun selfCorrectionDuringCoachSpeechInvalidatesPendingAdvice() {
        val live = LivePractice(round(Drill.RETELL))
        live.hear("She wore a red")
        val revision = live.revision
        live.audio(null)
        live.caption(400, 600, "Which colour?")
        live.hear(" — actually, yellow coat.")
        for (action in listOf("HINT", "DONE")) {
            val reply = obj(live.resolve("del1", revision, action, "wrong colour"))
            assertEquals("del1", reply["delegation_id"]?.jsonPrimitive?.content)
            assertFalse(reply.getValue("content").jsonPrimitive.content.contains("wrong colour"))
        }
        assertFalse(live.reviewing)
        assertEquals(3, live.remaining)
        val request = obj(LiveProtocol.assess(live.round, live.learner.toString(), live.coach.toString()))
        val input = obj(request.getValue("input").jsonPrimitive.content)
        assertEquals("She wore a red — actually, yellow coat.", input["learner"]?.jsonPrimitive?.content)
        assertEquals("Which colour?", input["coach"]?.jsonPrimitive?.content)
        assertEquals(live.round.passage, input["reference"]?.jsonPrimitive?.content)
        assertEquals(false, request["store"]?.jsonPrimitive?.boolean)
    }

    @Test fun liveAppliesEachRoundsHintBudget() {
        for ((index, limit) in listOf(3, 2, 1, 0).withIndex()) {
            val live = LivePractice(round(Drill.RETELL, index + 1))
            live.hear("It rained.")
            repeat(limit + 2) { attempt ->
                val grant = obj(live.resolve("del$attempt", live.revision, "HINT", "wrong date"))
                assertEquals(attempt < limit, grant.getValue("content").jsonPrimitive.content.contains("wrong date"))
            }
            assertEquals(0, live.remaining)
            val done = obj(live.resolve("end", live.revision, "DONE", "accurate sequence"))
            assertEquals(LiveProtocol.reviewCommand, done["event_id"]?.jsonPrimitive?.content)
            assertEquals("end", done["delegation_id"]?.jsonPrimitive?.content)
        }
    }

    @Test fun delayedAcknowledgmentExcludesHintsAndRequiresFullReviewAudio() {
        val live = LivePractice(round(Drill.RETELL))
        assertNull(live.beginReview())
        live.hear("We waited, and it rained.")
        val instruction = obj(live.beginReview()!!)
        assertEquals(JsonNull, instruction["delegation_id"])
        assertNull(live.beginReview())
        live.caption(900, 960, "An earlier hint.")
        live.caption(1100, 1200, "Clear sequence.")
        live.caption(1300, 1650, " Try that phrase again.")
        live.audio(1200)
        live.acknowledged(1000)
        live.acknowledged(2000)
        live.markSpokenReviewComplete(1700)
        assertFalse(live.readyToClose)
        live.audio(1650)
        assertTrue(live.readyToClose)
        assertEquals("Clear sequence. Try that phrase again.", live.feedback)
    }

    @Test fun primarySocketNeedsPostAcknowledgmentAudioAndCompletion() {
        val live = LivePractice(round(Drill.RETELL))
        live.hear("We waited.")
        live.beginReview()
        live.audio(null)
        live.acknowledged(2000)
        live.caption(2100, 2200, "Accurate.")
        live.markSpokenReviewComplete(1980)
        live.audio(null)
        assertFalse(live.readyToClose)
        live.markSpokenReviewComplete(2300)
        assertTrue(live.readyToClose)
    }

    @Test fun structuredFactCheckParsesMessagesAndRejectsIncompleteOrRefusedResponses() {
        fun envelope(status: String, kind: String) = buildJsonObject {
            put("status", status)
            putJsonArray("output") {
                addJsonObject { put("type", "reasoning") }
                addJsonObject {
                    put("type", "message")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", kind)
                            put("text", """{"action":"HINT","note":"Check the order."}""")
                        }
                    }
                }
            }
        }.toString()
        assertEquals("HINT" to "Check the order.", LiveProtocol.decision(envelope("completed", "output_text")))
        assertTrue(runCatching { LiveProtocol.decision(envelope("incomplete", "output_text")) }.isFailure)
        assertTrue(runCatching { LiveProtocol.decision(envelope("completed", "refusal")) }.isFailure)
    }

    @Test fun seedStartsAnAudioOnlySessionForEitherDrill() {
        for (drill in Drill.entries) {
            val request = round(drill, 2)
            val event = obj(SeedProtocol.session(request))
            assertEquals("session.create", event["type"]?.jsonPrimitive?.content)
            val session = event.getValue("session").jsonObject
            assertEquals(setOf("model", "instructions", "audio"), session.keys)
            assertEquals("1.3.0.0", session["model"]?.jsonPrimitive?.content)
            val audio = session.getValue("audio").jsonObject
            fun format(direction: String) = audio.getValue(direction).jsonObject.getValue("format").jsonObject
            assertEquals(obj("""{"type":"pcm","rate":16000}"""), format("input"))
            assertEquals(obj("""{"type":"pcm_s16le","rate":24000}"""), format("output"))
            val instructions = session.getValue("instructions").jsonPrimitive.content
            assertTrue(instructions.contains(request.passage))
            assertTrue(instructions.contains("at most ${request.hintLimit}"))
        }
        assertEquals(obj("""{"type":"input_audio_buffer.append","audio":"AQACAA=="}"""),
            obj(SeedProtocol.microphoneFrame("AQACAA==")))
    }

    @Test fun seedDiscardsCanceledPartialAndInaudibleReviews() {
        val reply = SeedReply()
        reply.start()
        reply.append("本轮点评：")
        reply.audio()
        reply.cancel()
        reply.append("迟到的片段")
        assertNull(reply.done())
        reply.start()
        reply.append("本轮点评：内容准确。")
        assertNull(reply.done())
        reply.start()
        reply.append("接下来发生了什么？")
        reply.audio()
        assertNull(reply.done())
        reply.start()
        reply.audio()
        reply.append("本轮")
        reply.append("点评：顺序准确。")
        assertEquals("本轮点评：顺序准确。", reply.done())
        assertNull(reply.done())
    }

    @Test fun existingInstallationsDefaultToOpenAIAndSeedChoiceSurvivesReload() {
        assertEquals(VoiceProvider.OPENAI, VoiceProvider.stored(null))
        assertEquals(VoiceProvider.OPENAI, VoiceProvider.stored("unknown"))
        assertEquals(VoiceProvider.SEED, VoiceProvider.stored(VoiceProvider.SEED.name))
    }

    @Test fun originalCourseTraversesAllFiveStages() {
        val sample = listOf(File("src/main/assets/TootSpeak-Sample.tootpack"),
            File("app/src/main/assets/TootSpeak-Sample.tootpack")).first { it.exists() }
        val tmp = Files.createTempDirectory("toot-test").toFile()
        try {
            val entry = sample.inputStream().use { CoursePack.read(it, tmp) }.entries.single()
            val lesson = entry.lesson
            assertTrue(entry.audioFile.length() > 1000)
            assertTrue(lesson.guidingQuestion.orEmpty().isNotBlank())
            val lines = lesson.contentSentences
            assertEquals(5, lines.size)
            for (line in lines) {
                assertTrue(line.startTime < line.endTime)
                assertEquals(1.0, DictationDiffEngine.evaluate(line.text, line.text).accuracy, 0.0)
                assertTrue(line.notes!!.translation.isNotBlank())
            }
            assertTrue(lesson.retellingAnchors.isNotEmpty())
            val passage = lines.joinToString("\n") { it.text }
            for (mode in Drill.entries) {
                val session = Round(mode, 2, passage, "停顿后再连读")
                assertTrue(session.instructions.contains(lines.last().text))
                assertTrue(session.instructions.contains(session.previous))
            }
        } finally { tmp.deleteRecursively() }
    }
}
