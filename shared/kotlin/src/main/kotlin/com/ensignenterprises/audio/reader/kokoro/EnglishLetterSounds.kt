@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

private const val VOWELS = "aeiouy"

internal fun dottedInitial(
    raw: String,
    gap: String,
): String? = raw.singleOrNull()?.takeIf { it in 'A'..'Z' && gap.startsWith('.') }?.let { alphabet[it - 'A'] }

internal fun letterSounds(
    word: String,
    lexicon: Map<String, String>,
): String {
    if (word.none { it in VOWELS } || word.any(Char::isDigit)) return spell(word, lexicon)
    val silentE = word.length > 3 && word.last() == 'e' && word[word.lastIndex - 1] !in VOWELS
    val result = StringBuilder()
    var stressed = false
    var at = 0
    val end = word.length - if (silentE) 1 else 0
    while (at < end) {
        val rule = rules.firstOrNull { word.startsWith(it.first, at) }
        val phone = rule?.second ?: singleLetter(word, at, silentE)
        if (!stressed && phone.firstOrNull() in vowelPhones) {
            result.append('ˈ')
            stressed = true
        }
        result.append(phone)
        at += rule?.first?.length ?: 1
    }
    return result.toString().ifEmpty { throw UnsupportedPronunciation() }
}

private fun spell(
    word: String,
    lexicon: Map<String, String>,
): String =
    word
        .mapNotNull { letter ->
            letter.digitToIntOrNull()?.let { lexicon[small[it]] } ?: alphabet.getOrNull(letter - 'a')
        }.joinToString(" ")
        .ifEmpty { throw UnsupportedPronunciation() }

private fun singleLetter(
    word: String,
    at: Int,
    silentE: Boolean,
): String {
    val letter = word[at]
    val next = word.getOrNull(at + 1)
    return when {
        letter == 'c' && next in softVowels -> "s"
        letter == 'g' && next in softVowels -> "ʤ"
        letter == 'y' && at > 0 -> "i"
        silentE && at == word.length - 3 -> longVowels[letter] ?: letters[letter]
        else -> letters[letter]
    }.orEmpty()
}

private val softVowels = "eiy".toSet()
private val vowelPhones = "ɑæʌɔWIɛɜAɪiOYʊuə".toSet()
private val longVowels = mapOf('a' to "A", 'e' to "i", 'i' to "I", 'o' to "O", 'u' to "ju")
private val letters =
    ('a'..'z')
        .zip(
            listOf(
                "æ",
                "b",
                "k",
                "d",
                "ɛ",
                "f",
                "ɡ",
                "h",
                "ɪ",
                "ʤ",
                "k",
                "l",
                "m",
                "n",
                "ɑ",
                "p",
                "k",
                "ɹ",
                "s",
                "t",
                "ʌ",
                "v",
                "w",
                "ks",
                "j",
                "z",
            ),
        ).toMap()
private val rules =
    listOf(
        "tion" to "ʃən",
        "sion" to "ʒən",
        "tch" to "ʧ",
        "dge" to "ʤ",
        "igh" to "I",
        "sh" to "ʃ",
        "ch" to "ʧ",
        "th" to "θ",
        "ph" to "f",
        "ng" to "ŋ",
        "ck" to "k",
        "qu" to "kw",
        "ee" to "i",
        "ea" to "i",
        "ai" to "A",
        "ay" to "A",
        "oa" to "O",
        "oo" to "u",
        "ou" to "W",
        "ow" to "W",
        "oi" to "Y",
        "oy" to "Y",
        "ar" to "ɑɹ",
        "or" to "ɔɹ",
        "er" to "əɹ",
        "ir" to "əɹ",
        "ur" to "əɹ",
    )
private val alphabet =
    listOf(
        "ˈA",
        "bˈi",
        "sˈi",
        "dˈi",
        "ˈi",
        "ˈɛf",
        "ʤˈi",
        "ˈAʧ",
        "ˈI",
        "ʤˈA",
        "kˈA",
        "ˈɛl",
        "ˈɛm",
        "ˈɛn",
        "ˈO",
        "pˈi",
        "kjˈu",
        "ˈɑɹ",
        "ˈɛs",
        "tˈi",
        "jˈu",
        "vˈi",
        "dˈʌbəlju",
        "ˈɛks",
        "wˈI",
        "zˈi",
    )
