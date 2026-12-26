@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

/** The marks between two words, split into those that close the first and those that open the second. */
internal class SpeechMarks(
    val after: String,
    val lead: String,
    /** The words are one: "well-known". */
    val glued: Boolean = false,
)

/** Remembers which quotation marks are open, because a straight one looks the same at both ends. */
internal class SpeechMarkReader {
    private var straightOpen = false
    private var singleOpen = false
    private val after = StringBuilder()
    private val lead = StringBuilder()

    fun read(
        gap: String,
        followsWord: Boolean,
        precedesWord: Boolean,
    ): SpeechMarks {
        if (followsWord && precedesWord && gap in hyphens) return SpeechMarks("", "", glued = true)
        after.clear()
        lead.clear()
        var spaced = !followsWord
        var at = 0
        while (at < gap.length) {
            val mark = gap[at]
            when {
                mark.isWhitespace() -> spaced = true
                opens(mark, spaced && touchesNext(gap, at, precedesWord)) -> open(mark)
                closes(mark, precedesWord) -> close(mark)
                mark == '.' -> at = dots(gap, at)
                mark in stops -> add(stops.getValue(mark))
                isDash(gap, at, spaced) -> {
                    add('—')
                    spaced = true
                }
            }
            at++
        }
        return SpeechMarks(after.toString(), lead.toString())
    }

    private fun touchesNext(
        gap: String,
        at: Int,
        precedesWord: Boolean,
    ): Boolean = gap.getOrNull(at + 1)?.let { !it.isWhitespace() && it !in ",.;:!?—–-" } ?: precedesWord

    /** A hyphen on its own, or two of them, is meant as a dash. */
    private fun isDash(
        gap: String,
        at: Int,
        spaced: Boolean,
    ): Boolean {
        val next = gap.getOrNull(at + 1)
        val alone = spaced || next == '-' || next?.isWhitespace() == true
        return gap[at] in "—–―" || gap[at] == '-' && alone
    }

    private fun opens(
        mark: Char,
        fits: Boolean,
    ): Boolean =
        when (mark) {
            '“', '«', '„', '(', '[' -> true
            '"' -> !straightOpen && fits
            '‘', '\'' -> fits
            else -> false
        }

    private fun open(mark: Char) {
        lead.append(if (mark in "([") '(' else '“')
        if (mark == '"') straightOpen = true
        if (mark in "‘'") singleOpen = true
    }

    private fun closes(
        mark: Char,
        precedesWord: Boolean,
    ): Boolean =
        when (mark) {
            '”', '»', '"', ')', ']' -> true
            '’', '\'' -> singleOpen && (after.isNotEmpty() || !precedesWord)
            else -> false
        }

    private fun close(mark: Char) {
        after.append(if (mark in ")]") ')' else '”')
        if (mark == '"') straightOpen = false
        if (mark in "’'") singleOpen = false
    }

    /** Three dots, with or without spaces between them, are one ellipsis. */
    private fun dots(
        gap: String,
        from: Int,
    ): Int {
        val last = from + ellipsis.matchAt(gap, from)!!.value.length - 1
        add(if (last > from) '…' else '.')
        return last
    }

    private fun add(mark: Char) {
        if (after.lastOrNull() != mark && !(mark == '.' && after.lastOrNull() == '…')) after.append(mark)
    }

    private companion object {
        val ellipsis = Regex("\\.(?: ?\\.)*")
        val hyphens = setOf("-", "\u2010", "\u2011", "\u00AD")
        val stops = ",;:!?…".associateWith { it } + mapOf('。' to '.', '！' to '!', '？' to '?')
    }
}
