@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import com.ensignenterprises.audio.reader.readerWords
import java.text.Normalizer
import java.util.Locale

/** How long the voice rests after a word. */
internal enum class Rest { NONE, CLAUSE, SENTENCE, PARAGRAPH, HEADING }

@Suppress("LongParameterList")
internal class SpeechWord(
    val offset: Int,
    val phones: String,
    val lead: String,
    val after: String,
    val rest: Rest,
    /** Spoken as one with the word before, like the halves of "well-known". */
    val glued: Boolean = false,
    /** A long sentence without punctuation can break before this word. */
    val joiner: Boolean = false,
) {
    val sounds get() = lead + phones + after

    fun with(phones: String) = SpeechWord(offset, phones, lead, after, rest, glued, joiner)

    fun at(
        offset: Int,
        rest: Rest,
    ) = SpeechWord(offset, phones, lead, after, rest, glued, joiner)
}

/** The words of a passage and what stands between them. */
internal class PassageText(
    val text: String,
) {
    val ranges = readerWords(text)
    val raw = ranges.map(text::substring)
    val plain = raw.map(::plainWord)

    fun gap(after: Int): String {
        val end = ranges.getOrNull(after + 1)?.first ?: text.length
        return text.substring(ranges[after].last + 1, end)
    }

    fun before(word: Int): String {
        val start = if (word == 0) 0 else ranges[word - 1].last + 1
        return text.substring(start, ranges[word].first)
    }

    /** "Tis" after an apostrophe. */
    fun followsApostrophe(word: Int): Boolean = before(word).lastOrNull()?.let { it in "'’‘" } == true

    fun isNumber(word: Int): Boolean = plain.getOrNull(word)?.let { it.isNotEmpty() && it.all(Char::isDigit) } == true

    fun isUpper(word: Int): Boolean {
        val letters = raw.getOrNull(word).orEmpty()
        return letters.length > 1 && letters.none(Char::isLowerCase) && letters.any(Char::isLetter)
    }

    fun isLetter(word: Int): Boolean = raw.getOrNull(word)?.singleOrNull()?.isLetter() == true

    fun startsUpper(word: Int): Boolean = raw.getOrNull(word)?.first()?.isUpperCase() == true

    fun startsLower(word: Int): Boolean = raw.getOrNull(word)?.first()?.isLowerCase() == true
}

private val marks = Regex("\\p{M}+")
private const val SUPERSCRIPTS = "¹²³⁰⁴⁵⁶⁷⁸⁹"
private const val FRACTION_SLASH = '\u2044'
private val folded =
    mapOf(
        'æ' to "ae",
        'œ' to "oe",
        'ø' to "o",
        'ł' to "l",
        'ß' to "ss",
        'đ' to "d",
        'ð' to "th",
        'þ' to "th",
        'ı' to "i",
    )

/** The two numbers of a sign like "⅜", or null for another character. */
internal fun fractionSign(sign: Char): Pair<String, String>? {
    val parts = Normalizer.normalize(sign.toString(), Normalizer.Form.NFKD).split(FRACTION_SLASH)
    val numbers = parts.size == 2 && parts.all { part -> part.isNotEmpty() && part.all { it in '0'..'9' } }
    return if (numbers) parts[0] to parts[1] else null
}

/** Lower case, without accents or footnote numbers. Empty for a word English has no letters for. */
internal fun plainWord(raw: String): String {
    if (fractionSign(raw.last()) != null) return raw
    val word = raw.replace('’', '\'').lowercase(Locale.ROOT).filterNot { it in SUPERSCRIPTS }
    val letters = word.map { folded[it] ?: it.toString() }.joinToString("")
    return Normalizer
        .normalize(letters, Normalizer.Form.NFKD)
        .lowercase(Locale.ROOT)
        .replace(marks, "")
        .filter { it in 'a'..'z' || it in '0'..'9' || it == '\'' }
        .trim('\'')
}
