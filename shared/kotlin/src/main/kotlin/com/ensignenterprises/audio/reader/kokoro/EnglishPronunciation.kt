@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

/** Turns English text into the sounds, stresses and marks that the voices were trained on. */
internal class EnglishPronunciation(
    private val sounds: EnglishSounds,
) {
    private val tables = sounds.tables

    fun words(text: String): List<SpeechWord> = Reading(PassageText(text)).words().flatMap(::parts)

    /** A number with a hundred digits is one word in the book, but too long to say in one go. */
    private fun parts(word: SpeechWord): List<SpeechWord> {
        if (word.phones.length <= LONGEST_WORD) return listOf(word)
        val parts = mutableListOf("")
        for (sound in word.phones.split(' ').flatMap { it.chunked(LONGEST_WORD) }) {
            if (parts.last().length + sound.length > LONGEST_WORD) parts += ""
            parts[parts.lastIndex] = (parts.last() + " " + sound).trim()
        }
        return parts.mapIndexed { index, phones ->
            val last = index == parts.lastIndex
            SpeechWord(
                offset = word.offset,
                phones = phones,
                lead = if (index == 0) word.lead else "",
                after = if (last) word.after else "",
                rest = if (last) word.rest else Rest.NONE,
                glued = index == 0 && word.glued,
            )
        }
    }

    /** What a word turned out to be, besides an ordinary one. */
    private class Spoken(
        val phones: String,
        /** Its period belongs to the word and ends nothing. */
        val shortened: Boolean = false,
        /** It has no marks of its own, like either part of "1,000.50". */
        val bare: Boolean = false,
    )

    @Suppress("TooManyFunctions")
    private inner class Reading(
        private val text: PassageText,
    ) {
        private val numbers = EnglishNumbers(text, sounds)
        private val result = mutableListOf<SpeechWord>()
        private var covered = -1
        private var coveredJoins = false
        private var unit: String? = null

        fun words(): List<SpeechWord> {
            if (text.ranges.isEmpty()) return emptyList()
            val reader = SpeechMarkReader()
            var opening = reader.read(text.before(0), followsWord = false, precedesWord = true)
            for (index in text.ranges.indices) {
                val more = index < text.ranges.lastIndex
                val marks = reader.read(text.gap(index), followsWord = true, precedesWord = more)
                add(index, opening, marks)
                opening = marks
            }
            return result
        }

        private fun add(
            index: Int,
            opening: SpeechMarks,
            marks: SpeechMarks,
        ) {
            val spoken = spoken(index, marks.after)
            val after = marksAfter(index, spoken, marks)
            val phones = spoken.phones + extras(index)
            val follows = result.lastOrNull()?.phones?.isNotEmpty() == true && phones.isNotEmpty()
            val compound = opening.glued && follows && !(text.isNumber(index) && text.isNumber(index - 1))
            val ownMark = isFootnote(index) || tables.has("clipped", text.plain[index]) && text.followsApostrophe(index)
            result +=
                SpeechWord(
                    offset = text.ranges[index].first,
                    phones = if (compound) lean(index, phones) else phones,
                    lead = if (ownMark) opening.lead.dropLast(1) else opening.lead,
                    after = after,
                    rest = rest(index, after, marks.lead),
                    glued = compound || follows && lettersRunOn(index),
                    joiner = tables.has("joiner", text.plain[index]),
                )
        }

        private fun marksAfter(
            index: Int,
            spoken: Spoken,
            marks: SpeechMarks,
        ): String {
            val continues = marks.after == "." && text.startsLower(index + 1)
            return when {
                spoken.bare -> ""
                isFootnote(index) -> marks.after.replaceFirst(")", "")
                spoken.shortened || continues -> marks.after.replaceFirst(".", "")
                else -> marks.after
            }
        }

        private fun rest(
            index: Int,
            after: String,
            nextLead: String,
        ): Rest =
            when {
                index == text.ranges.lastIndex -> Rest.SENTENCE
                after.any { it in ".!?…" } && !text.startsLower(index + 1) -> Rest.SENTENCE
                after.any { it in ".!?…,;:—)" } || nextLead.startsWith("(") -> Rest.CLAUSE
                else -> Rest.NONE
            }

        private fun spoken(
            index: Int,
            after: String,
        ): Spoken {
            val word = text.plain[index]
            return when {
                index <= covered -> Spoken("", bare = index < covered || coveredJoins)
                word.isEmpty() || isFootnote(index) -> Spoken("")
                fractionSign(word.last()) != null -> Spoken(fraction(word))
                word[0].isDigit() -> number(index)
                else -> numeral(index)?.let(::Spoken) ?: measure(index) ?: dotted(index) ?: Spoken(plain(index, after))
            }
        }

        private fun isFootnote(index: Int): Boolean {
            val bracketed = text.before(index).endsWith("[") && text.gap(index).startsWith("]")
            return bracketed && text.isNumber(index)
        }

        private fun fraction(word: String): String {
            val (high, low) = checkNotNull(fractionSign(word.last()))
            val whole = word.dropLast(1)
            if (whole.isEmpty() || !whole.all(Char::isDigit)) return sounds.sounds(fractionWords(high, low))
            val part = fractionWords(high, low)
            // "Two and a half", but "two and three quarters".
            val spoken = if (high == "1") A + " " + sounds.sounds(part.drop(1)) else sounds.sounds(part)
            return sounds.sounds(cardinal(whole) + "and") + " " + spoken
        }

        private fun number(index: Int): Spoken {
            val reading = numbers.read(index, unit)
            covered = reading.last
            coveredJoins = reading.joinsNext
            unit = reading.unit
            return Spoken(reading.phones, bare = covered > index || coveredJoins)
        }

        /** Words the page writes as signs, and the currency of "$5 million". */
        private fun extras(index: Int): String {
            val gap = text.gap(index).trimStart()
            val money = unit?.takeIf { tables.has("magnitude", text.plain[index]) }?.also { unit = null }
            return listOfNotNull(
                money,
                "percent".takeIf { gap.startsWith("%") },
                "and".takeIf { gap.startsWith("&") },
            ).joinToString("") { " " + sounds.sound(it) }
        }

        /** The feet of "6 ft." or "6 ft tall". */
        private fun measure(index: Int): Spoken? {
            val unit = tables.value("after-number", text.plain[index])
            val name = unit?.takeIf { text.isNumber(index - 1) } ?: return null
            return Spoken(sounds.sounds(name.split(' ')), shortened = !capitalFollows(index))
        }

        private fun capitalFollows(index: Int): Boolean =
            text.startsUpper(index + 1) ||
                text.raw
                    .getOrNull(index + 1)
                    ?.first()
                    ?.isDigit() == true

        private fun dotted(index: Int): Spoken? {
            if (!text.gap(index).startsWith(".")) return null
            val word = text.plain[index]
            val title = tables.value("title", word)?.takeIf { text.startsUpper(index + 1) }
            val always = title ?: tables.value("anywhere", word)
            val counted = tables.value("before-number", word)?.takeIf { text.isNumber(index + 1) }
            val short = tables.value("short", word)
            return when {
                word == "st" -> street(index)
                always != null -> Spoken(sounds.sound(always), shortened = true)
                counted != null -> Spoken(sounds.sound(counted), shortened = true)
                short != null -> Spoken(sounds.sound(short), shortened = !capitalFollows(index))
                isInitial(index) -> initial(index, capitalFollows(index))
                else -> null
            }
        }

        /** "St. Paul" is a saint and "Baker St." a street. */
        private fun street(index: Int): Spoken {
            val named =
                text.startsUpper(index - 1) && text.plain[index - 1] != "the" && result.last().rest != Rest.SENTENCE
            val name = sounds.sound(if (named) "street" else "saint")
            return Spoken(name, shortened = !named || !text.startsUpper(index + 1))
        }

        private fun isInitial(index: Int): Boolean {
            val follows = index > 0 && lettersRunOn(index)
            val leads = index < text.ranges.lastIndex && lettersRunOn(index + 1)
            // "Said I." ends a sentence.
            val named = if (text.raw[index] == "I") startsInitials(index) else text.startsUpper(index)
            return text.isLetter(index) && (named || follows || leads)
        }

        /** The letters of "p.m." are said together. */
        private fun lettersRunOn(index: Int): Boolean {
            val letters = text.isLetter(index - 1) && text.isLetter(index)
            return letters && text.gap(index - 1) == "."
        }

        /** "J. R. R. Tolkien", "U.S." and "5 p.m." Only a small one before a capital ends the sentence. */
        private fun initial(
            index: Int,
            upperNext: Boolean,
        ): Spoken {
            val name = sounds.sound(text.plain[index])
            val more = text.gap(index) == "."
            val ends = index == text.ranges.lastIndex || upperNext && !more && text.raw[index][0].isLowerCase()
            return Spoken(if (more) half(name) else name, shortened = !ends)
        }

        /** "Chapter IV", "Henry IV" and "Type II". */
        private fun numeral(index: Int): String? {
            val raw = text.raw[index]
            val value =
                text.plain[index]
                    .takeIf { raw.all { it in "IVXLC" } }
                    ?.let(::roman)
                    ?.toString()
            val numbered = tables.has("numbered", text.plain.getOrNull(index - 1))
            val named = text.startsUpper(index - 1) && tables.has("monarch", text.plain[index - 1])
            return when {
                value == null || !counts(index, numbered || named) -> null
                raw == "IV" && !numbered && isDrip(index) -> sounds.letters("iv")
                named -> sounds.sounds(listOf("the") + ordinal(value))
                else -> sounds.sounds(cardinal(value))
            }
        }

        /** "An IV drip" and "started an IV". */
        private fun isDrip(index: Int): Boolean {
            val article = tables.has("article", text.plain.getOrNull(index - 1))
            return article || text.startsLower(index - 1)
        }

        /** Whether a numeral stands for a number and not for a letter or the reader. */
        private fun counts(
            index: Int,
            follows: Boolean,
        ): Boolean =
            when (text.raw[index]) {
                "I" -> isCountedI(index) || isHeading(index)
                "V", "X" -> follows || isHeading(index)
                else -> text.raw[index].length > 1
            }

        /** "V. In the Golden Age", unless the passage starts with a name like "V. S. Naipaul". */
        private fun isHeading(index: Int): Boolean {
            val alone = text.ranges.size == 1
            return index == 0 && (alone || text.gap(0).startsWith(".") && !startsInitials(0))
        }

        /** Whether another initial follows, as in "I. M. Pei". */
        private fun startsInitials(index: Int): Boolean =
            text.isLetter(index + 1) && text.startsUpper(index + 1) && text.gap(index + 1).startsWith(".")

        /** The one of "Act I, Scene I", but not the reader in "the book I read" or "Book I read". */
        private fun isCountedI(index: Int): Boolean {
            if (!text.startsUpper(index - 1)) return false
            val previous = text.plain[index - 1]
            val worldWar = previous == "war" && text.plain.getOrNull(index - 2) == "world"
            val follows = !text.startsLower(index + 1) || tables.has("after-numeral", text.plain[index + 1])
            return worldWar || follows && (tables.has("numbered", previous) || tables.has("monarch", previous))
        }

        @Suppress("CyclomaticComplexMethod")
        private fun plain(
            index: Int,
            after: String,
        ): String {
            val word = text.plain[index]
            val ends = index == text.ranges.lastIndex || after.any { it !in "“”" }
            return when {
                isSpelled(index) -> sounds.letters(word)
                word == "a" -> if (after.any { it in ",.;:!?”" }) sounds.sound(word) else A
                word == "i" -> half(sounds.sound(word))
                word == "the" -> if (vowelFollows(index)) "ði" else "ðə"
                word == "to" && ends -> sounds.accent("tˈu")
                word == "to" -> if (vowelFollows(index)) "tʊ" else "tə"
                word == "used" && text.plain.getOrNull(index + 1) == "to" -> sounds.accent("jˈust")
                word == "read" && tables.has("past-after", neighbour(index)) -> "ɹˈɛd"
                word == "n" && text.followsApostrophe(index) -> "ən"
                word.endsWith("in") && text.gap(index).firstOrNull()?.let { it in "'’" } == true -> droppedG(word)
                else -> homograph(index) ?: ordinary(index, ends)
            }
        }

        private fun vowelFollows(index: Int): Boolean {
            val next = text.plain.getOrNull(index + 1).orEmpty()
            val phones =
                when {
                    next.isEmpty() -> ""
                    fractionSign(next.last()) != null -> fraction(next)
                    isSpelled(index + 1) -> sounds.letters(next)
                    next[0].isDigit() -> sounds.sound(cardinal(next.takeWhile(Char::isDigit)).first())
                    else -> sounds.sound(next)
                }
            return startsWithVowelSound(phones)
        }

        /** Capitals that aren't a word are read as letters, unless the whole line shouts. */
        private fun isSpelled(index: Int): Boolean {
            val word = text.plain[index]
            val shouting = text.isUpper(index - 1) || text.isUpper(index + 1)
            val letters = text.isUpper(index) && word.length <= 5 && word.none(Char::isDigit)
            return letters && !shouting && (word == "us" || !sounds.isWord(word))
        }

        /** "Goin'" is "going" with another ending. */
        private fun droppedG(word: String): String {
            val whole = sounds.known(word + "g") ?: return sounds.sound(word)
            return whole.dropLast(1) + "n"
        }

        /** The word before, unless a mark comes between. */
        private fun neighbour(index: Int): String? {
            val together = result.lastOrNull()?.rest == Rest.NONE
            return if (together) text.plain[index - 1] else null
        }

        /** "A real live leg". No plain verb can follow "a" and one more word. */
        private fun describesOne(index: Int): Boolean {
            val together = result.size > 1 && result.takeLast(2).all { it.rest == Rest.NONE }
            return together && tables.has("single", text.plain[index - 2]) && !text.plain[index].endsWith("s")
        }

        private fun opensClause(previous: String?) = previous == null || tables.has("joins-clause", previous)

        private fun homograph(index: Int): String? {
            val (noun, verb, usual) = tables.row("homograph", text.plain[index]) ?: return null
            val previous = neighbour(index)
            val before = if (text.plain[index].endsWith("s")) "verb-s-after" else "verb-after"
            val asVerb =
                when {
                    tables.has("noun-after", previous) -> false
                    tables.has(before, previous) -> true
                    describesOne(index) -> false
                    tables.has("pointer", text.plain.getOrNull(index + 1)) -> opensClause(previous) // "Close that door"
                    tables.has("verb-before", text.plain.getOrNull(index + 1)) -> true
                    else -> usual == "verb"
                }
            return sounds.accent(if (asVerb) verb else noun)
        }

        private fun ordinary(
            index: Int,
            ends: Boolean,
        ): String {
            val phones = sounds.sound(text.plain[index])
            return when {
                ends && tables.has("final", text.plain[index]) -> strong(phones)
                text.startsUpper(index) && phones.isNotEmpty() && !hasStress(phones) -> half(strong(phones))
                else -> phones
            }
        }

        /** Gives the two halves of "well-known" one main stress between them. */
        private fun lean(
            index: Int,
            phones: String,
        ): String {
            val before = result.last()
            if (!hasMainStress(before.phones) || !hasMainStress(phones)) return phones
            val second =
                tables.has("lean-second", text.plain[index - 1]) ||
                    adjectiveEndings.any { text.plain[index].endsWith(it) }
            if (second) result[result.lastIndex] = before.with(half(before.phones))
            return if (second) phones else half(phones)
        }
    }

    private companion object {
        const val A = "ɐ"
        const val LONGEST_WORD = 100
        val adjectiveEndings = listOf("ed", "en", "ing")
    }
}
