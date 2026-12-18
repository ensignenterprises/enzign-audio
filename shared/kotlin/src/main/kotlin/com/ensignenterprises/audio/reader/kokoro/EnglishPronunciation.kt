@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import com.ensignenterprises.audio.reader.readerWords
import java.text.Normalizer
import java.util.Locale

internal data class KokoroWord(
    val offset: Int,
    val phones: String,
    val after: String,
    val sentenceEnd: Boolean,
)

internal class UnsupportedPronunciation : Exception()

internal class EnglishPronunciation(
    private val lexicon: Map<String, String>,
    private val regionalLexicon: Map<String, String> = emptyMap(),
) {
    private fun known(word: String): String? = regionalLexicon[word] ?: lexicon[word]

    fun words(
        text: String,
        ranges: List<IntRange> = readerWords(text),
        startWord: Int = 0,
    ): Sequence<KokoroWord> =
        sequence {
            for (index in startWord until ranges.size) {
                yield(word(text, ranges[index], ranges.getOrNull(index - 1), ranges.getOrNull(index + 1)))
            }
        }

    private fun word(
        text: String,
        range: IntRange,
        previous: IntRange?,
        next: IntRange?,
    ): KokoroWord {
        val raw = text.substring(range)
        val gap = text.substring(range.last + 1, next?.first ?: text.length)
        val word = plain(raw)
        val title = titles[word]?.takeIf { gap.startsWith('.') }
        val initial = dottedInitial(raw, gap)
        val number = numberWords(text, word, range, previous)
        val expansion = title?.let(::listOf) ?: number ?: listOf(word)
        val prevWord = previous?.let { plain(text.substring(it)) }
        val nextWord = next?.let { plain(text.substring(it)) }
        val phones = initial ?: expansion.joinToString(" ") { contextual(it, prevWord, nextWord) ?: pronunciation(it) }
        val prosody = prosody(word, title != null || initial != null, gap, nextWord)
        return KokoroWord(range.first, phones, prosody, prosody.any { it in ".!?…" })
    }

    private fun prosody(
        word: String,
        suppressPeriod: Boolean,
        gap: String,
        next: String?,
    ): String {
        val decimal = word.all(Char::isDigit) && gap == "." && next?.all(Char::isDigit) == true
        return if (suppressPeriod || decimal) "" else punctuation(gap)
    }

    private fun pronunciation(word: String): String {
        if (word.length > 256 || !supportedWord.matches(word)) throw UnsupportedPronunciation()
        return known(word) ?: inflected(word) ?: compound(word) ?: letterSounds(word, lexicon)
    }

    private fun inflected(word: String): String? {
        for ((suffix, ending) in inflections) {
            val phones =
                word.takeIf { it.endsWith(suffix) }?.removeSuffix(suffix)?.let { stem ->
                    known(stem) ?: known(stem + "e")
                } ?: continue
            return phones + inflectionEnding(suffix, phones.last(), ending)
        }
        return null
    }

    private fun inflectionEnding(
        suffix: String,
        last: Char,
        default: String,
    ): String =
        when (suffix) {
            "s", "'s" ->
                when (last) {
                    in "sʃzʒʧʤ" -> "ɪz"
                    in "ptkfθ" -> "s"
                    else -> "z"
                }
            "ed" ->
                when (last) {
                    in "td" -> "ɪd"
                    in "pkfθsʃʧ" -> "t"
                    else -> "d"
                }
            else -> default
        }

    private fun compound(word: String): String? {
        for (at in 3..word.length - 3) {
            val left = known(word.take(at))
            val right = known(word.drop(at))
            if (left != null && right != null) return left + right
        }
        return null
    }

    private fun contextual(
        word: String,
        previous: String?,
        next: String?,
    ): String? =
        when (word) {
            "a" -> "ə"
            "the" -> if (next?.firstOrNull() in vowelLetters) "ði" else "ðə"
            "to" -> if (next?.firstOrNull() in vowelLetters) "tu" else "tə"
            "of" -> "əv"
            "read" -> if (previous in pastTense) "ɹˈɛd" else "ɹˈid"
            "lead" -> if (next in leadObjects) "lˈɛd" else "lˈid"
            "wind" -> if (next in windDirections) "wˈInd" else "wˈɪnd"
            else -> null
        }

    companion object {
        private val marks = Regex("\\p{M}+")

        private fun plain(word: String): String {
            val normalized = word.replace('’', '\'').lowercase(Locale.ROOT)
            return Normalizer.normalize(normalized, Normalizer.Form.NFKD).replace(marks, "")
        }

        private fun punctuation(gap: String): String =
            gap
                .mapNotNull {
                    when (it) {
                        '-', '–', '—' -> '—'
                        '。' -> '.'
                        '！' -> '!'
                        '？' -> '?'
                        in ",.!?;:…()\"“”" -> it
                        else -> null
                    }
                }.joinToString("")

        private val titles =
            mapOf(
                "dr" to "doctor",
                "mr" to "mister",
                "mrs" to "missus",
                "ms" to "miz",
                "prof" to "professor",
                "st" to "saint",
            )
        private val inflections = listOf("ing" to "ɪŋ", "ly" to "li", "ed" to "", "'s" to "", "s" to "")
        private val vowelLetters = "aeiouy".toSet()
        private val supportedWord = Regex("[a-z0-9']+")
        private val pastTense = setOf("already", "had", "have", "has")
        private val windDirections = setOf("up", "down", "around")
        private val leadObjects = setOf("pipe", "pipes", "weight", "paint")
    }
}
