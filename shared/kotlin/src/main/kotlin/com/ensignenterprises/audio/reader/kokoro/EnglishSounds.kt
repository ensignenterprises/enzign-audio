@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

internal const val VOWEL_SOUNDS = "AIOQWYaiuæɑɒɔəɐɛɜɪʊʌᵻᵊ"
private const val PRIMARY = 'ˈ'
private const val SECONDARY = 'ˌ'
private const val STRESSES = "ˈˌ"
private const val SIBILANTS = "szʃʒʧʤ"
private const val VOICELESS = "pkfθsʃʧ"

/** A word with its main stress lowered. */
internal fun half(phones: String): String = phones.replace("$SECONDARY", "").replace(PRIMARY, SECONDARY)

/** A word that carries the main stress. */
internal fun strong(phones: String): String {
    val vowel = phones.indexOfFirst { it in VOWEL_SOUNDS }
    return when {
        PRIMARY in phones || vowel < 0 -> phones
        SECONDARY in phones -> phones.replaceFirst(SECONDARY, PRIMARY)
        else -> phones.substring(0, vowel) + PRIMARY + phones.substring(vowel)
    }
}

internal fun hasStress(phones: String): Boolean = PRIMARY in phones || SECONDARY in phones

internal fun hasMainStress(phones: String): Boolean = PRIMARY in phones

internal fun startsWithVowelSound(phones: String): Boolean =
    phones.firstOrNull { it != PRIMARY && it != SECONDARY }?.let { it in VOWEL_SOUNDS } == true

