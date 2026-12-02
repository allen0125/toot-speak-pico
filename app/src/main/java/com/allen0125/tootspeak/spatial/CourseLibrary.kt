package com.allen0125.tootspeak.spatial

import android.content.Context
import android.util.AtomicFile
import com.allen0125.tootspeak.importing.CoursePack
import com.allen0125.tootspeak.model.Lesson
import com.allen0125.tootspeak.model.LessonJson
import java.io.File
import java.io.InputStream
import java.util.UUID
import org.json.JSONObject

data class StudyLesson(val lesson: Lesson, val audio: File)

/** Each import is immutable. A single atomic index update publishes the entire validated pack. */
class CourseLibrary(private val context: Context) {
    private val root = File(context.filesDir, "courses").apply { mkdirs() }
    private val index = AtomicFile(File(root, "index.json"))

    @Synchronized fun open(): List<StudyLesson> {
        if (!index.baseFile.exists()) {
            context.assets.open("TootSpeak-Sample.tootpack").use { install(it) }
        }
        val map = loadIndex()
        val active = map.keys().asSequence().map { map.getString(it) }.toSet()
        root.listFiles()?.filter { it.isDirectory && it.name !in active }?.forEach { it.deleteRecursively() }
        return map.keys().asSequence().map { id ->
            val dir = File(root, "${map.getString(id)}/lessons/$id")
            val lesson = LessonJson.decodeFromString<Lesson>(File(dir, "lesson.json").readText())
            StudyLesson(lesson, File(dir, lesson.audioFilename))
        }.sortedWith(compareBy({ it.lesson.collectionID }, { it.lesson.order }, { it.lesson.title })).toList()
    }

    @Synchronized fun install(input: InputStream): String {
        val dir = File(root, UUID.randomUUID().toString())
        try {
            val course = CoursePack.read(input, dir)
            val next = loadIndex()
            for ((lesson, _) in course.entries) {
                require(lesson.contentSentences.any { it.text.isNotBlank() }) { "课文缺少可练习的句子" }
                next.put(lesson.id, dir.name)
            }
            val out = index.startWrite()
            try {
                out.write(next.toString().toByteArray())
                index.finishWrite(out)
            } catch (e: Exception) {
                index.failWrite(out)
                throw e
            }
            return course.entries.first().lesson.id
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }

    private fun loadIndex() = try {
        JSONObject(index.readFully().decodeToString())
    } catch (_: java.io.FileNotFoundException) { JSONObject() }
}
