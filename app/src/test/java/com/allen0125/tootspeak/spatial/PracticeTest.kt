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