/** How single words sound, without their neighbours. A regional dictionary makes the accent British. */
@Suppress("TooManyFunctions")
internal class EnglishSounds(
    val tables: EnglishTables,
    private val lexicon: SoundTable,
    private val regional: SoundTable? = null,
) {
    fun known(word: String): String? = regional?.get(word) ?: lexicon[word]?.let(::accent)

    /** Whether the dictionary has the word, or something it is made from. */
    fun isWord(word: String): Boolean = known(word) != null || ended(word) != null

    fun sound(word: String): String =
        when {
            word.isEmpty() -> ""
            word.any(Char::isDigit) -> mixed(word)
            word.length == 1 -> letters(word)
            else -> known(word) ?: ended(word) ?: solid(word) ?: spelled(word)
        }

    fun sounds(words: List<String>): String = words.joinToString(" ", transform = ::sound)

    /** Rewrites American sounds for a British voice. */
    fun accent(phones: String): String = if (regional == null) phones else britishSounds(phones)

    /** "FBI": letter names run together, with the last one strongest. */
    fun letters(word: String): String {
        val names = word.mapNotNull { tables.value("letter", it.toString())?.let(::accent) }
        return names.dropLast(1).joinToString("", transform = ::half) + names.lastOrNull().orEmpty()
    }

    fun plural(phones: String): String =
        phones +
            when (phones.last()) {
                in SIBILANTS -> weakVowel("z")
                in "ptkfθT" -> "s"
                else -> "z"
            }

    private fun past(phones: String): String =
        when (phones.last()) {
            in "tT" -> flap(phones) + weakVowel("d")
            'd' -> phones + weakVowel("d")
            in VOICELESS -> phones + "t"
            else -> phones + "d"
        }

    private fun weakVowel(end: String) = (if (regional == null) "ᵻ" else "ɪ") + end

    /** The quick t of "waiting" in American speech. */
    private fun flap(phones: String): String {
        val before = phones.getOrNull(phones.length - 2)
        val open = before != null && (before in VOWEL_SOUNDS || before == 'ɹ')
        return if (open && regional == null && phones.last() == 't') phones.dropLast(1) + "T" else phones
    }

    private fun ended(word: String): String? =
        endings.firstNotNullOfOrNull { ending ->
            word
                .takeIf { it.endsWith(ending) && it.length - ending.length >= 2 }
                ?.let { stem(it.dropLast(ending.length), ending) }
                ?.let { join(it, ending) }
        }

    private fun stem(
        stem: String,
        ending: String,
    ): String? =
        when {
            ending == "d" -> stem.takeIf { it.endsWith('e') }?.let(::known)
            else ->
                known(stem)
                    ?: known(stem + "e")
                    ?: stem.takeIf { it.endsWith('i') }?.let { known(it.dropLast(1) + "y") }
                    ?: stem.takeIf { ending[0] in "ei" && doubles(it) }?.let { known(it.dropLast(1)) }
        }

    /** The n of "running". */
    private fun doubles(stem: String) = stem.length > 2 && stem.last() == stem[stem.length - 2]

    private fun join(
        phones: String,
        ending: String,
    ): String =
        when (ending) {
            "'s", "s'", "es", "s" -> plural(phones)
            "ed", "d", "'d" -> past(phones)
            "ing" -> flap(phones) + "ɪŋ"
            "in" -> flap(phones) + "ɪn"
            "er" -> flap(phones) + accent("əɹ")
            "est" -> flap(phones) + weakVowel("st")
            else -> phones + suffixes.getValue(ending)
        }

    /** "Firelight" from its two known halves, with the stress on the first. */
    private fun solid(word: String): String? {
        if (word.length < 8) return null
        return (word.length - 3 downTo 3).firstNotNullOfOrNull { at ->
            known(word.take(at))?.let { left -> known(word.drop(at))?.let { left + half(it) } }
        }
    }

    private fun mixed(word: String): String =
        digitRuns.findAll(word).joinToString(" ") { run ->
            if (run.value[0].isDigit()) sounds(cardinal(run.value)) else letters(run.value)
        }

    /** Letter-to-sound rules for names that no dictionary has. */
    private fun spelled(word: String): String {
        // A doubled consonant sounds like one.
        val letters = word.filter { it in 'a'..'z' }.replace(doubled, "$1")
        if (letters.none { it in "aeiouy" }) return letters(letters)
        val silentE = letters.length > 3 && letters.last() == 'e' && letters[letters.length - 2] !in "aeiouy"
        val end = letters.length - if (silentE) 1 else 0
        val result = StringBuilder()
        var at = 0
        while (at < end) {
            val group = groups.firstOrNull { letters.startsWith(it.key, at) }
            result.append(group?.value?.first() ?: single(letters, at, silentE))
            at += group?.key?.length ?: 1
        }
        return accent(strong(result.toString()))
    }

    private val groups by lazy { tables.entries("spelling").entries.filter { it.key.length > 1 } }

    private fun single(
        word: String,
        at: Int,
        silentE: Boolean,
    ): String {
        val letter = word[at]
        val soft = (word.getOrNull(at + 1) ?: ' ') in "eiy"
        return when {
            letter == 'c' && soft -> "s"
            letter == 'g' && soft -> "ʤ"
            letter == 'y' && at > 0 -> "i"
            silentE && at == word.length - 3 -> longVowels[letter]
            else -> null
        } ?: tables.value("spelling", letter.toString()).orEmpty()
    }

    private companion object {
        val doubled = Regex("([b-df-hj-np-tv-z])\\1")
        val digitRuns = Regex("[0-9]+|[^0-9]+")
        val longVowels = mapOf('a' to "A", 'e' to "i", 'i' to "I", 'o' to "O", 'u' to "ju")
        val suffixes =
            mapOf(
                "ly" to "li",
                "ness" to "nəs",
                "less" to "ləs",
                "ful" to "fᵊl",
                "ment" to "mənt",
                "'ll" to "ᵊl",
                "'ve" to "əv",
                "'re" to "əɹ",
            )
        val endings = listOf("'s", "s'", "es", "s", "ed", "'d", "d", "ing", "in", "er", "est") + suffixes.keys
    }
}

private val britishVowels =
    mapOf('O' to "Q", 'T' to "t", 'ᵻ' to "ɪ", 'ɑ' to "ɒ", 'ɔ' to "ɔː")
private val britishWithR =
    mapOf('ə' to "ə", 'ɜ' to "ɜː", 'ɔ' to "ɔː", 'ɑ' to "ɑː", 'ɛ' to "ɛː", 'ɪ' to "ɪə", 'ʊ' to "ʊə")

/** British voices drop the r of "car" and round the vowel of "lot". */
internal fun britishSounds(phones: String): String {
    val result = StringBuilder()
    var at = 0
    while (at < phones.length) {
        val phone = phones[at]
        val beforeR = phones.getOrNull(at + 1) == 'ɹ'
        val rolls = beforeR && phones.getOrNull(at + 2)?.let { it in VOWEL_SOUNDS || it in STRESSES } == true
        val stressed = phones.getOrNull(at - 1)?.let { it in STRESSES } == true
        val dropped = britishWithR[phone].takeIf { beforeR && !rolls }
        result.append(dropped ?: britishVowel(phone, stressed, rolls))
        at += if (dropped == null) 1 else 2
    }
    return result.toString()
}

private fun britishVowel(
    phone: Char,
    stressed: Boolean,
    rolls: Boolean,
): String =
    when {
        stressed && phone in "iu" -> "${phone}ː"
        phone == 'æ' -> "a"
        rolls -> phone.toString()
        else -> britishVowels[phone] ?: phone.toString()
    }
