package com.allen0125.tootspeak.importing

import com.allen0125.tootspeak.model.Lesson
import com.allen0125.tootspeak.model.LessonJson
import kotlinx.serialization.Serializable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Toot Speak course pack (`.tootpack`): one collection with its lessons, notes and audio in a
 * plain ustar archive, so it can be shared and opened on another device — Android or iOS.
 *
 *     manifest.json                    format, version, collection, lesson order
 *     lessons/<lessonID>/lesson.json   a `Lesson` exactly as the library stores it
 *     lessons/<lessonID>/audio.<ext>   its audio
 *
 * Lesson IDs are kept on import, so re-importing a pack updates those lessons in place and the
 * learner's progress (keyed by lesson ID) carries over. Audio does not compress, so the archive is
 * uncompressed and read / written as a stream.
 */
object CoursePack {
    const val FILE_EXTENSION = "tootpack"
    const val MIME_TYPE = "application/vnd.tootspeak.coursepack"
    const val FORMAT_NAME = "tootspeak-coursepack"
    const val CURRENT_VERSION = 1

    @Serializable
    data class CollectionInfo(val id: String, val name: String)

    @Serializable
    data class Manifest(
        val format: String,
        val version: Int,
        val generator: String? = null,
        val createdAt: String? = null,
        val collection: CollectionInfo,
        /** Lesson IDs in study order */
        val lessons: List<String>,
    )

    /** A lesson read from a pack, with its audio extracted to a temporary file. */
    data class Entry(val lesson: Lesson, val audioFile: File)

    data class Contents(val manifest: Manifest, val entries: List<Entry>)

    /** What goes into a pack for one lesson. */
    data class Source(val lessonID: String, val json: ByteArray, val audioFile: File, val audioFilename: String)

    sealed class PackException(message: String) : IOException(message) {
        class NotAPack : PackException("这不是 Toot Speak 课程包")
        class NewerVersion(version: Int) : PackException("课程包版本 $version 比当前 App 新，请先更新 App")
        class Damaged(why: String) : PackException("课程包已损坏：$why")
    }

    // MARK: - Writing

    fun write(manifest: Manifest, lessons: List<Source>, out: OutputStream) {
        val writer = TarWriter(out)
        writer.add("manifest.json", LessonJson.encodeToString(Manifest.serializer(), manifest).toByteArray())
        for (source in lessons) {
            if (!isSafeComponent(source.lessonID) || !isAudioName(source.audioFilename)) {
                throw PackException.Damaged("课程 ${source.lessonID} 的文件名不合规")
            }
            writer.add("lessons/${source.lessonID}/lesson.json", source.json)
            writer.add("lessons/${source.lessonID}/${source.audioFilename}", source.audioFile)
        }
        writer.finish()
    }

    // MARK: - Reading

    /** Extracts the pack into `directory` (only the paths the format allows) and decodes its lessons. */
    fun read(input: InputStream, directory: File): Contents {
        directory.mkdirs()
        TarReader.extract(input, directory, ::isAllowedPath)

        val manifestFile = File(directory, "manifest.json")
        val manifest = runCatching {
            LessonJson.decodeFromString(Manifest.serializer(), manifestFile.readText())
        }.getOrNull()
        if (manifest == null || manifest.format != FORMAT_NAME) throw PackException.NotAPack()
        if (manifest.version > CURRENT_VERSION) throw PackException.NewerVersion(manifest.version)

        val entries = mutableListOf<Entry>()
        val seen = mutableSetOf<String>()
        for (id in manifest.lessons) {
            if (!isSafeComponent(id) || !seen.add(id)) continue
            val folder = File(directory, "lessons/$id")
            val jsonFile = File(folder, "lesson.json")
            if (!jsonFile.exists()) throw PackException.Damaged("缺少课程 $id")
            val lesson = try {
                LessonJson.decodeFromString(Lesson.serializer(), jsonFile.readText())
            } catch (e: Exception) {
                throw PackException.Damaged("课程 $id 无法读取（${e.message}）")
            }
            val audio = File(folder, lesson.audioFilename)
            if (lesson.id != id || !isAudioName(lesson.audioFilename) || !audio.exists()) {
                throw PackException.Damaged("课程 $id 缺少音频")
            }
            entries += Entry(lesson, audio)
        }
        if (entries.isEmpty()) throw PackException.Damaged("没有课程")
        return Contents(manifest, entries)
    }

