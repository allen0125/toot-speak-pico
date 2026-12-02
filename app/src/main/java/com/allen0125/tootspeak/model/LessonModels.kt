package com.allen0125.tootspeak.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.max

// Everything a learner studies comes from their own imports: an audio file plus an optional
// LRC / plain-text transcript. Timings are re-aligned on device; study notes come from the
// AI provider configured in Settings. Nothing course-specific is bundled with the app.
//
// The JSON shape matches the iOS app exactly, so `.tootpack` course packs move between platforms.

/**
 * Dates are stored as seconds since 2001-01-01T00:00:00Z, which is how Swift's `JSONEncoder`
 * writes `Date` by default. Keeping that representation makes lesson JSON interchangeable with iOS.
 */
object AppleDate {
    const val EPOCH_OFFSET_SECONDS = 978_307_200.0

    fun now(): Double = System.currentTimeMillis() / 1000.0 - EPOCH_OFFSET_SECONDS

    fun toEpochMillis(value: Double): Long = ((value + EPOCH_OFFSET_SECONDS) * 1000).toLong()
}

/** One JSON configuration for everything the app persists or exchanges. */
val LessonJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true      // Swift's synthesized Decodable requires every non-optional key
    explicitNulls = false      // …and omits optionals that are nil
    coerceInputValues = true
    isLenient = true
}

@Serializable
data class LessonCollection(
    val id: String,
    val name: String,
    val createdAt: Double = AppleDate.now(),
)

@Serializable
enum class AlignmentMethod {
    /** On-device speech recognition matched against the transcript */
    @SerialName("speech") SPEECH,
    /** No transcript imported: lines come from speech recognition itself */
    @SerialName("transcript") TRANSCRIPT,
    /** LRC timestamps kept as imported (recognition unavailable or unreliable) */
    @SerialName("lrc") LRC,
    /** Plain text without timestamps and no recognition: evenly spread */
    @SerialName("estimated") ESTIMATED,
}

/** How the sentence timings were obtained. */
@Serializable
data class AlignmentInfo(
    val method: AlignmentMethod,
    /** Share of transcript words that were matched to recognised speech (0…1) */
    val coverage: Double,
    /** Median |imported − aligned| start time in seconds (LRC imports only) */
    val medianShift: Double? = null,
    /** Why recognition could not be used, when it fell back */
    val note: String? = null,
    val date: Double = AppleDate.now(),
    /** Speech engine that produced the timings (Android only; iOS ignores the key) */
    val engine: String? = null,
)

/** Which AI produced the study notes. */
@Serializable
data class AnalysisInfo(
    val provider: String,
    val model: String,
    val level: Int,
    val textFixes: Int,
    val date: Double = AppleDate.now(),
)

@Serializable
data class Lesson(
    val id: String,
    val collectionID: String,
    val order: Int,
    val title: String,
    /** Chinese title (filled in by AI analysis) */
    val subtitle: String = "",
    val duration: Double = 0.0,
    val wordCount: Int = 0,
    val nativeWPM: Int = 0,
    val guidingQuestion: String? = null,
    /** File name of the audio inside the lesson's folder */
    val audioFilename: String,
    val sentences: List<LessonSentence> = emptyList(),
    val keyExpressions: List<KeyExpression> = emptyList(),
    val collocations: List<Collocation> = emptyList(),
    val retellingAnchors: List<String> = emptyList(),
    val createdAt: Double = AppleDate.now(),
    val alignment: AlignmentInfo? = null,
    val analysis: AnalysisInfo? = null,
    /** The source's own numbering ("Lesson 1–2"), when it has one */
    val numberLabel: String? = null,
) {
    /** The passage itself: spoken openings ("Lesson 1", the listening instruction) are left out. */
    val contentSentences: List<LessonSentence> by lazy {
        sentences.filter { !it.isPreamble }.ifEmpty { sentences }
    }

    val formattedDuration: String
        get() {
            val total = Math.round(duration).toInt()
            return String.format(Locale.US, "%d:%02d", total / 60, total % 60)
        }

    val lessonNumberLabel: String get() = numberLabel ?: "No. $order"

    val hasStudyNotes: Boolean get() = analysis != null
}

