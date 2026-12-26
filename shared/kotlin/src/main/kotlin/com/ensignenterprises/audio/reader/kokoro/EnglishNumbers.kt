@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

internal val small =
    (
        "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen " +
            "seventeen eighteen nineteen"
    ).split(' ')
private val tens = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
private val groups = listOf("thousand", "million", "billion", "trillion", "quadrillion")
private val irregular =
    mapOf(
        "one" to "first",
        "two" to "second",
        "three" to "third",
        "five" to "fifth",
        "eight" to "eighth",
        "nine" to "ninth",
        "twelve" to "twelfth",
    )
private val numerals = mapOf('i' to 1, 'v' to 5, 'x' to 10, 'l' to 50, 'c' to 100)

/** Numbers too long to name are read digit by digit. */
internal fun cardinal(digits: String): List<String> {
    val number = digits.toLongOrNull()
    if (number == null || digits.length > 15) return digits.map { small[it.digitToInt()] }
    return cardinal(number)
}

private fun cardinal(number: Long): List<String> {
    if (number < small.size) return listOf(small[number.toInt()])
    val base =
        when {
            number < 100 -> 10L
            number < 1000 -> 100L
            else -> generateSequence(1000L) { it * 1000 }.takeWhile { it <= number }.last()
        }
    val first =
        when (base) {
            10L -> listOf(tens[(number / base).toInt()])
            100L -> cardinal(number / base) + "hundred"
            else -> cardinal(number / base) + groups[(base.toString().length - 4) / 3]
        }
    return if (number % base == 0L) first else first + cardinal(number % base)
}

internal fun ordinal(digits: String): List<String> {
    val words = cardinal(digits)
    val last = words.last()
    val ordinal = irregular[last] ?: if (last.endsWith('y')) last.dropLast(1) + "ieth" else last + "th"
    return words.dropLast(1) + ordinal
}

/** 1984 is "nineteen eighty four" and 1905 "nineteen oh five", but 2005 is "two thousand five". */
internal fun year(digits: String): List<String> {
    val high = digits.take(2)
    val low = digits.drop(2)
    return when {
        high[1] == '0' && low[0] == '0' -> cardinal(digits)
        low == "00" -> cardinal(high) + "hundred"
        low[0] == '0' -> cardinal(high) + listOf("o", small[low[1].digitToInt()])
        else -> cardinal(high) + cardinal(low)
    }
}

/** "One half", "three quarters", "five eighths". */
internal fun fractionWords(
    high: String,
    low: String,
): List<String> {
    val name =
        when (low) {
            "2" -> "half"
            "4" -> "quarter"
            else -> ordinal(low).last()
        }
    return cardinal(high) + if (high == "1") name else name + "s"
}

/** The value of a Roman numeral up to eighty-nine, which covers chapters and monarchs. */
internal fun roman(word: String): Int? {
    val values = word.mapNotNull { numerals[it] }
    val total = values.indices.sumOf { if (values[it] < (values.getOrNull(it + 1) ?: 0)) -values[it] else values[it] }
    return total.takeIf { it in 1..89 && numeral(it) == word }
}

/** The one way to write a number, which "ILL" and "CIVIL" are not. */
private fun numeral(number: Int): String {
    val tens = listOf("", "x", "xx", "xxx", "xl", "l", "lx", "lxx", "lxxx")
    val ones = listOf("", "i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix")
    return tens[number / 10] + ones[number % 10]
}

/** A number and how far it reaches into the words after it. */
internal class NumberReading(
    val phones: String,
    val last: Int,
    val unit: String? = null,
    /** The mark after it is part of a longer number, like the point of "1,000.50". */
    val joinsNext: Boolean = false,
)