    // MARK: - Path rules

    /** Lesson IDs become folder names: ASCII letters, digits, "-", "_" and "." only, never "." or "..". */
    fun isSafeComponent(s: String): Boolean {
        if (s.isEmpty() || s.length > 128 || s == "." || s == "..") return false
        return s.all { (it.code < 128 && it.isLetterOrDigit()) || it in "-_." }
    }

    private val audioExtensions = setOf("mp3", "m4a", "m4b", "wav", "aac", "aif", "aiff", "caf", "flac", "mp4", "ogg", "opus", "amr", "3gp")

    fun isAudioName(s: String): Boolean {
        val parts = s.split('.')
        return parts.size == 2 && parts[0] == "audio" && parts[1].lowercase() in audioExtensions
    }

    fun isAllowedPath(path: String): Boolean {
        if (path == "manifest.json") return true
        val parts = path.split('/')
        if (parts.size != 3 || parts[0] != "lessons" || !isSafeComponent(parts[1])) return false
        return parts[2] == "lesson.json" || isAudioName(parts[2])
    }
}

// MARK: - Minimal streaming ustar archive

/** Writes ustar archives one file at a time, streaming file contents. */
class TarWriter(private val out: OutputStream) {

    fun add(path: String, data: ByteArray) {
        out.write(header(path, data.size.toLong()))
        out.write(data)
        pad(data.size.toLong())
    }

    fun add(path: String, file: File) {
        val size = file.length()
        out.write(header(path, size))
        var written = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                written += n
            }
        }
        if (written != size) throw CoursePack.PackException.Damaged("${file.name} 在打包时发生了变化")
        pad(size)
    }

    fun finish() {
        out.write(ByteArray(1024))
        out.flush()
    }

    private fun pad(size: Long) {
        val remainder = (size % 512).toInt()
        if (remainder != 0) out.write(ByteArray(512 - remainder))
    }

    companion object {
        fun header(path: String, size: Long, mtime: Long = System.currentTimeMillis() / 1000): ByteArray {
            val h = ByteArray(512)
            val bytes = path.toByteArray(Charsets.UTF_8)
            var name = bytes
            var prefix = ByteArray(0)
            if (bytes.size > 100) {
                // ustar splits long paths at a "/" into prefix (155) + name (100)
                val cut = bytes.indices.reversed().firstOrNull {
                    bytes[it] == '/'.code.toByte() && it <= 155 && bytes.size - it - 1 <= 100
                } ?: throw CoursePack.PackException.Damaged("路径过长：$path")
                prefix = bytes.copyOfRange(0, cut)
                name = bytes.copyOfRange(cut + 1, bytes.size)
            }
            fun put(value: ByteArray, offset: Int) = value.copyInto(h, offset)
            fun octal(value: Long, width: Int): ByteArray =
                (value.toString(8).padStart(width - 1, '0')).toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
            put(name, 0)
            put(octal(0b110_100_100, 8), 100) // 0644
            put(octal(0, 8), 108)
            put(octal(0, 8), 116)
            put(octal(size, 12), 124)
            put(octal(mtime, 12), 136)
            put(ByteArray(8) { ' '.code.toByte() }, 148)
            h[156] = '0'.code.toByte()
            put("ustar".toByteArray(Charsets.US_ASCII) + byteArrayOf(0), 257)
            put("00".toByteArray(Charsets.US_ASCII), 263)
            put(prefix, 345)
            val checksum = h.sumOf { it.toInt() and 0xFF }
            put(checksum.toString(8).padStart(6, '0').toByteArray(Charsets.US_ASCII) + byteArrayOf(0, ' '.code.toByte()), 148)
            return h
        }
    }
}

