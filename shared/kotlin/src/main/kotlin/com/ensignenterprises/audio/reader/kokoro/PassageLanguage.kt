@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import com.ensignenterprises.audio.reader.NarrationPassage
import com.ensignenterprises.audio.reader.readerWords
import java.lang.Character.UnicodeScript
import java.util.Locale

private val markers =
    mapOf(
        "en" to "the and that this from here there have might could should where which with while through".split(' '),
        "es" to
            listOf(
                "ahora",
                "aunque",
                "cada",
                "cuando",
                "desde",
                "donde",
                "ellos",
                "entonces",
                "luego",
                "nadie",
                "para",
                "pero",
                "porque",
                "siempre",
                "usted",
            ),
        "fr" to "avec cette chez dans depuis donc encore nous pendant pour quand toujours tout vous".split(' '),
        "de" to
            listOf(
                "aber",
                "auch",
                "dass",
                "deine",
                "diese",
                "durch",
                "haben",
                "immer",
                "keine",
                "nicht",
                "noch",
                "schon",
                "über",
                "unter",
                "wenn",
                "werden",
                "wieder",
            ),
        "it" to "anche ancora avere della dove essere gli loro nella nostra ogni questa quando sempre tutto".split(' '),
        "pt" to "agora ainda aqui assim então estão fazer muito não nossa nunca pelo porque sempre você".split(' '),
    )

private val scripts =
    mapOf(
        UnicodeScript.ARABIC to "ar",
        UnicodeScript.CYRILLIC to "ru",
        UnicodeScript.DEVANAGARI to "hi",
        UnicodeScript.GREEK to "el",
        UnicodeScript.HAN to "zh",
        UnicodeScript.HANGUL to "ko",
        UnicodeScript.HEBREW to "he",
        UnicodeScript.HIRAGANA to "ja",
        UnicodeScript.KATAKANA to "ja",
        UnicodeScript.THAI to "th",
        UnicodeScript.ARMENIAN to "hy",
        UnicodeScript.BENGALI to "bn",
        UnicodeScript.ETHIOPIC to "am",
        UnicodeScript.GEORGIAN to "ka",
        UnicodeScript.GUJARATI to "gu",
        UnicodeScript.GURMUKHI to "pa",
        UnicodeScript.KANNADA to "kn",
        UnicodeScript.KHMER to "km",
        UnicodeScript.LAO to "lo",
        UnicodeScript.MALAYALAM to "ml",
        UnicodeScript.MYANMAR to "my",
        UnicodeScript.SINHALA to "si",
        UnicodeScript.TAMIL to "ta",
        UnicodeScript.TELUGU to "te",
    )

/** Stands for a script that no table here knows. */
private const val UNKNOWN = "und"

/** Leave short or ambiguous Latin passages in the English pronunciation pipeline. */
internal fun nonEnglishLanguage(text: String): String? {
    val excerpt = text.take(600)
    val scriptLanguage = nonLatinLanguage(excerpt)
    if (scriptLanguage != null) return scriptLanguage
    val words = readerWords(excerpt).map { excerpt.substring(it).lowercase(Locale.ROOT) }.toSet()
    val strongest = markers.mapValues { (_, terms) -> terms.count(words::contains) }.maxBy { it.value }
    return strongest.key.takeIf { it != "en" && strongest.value >= 3 }
}

/** The language of what is left to read in a passage, when it isn't English. */
internal fun NarrationPassage.language(): String? = nonEnglishLanguage(unread)

private const val PASSING_LETTERS = 20

/** The letters that belong to a script, which the ones in a formula don't. */
private fun letters(text: String) =
    text.codePoints().toArray().filter { Character.isLetter(it) && UnicodeScript.of(it) != UnicodeScript.COMMON }

private fun isLatin(letter: Int) = UnicodeScript.of(letter) == UnicodeScript.LATIN

/** Whether a voice for English could at least try. */
internal fun isMostlyLatin(text: String): Boolean {
    val letters = letters(text)
    return letters.count(::isLatin) * 2 >= letters.size
}

/** Whether an English voice would leave out so much that reading on makes no sense. A lone π can be passed over. */
internal fun needsItsOwnVoice(text: String): Boolean {
    val foreign = letters(text).count { !isLatin(it) }
    return foreign > PASSING_LETTERS && !isMostlyLatin(text)
}

/** A few foreign letters inside an English passage don't make it foreign. */
private fun nonLatinLanguage(excerpt: String): String? {
    if (isMostlyLatin(excerpt)) return null
    val languages = letters(excerpt).mapNotNull { scripts[UnicodeScript.of(it)] }
    return if ("ja" in languages) {
        "ja"
    } else {
        languages
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key ?: UNKNOWN
    }
}