/** Reads the digits in a passage: amounts, years, times, decimals, ranges and fractions. */
@Suppress("TooManyFunctions")
internal class EnglishNumbers(
    private val text: PassageText,
    private val sounds: EnglishSounds,
) {
    fun read(
        at: Int,
        unit: String?,
    ): NumberReading {
        val word = text.plain[at]
        val digits = word.takeWhile(Char::isDigit)
        val suffix = word.drop(digits.length)
        return when {
            follows(at, ".") && suffix.isEmpty() -> decimal(at, digits, unit)
            suffix.isNotEmpty() -> NumberReading(suffixed(digits, suffix), at)
            follows(at, "-", "–") -> range(at, digits)
            follows(at, ":") && digits.length == 2 -> minutes(at, digits)
            else -> fraction(at, digits) ?: amount(at, digits)
        }
    }

    private fun follows(
        at: Int,
        vararg gaps: String,
    ) = at > 0 && text.gap(at - 1) in gaps && text.isNumber(at - 1)

    private fun suffixed(
        digits: String,
        suffix: String,
    ): String =
        when {
            suffix in ordinals -> sounds.sounds(ordinal(digits))
            suffix.removePrefix("'") == "s" ->
                sounds.plural(sounds.sounds(if (digits.length == 4) year(digits) else cardinal(digits)))
            else -> sounds.sounds(cardinal(digits)) + " " + sounds.sound(suffix)
        }

    private fun minutes(
        at: Int,
        digits: String,
    ): NumberReading {
        val words =
            when {
                digits == "00" -> emptyList()
                digits[0] == '0' -> listOf("o", small[digits[1].digitToInt()])
                else -> cardinal(digits)
            }
        return NumberReading(sounds.sounds(words), at, joinsNext = joinsNext(at))
    }

    private fun decimal(
        at: Int,
        digits: String,
        unit: String?,
    ): NumberReading {
        val names = currency(wholeStart(at - 1))
        val cents = names != null && digits.length == 2 && unit == null
        val words =
            when {
                !cents -> listOf("point") + digits.map { small[it.digitToInt()] }
                digits == "00" -> emptyList()
                else -> listOf("and") + cardinal(digits) + if (digits == "01") names[2] else names[3]
            }
        return NumberReading(sounds.sounds(words), at, unit, joinsNext(at))
    }

    private fun wholeStart(at: Int): Int {
        var start = at
        while (start > 0 && text.gap(start - 1) == "," && text.isNumber(start - 1)) start--
        return start
    }

    private fun currency(at: Int): List<String>? = currencies[text.before(at).lastOrNull()]

    /** "1/2" is a half, while "9/11" and "4/5/1990" are read number by number. */
    private fun fraction(
        at: Int,
        digits: String,
    ): NumberReading? {
        val divided = text.isNumber(at + 1) && text.gap(at) == "/"
        val alone = divided && !text.gap(at + 1).startsWith("/") && !follows(at, "/")
        val low =
            text.plain
                .getOrNull(at + 1)
                ?.takeIf { alone }
                ?.toIntOrNull() ?: 0
        val high = digits.toIntOrNull() ?: 0
        if (low !in 2..10 || high !in 1 until low) return null
        return NumberReading(sounds.sounds(fractionWords(digits, "$low")), at + 1)
    }

    private fun range(
        at: Int,
        first: String,
    ): NumberReading {
        val (digits, last) = grouped(at, first)
        return NumberReading("tə " + sounds.sounds(plain(digits, last > at)), last, joinsNext = joinsNext(last))
    }

    /** The digits of "1,000,000" and its last word. */
    private fun grouped(
        at: Int,
        first: String,
    ): Pair<String, Int> {
        var digits = first
        var last = at
        while (first.length <= 3 && isGroup(last + 1)) digits += text.plain[++last]
        return digits to last
    }

    private fun joinsNext(last: Int) = text.gap(last) in joins && text.isNumber(last + 1)

    private fun amount(
        at: Int,
        first: String,
    ): NumberReading {
        val (digits, last) = grouped(at, first)
        val names = currency(at)
        val words = plain(digits, last > at || names != null)
        val unit = names?.get(1)?.takeIf { countsLarge(last) }
        val spoken = if (names == null || unit != null) words else words + if (digits == "1") names[0] else names[1]
        return NumberReading(sounds.sounds(spoken), last, unit, joinsNext(last))
    }

    /** The "000" of "1,000". */
    private fun isGroup(at: Int) = text.isNumber(at) && text.plain[at].length == 3 && text.gap(at - 1) == ","

    /** "$5 million" and "$2.5 million" name the currency after the large number. */
    private fun countsLarge(last: Int): Boolean {
        val after = if (text.gap(last) == "." && text.isNumber(last + 1)) last + 1 else last
        return text.gap(after).isBlank() && sounds.tables.has("magnitude", text.plain.getOrNull(after + 1))
    }

    private fun plain(
        digits: String,
        counted: Boolean,
    ): List<String> {
        val isYear = !counted && digits.length == 4 && digits.toInt() in 1001..2099
        return if (isYear) year(digits) else cardinal(digits)
    }

    private companion object {
        val ordinals = setOf("st", "nd", "rd", "th")
        val joins = setOf(".", ":", "-", "–", "/")
        val currencies =
            mapOf(
                '$' to listOf("dollar", "dollars", "cent", "cents"),
                '£' to listOf("pound", "pounds", "penny", "pence"),
                '€' to listOf("euro", "euros", "cent", "cents"),
            )
    }
}
