@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

internal val small =
    listOf(
        "zero",
        "one",
        "two",
        "three",
        "four",
        "five",
        "six",
        "seven",
        "eight",
        "nine",
        "ten",
        "eleven",
        "twelve",
        "thirteen",
        "fourteen",
        "fifteen",
        "sixteen",
        "seventeen",
        "eighteen",
        "nineteen",
    )
private val tens = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
private val groups = listOf("thousand", "million", "billion", "trillion", "quadrillion")
internal val ordinalSuffixes = setOf("st", "nd", "rd", "th")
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

internal fun numberWords(
    text: String,
    word: String,
    range: IntRange,
    previous: IntRange?,
): List<String>? {
    val digits = word.takeWhile { it in '0'..'9' }
    if (digits.isEmpty()) return null
    val suffix = word.drop(digits.length)
    val decimal = decimalBeginning(text, range.first, previous)
    return when {
        suffix in ordinalSuffixes -> ordinal(digits)
        suffix.isNotEmpty() -> null
        text.getOrNull(range.first - 1) == '$' -> cardinal(digits) + units(digits, "dollar")
        decimal?.startsWith('$') == true && digits.length == 2 -> cardinal(digits) + units(digits, "cent")
        decimal != null -> listOf("point") + digits.map { small[it.digitToInt()] }
        else -> cardinal(digits)
    }
}

private fun units(
    digits: String,
    unit: String,
): String = if (digits.toLongOrNull() == 1L) unit else unit + "s"

private fun decimalBeginning(
    text: String,
    start: Int,
    previous: IntRange?,
): String? {
    val followsDot = previous != null && start == previous.last + 2 && text[start - 1] == '.'
    if (!followsDot || previous == null || !text.substring(previous).all(Char::isDigit)) return null
    val first = if (text.getOrNull(previous.first - 1) == '$') previous.first - 1 else previous.first
    return text.substring(first, previous.last + 1)
}

internal fun cardinal(digits: String): List<String> {
    val number = digits.toLongOrNull()
    if (number == null || digits.length > 18) return digits.map { small[it.digitToInt()] }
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
