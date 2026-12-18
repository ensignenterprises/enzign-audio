@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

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
    )

/** Leave short or ambiguous Latin passages in the English pronunciation pipeline. */
internal fun nonEnglishLanguage(text: String): String? {
    val excerpt = text.take(600)
    val scriptLanguage = nonLatinLanguage(excerpt)
    if (scriptLanguage != null) return scriptLanguage
    val words = readerWords(excerpt).map { excerpt.substring(it).lowercase(Locale.ROOT) }.toSet()
    val strongest = markers.mapValues { (_, terms) -> terms.count(words::contains) }.maxBy { it.value }
    return strongest.key.takeIf { it != "en" && strongest.value >= 3 }
}

private fun nonLatinLanguage(excerpt: String): String? {
    val languages =
        excerpt
            .codePoints()
            .toArray()
            .asSequence()
            .mapNotNull { point -> scripts[UnicodeScript.of(point)] }
            .toList()

    return if ("ja" in languages) {
        "ja"
    } else {
        languages
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
    }
}