/** Reads ustar / pax archives (as written by TarWriter, the iOS app or Python's tarfile), extracting only accepted paths. */
object TarReader {
    fun extract(input: InputStream, directory: File, accept: (String) -> Boolean) {
        val root = directory.canonicalFile
        var paxPath: String? = null
        val block = ByteArray(512)
        while (true) {
            if (!readFully(input, block)) throw CoursePack.PackException.Damaged("文件不完整")
            if (block.all { it.toInt() == 0 }) break
            if (!checksumMatches(block)) throw CoursePack.PackException.NotAPack()
            val size = octal(block, 124, 12) ?: throw CoursePack.PackException.Damaged("条目大小无效")
            val type = block[156].toInt().toChar()
            val name = cString(block, 0, 100)
            val prefix = cString(block, 345, 155)
            val path = paxPath ?: if (prefix.isEmpty()) name else "$prefix/$name"
            paxPath = null

            when (type) {
                'x' -> {
                    val data = ByteArray(size.toInt())
                    if (!readFully(input, data)) throw CoursePack.PackException.Damaged("文件不完整")
                    paxPath = paxRecords(data)["path"]
                    skip(input, padding(size))
                }
                '0', '\u0000' -> {
                    val dest = File(root, path).canonicalFile
                    if (accept(path) && dest.path.startsWith(root.path + File.separator)) {
                        dest.parentFile?.mkdirs()
                        dest.outputStream().use { out ->
                            var remaining = size
                            val buffer = ByteArray(1 shl 16)
                            while (remaining > 0) {
                                val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                                if (n < 0) throw CoursePack.PackException.Damaged("文件不完整")
                                out.write(buffer, 0, n)
                                remaining -= n
                            }
                        }
                        skip(input, padding(size))
                    } else {
                        skip(input, size + padding(size))
                    }
                }
                else -> skip(input, size + padding(size)) // directories, links, global pax headers …
            }
        }
    }

    private fun padding(size: Long): Long = (512 - size % 512) % 512

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    private fun skip(input: InputStream, count: Long) {
        var remaining = count
        val scratch = ByteArray(8192)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
                continue
            }
            val n = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
            if (n < 0) throw EOFException("tar ended early")
            remaining -= n
        }
    }

    private fun cString(bytes: ByteArray, offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && bytes[end].toInt() != 0) end++
        return String(bytes, offset, end - offset, Charsets.UTF_8)
    }

    private fun octal(bytes: ByteArray, offset: Int, length: Int): Long? {
        val s = cString(bytes, offset, length).trim()
        return if (s.isEmpty()) 0 else s.toLongOrNull(8)
    }

    private fun checksumMatches(h: ByteArray): Boolean {
        val stored = octal(h, 148, 8) ?: return false
        var sum = 0L
        for (i in h.indices) sum += if (i in 148 until 156) 32 else (h[i].toInt() and 0xFF)
        return sum == stored
    }

    /** "27 path=lessons/x/lesson.json\n" records */
    private fun paxRecords(data: ByteArray): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var pos = 0
        while (pos < data.size) {
            var space = pos
            while (space < data.size && data[space] != ' '.code.toByte()) space++
            val length = String(data, pos, space - pos, Charsets.US_ASCII).toIntOrNull() ?: break
            if (length <= 0 || pos + length > data.size) break
            val record = String(data, space + 1, pos + length - space - 2, Charsets.UTF_8) // drop "\n"
            val eq = record.indexOf('=')
            if (eq > 0) result[record.substring(0, eq)] = record.substring(eq + 1)
            pos += length
        }
        return result
    }
}
