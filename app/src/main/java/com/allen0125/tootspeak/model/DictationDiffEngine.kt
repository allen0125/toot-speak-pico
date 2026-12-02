package com.allen0125.tootspeak.model

import kotlin.math.max
import kotlin.math.min

sealed interface DictationToken {
    val expected: String

    data class Exact(override val expected: String) : DictationToken
    data class NearMiss(override val expected: String, val typed: String) : DictationToken
    data class MissedWeakForm(override val expected: String) : DictationToken
    data class MissedContent(override val expected: String) : DictationToken
}

data class DictationEvaluation(
    val tokens: List<DictationToken>,
    val accuracy: Double,
    val missedWeakWords: List<String>,
    val missedContentWords: List<String>,
)

/** Word-level comparison of a dictation against the original sentence. */
object DictationDiffEngine {
    private val weakFunctionWords = setOf(
        "a", "an", "the", "to", "of", "in", "on", "at", "for", "from", "by", "with",
        "as", "and", "or", "but", "is", "am", "are", "was", "were", "be", "been",
        "have", "has", "had", "do", "does", "did", "can", "could", "will", "would",
        "it", "him", "her", "them", "us", "his", "your", "my", "our", "their", "that",
    )

    private val contractions = mapOf(
        "don't" to "do not", "doesn't" to "does not", "didn't" to "did not",
        "can't" to "cannot", "couldn't" to "could not", "won't" to "will not",
        "wouldn't" to "would not", "isn't" to "is not", "aren't" to "are not",
        "wasn't" to "was not", "weren't" to "were not", "haven't" to "have not",
        "hasn't" to "has not", "hadn't" to "had not", "i'm" to "i am",
        "you're" to "you are", "he's" to "he is", "she's" to "she is",
        "it's" to "it is", "we're" to "we are", "they're" to "they are",
        "i've" to "i have", "i'd" to "i would", "i'll" to "i will",
        "where's" to "where is", "what's" to "what is", "that's" to "that is",
        "there's" to "there is",
    )

    private val whitespace = Regex("\\s+")

    fun normalize(word: String): String =
        word.lowercase()
            .replace('’', '\'')
            .trim { !it.isLetterOrDigit() }
            .replace(",", "") // "5,000" == "5000"

    fun evaluate(expectedSentence: String, userTyped: String): DictationEvaluation {
        val expectedRaw = expectedSentence.split(whitespace).filter { normalize(it).isNotEmpty() }
        val typedNorms = userTyped.split(whitespace).map(::normalize).filter { it.isNotEmpty() }

        if (expectedRaw.isEmpty()) return DictationEvaluation(emptyList(), 1.0, emptyList(), emptyList())

        // Greedy window alignment with a short lookahead (window = 3)
        var tIdx = 0
        val results = mutableListOf<DictationToken>()
        var scoreSum = 0.0
        val weakMissed = mutableListOf<String>()
        val contentMissed = mutableListOf<String>()

        for (expWord in expectedRaw) {
            val expNorm = normalize(expWord)
            var matchedOffset: Int? = null
            var isExact = false

            for (offset in 0 until min(3, max(0, typedNorms.size - tIdx))) {
                val candidate = typedNorms[tIdx + offset]
                if (candidate == expNorm || expand(candidate) == expand(expNorm)) {
                    matchedOffset = offset
                    isExact = true
                    break
                } else if (expNorm.length >= 4 && levenshtein(candidate, expNorm) <= 1) {
                    matchedOffset = offset
                    isExact = false
                    break
                }
            }

            if (matchedOffset != null) {
                val usedTyped = typedNorms[tIdx + matchedOffset]
                tIdx += matchedOffset + 1
                if (isExact) {
                    results += DictationToken.Exact(expWord)
                    scoreSum += 1.0
                } else {
                    results += DictationToken.NearMiss(expWord, usedTyped)
                    scoreSum += 0.65
                }
            } else if (expNorm in weakFunctionWords) {
                results += DictationToken.MissedWeakForm(expWord)
                weakMissed += expNorm
            } else {
                results += DictationToken.MissedContent(expWord)
                contentMissed += expNorm
            }
        }

        val accuracy = (scoreSum / expectedRaw.size).coerceIn(0.0, 1.0)
        return DictationEvaluation(
            tokens = results,
            accuracy = accuracy,
            missedWeakWords = weakMissed.toSortedSet().toList(),
            missedContentWords = contentMissed.toSortedSet().toList(),
        )
    }

    private fun expand(s: String): String = contractions[s] ?: s

    fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val curr = IntArray(b.length + 1)
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = minOf(curr[j] + 1, prev[j + 1] + 1, prev[j] + cost)
            }
            prev = curr
        }
        return prev[b.length]
    }
}