@Serializable
data class LessonSentence(
    val id: String,
    val index: Int,
    val startTime: Double,
    val endTime: Double,
    val text: String,
    val isPreamble: Boolean = false,
    /** Heuristic cues used when no AI notes exist */
    val liaisonHints: List<String> = emptyList(),
    val grammarNote: String? = null,
    /** AI study notes (translation, structure, usage points, connected speech) */
    val notes: SentenceNotes? = null,
) {
    val clipDuration: Double get() = max(1.2, endTime - startTime)

    val formattedTimestamp: String
        get() {
            val total = startTime.toInt()
            return String.format(Locale.US, "%02d:%02d", total / 60, total % 60)
        }
}

@Serializable
data class KeyExpression(
    val term: String,
    val pos: String,
    val phonetic: String,
    val meaning: String,
) {
    val id: String get() = "$term-$pos"
}

/** Stage 3 study notes for one line, written by the configured AI. */
@Serializable
data class SentenceNotes(
    val translation: String,
    val structure: String,
    val points: List<String> = emptyList(),
    val speech: List<String> = emptyList(),
)

@Serializable
data class Collocation(
    val phrase: String,
    val ipa: String,
    val category: String,
    val meaning: String,
    val usage: String,
    val sentenceID: String,
) {
    val id: String get() = phrase
}

// MARK: - Shang Wenjie 5-stage mastery loop

@Serializable
enum class LearningStage(
    val stepIndex: Int,
    val shortTitle: String,
    val fullTitle: String,
    val methodPrinciple: String,
) {
    @SerialName("immersion")
    IMMERSION(
        1, "盲听泛听", "Stage 1 · 盲听预热与语感校准",
        "不看任何文字盲听 2–3 遍，捕捉英音节奏、重弱读起伏与叙事主线，带着问题建立宏观语境。",
    ),

    @SerialName("dictation")
    DICTATION(
        2, "逐句听写", "Stage 2 · 魔鬼精听与逐词听写",
        "尚雯婕法核心攻坚：单句循环精听（难处复听 5–10 遍），亲手写下每个词，精准暴露“假装听懂”的连读弱读盲区。",
    ),

    @SerialName("analysis")
    ANALYSIS(
        3, "词句精析", "Stage 3 · 原文精析与连读消盲",
        "逐句核对原文，拆解长难句结构、失爆连读规律与核心词搭，不留任何一个似是而非的语法死角。",
    ),

    @SerialName("recitation")
    RECITATION(
        4, "原速背诵", "Stage 4 · 脱稿背诵与原速同步",
        "从骨架提示过渡到完全脱稿，紧贴原音频语速同步背诵，绕过母语翻译，重塑口腔肌肉记忆。",
    ),

    @SerialName("retelling")
    RETELLING(
        5, "内化转述", "Stage 5 · 破壳输出与同义转述",
        "抛开原文原句，依据核心语义锚点用自己的词汇句式完成复述输出，真正将输入内化为主动语言能力。",
    );

    /** Two-character tab label: 盲听 · 听写 · 精析 · 背诵 · 转述 */
    val tabLabel: String get() = shortTitle.takeLast(2)

    val rawValue: String get() = name.lowercase(Locale.ROOT)

    companion object {
        fun fromRaw(raw: String?): LearningStage? = entries.firstOrNull { it.rawValue == raw }
    }
}

// MARK: - Offline lexicon (ECDICT subset, scripts/build_lexicon.py)

@Serializable
data class LexiconEntry(
    /** IPA (modern British notation), may be empty */
    val p: String = "",
    /** Chinese sense lines, e.g. "n. 手提包" */
    val t: List<String> = emptyList(),
    /** Lemma when this headword is an inflected form ("realised" -> "realise") */
    val l: String? = null,
    /** Exam / level tags ("cet4 ielts …") */
    val x: String? = null,
    /** 1 when in the Oxford 3000 */
    val o: Int? = null,
)

@Serializable
data class Lexicon(
    val source: String = "",
    val license: String = "",
    val entries: Map<String, LexiconEntry> = emptyMap(),
    /** Inflected form -> lemma ("went" -> "go") */
    val forms: Map<String, String> = emptyMap(),
)

/** A resolved word lookup ready for display. */
data class WordLookup(
    val headword: String,
    val phonetic: String,
    val senses: List<String>,
    /** Set when the tapped form is inflected and the senses shown are the lemma's */
    val lemma: String?,
    val isOxford3000: Boolean,
    val tags: String?,
)
