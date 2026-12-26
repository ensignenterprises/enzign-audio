@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

private val PRINTED_LINES = 30..160
private const val FULL_LINE = 0.7
private const val SHORTEST_BROKEN_LINE = 25
private const val LONGEST_PASSAGE = 2000

/** Keeps a file without any punctuation from becoming one passage. */
private const val JOINING_LIMIT = 20_000

/** Android's speech service refuses more than 4,000 characters. */
private const val LONGEST_PART = 2000
private val sentenceBreak = Regex("""[.!?…]["'”’)\]]*\s""")
private const val LONGEST_PAGE_NUMBER = 4
private val finished = Regex("""[.!?…:;。！？]["'”’)\]]*$""")
private val bullet = Regex("""^(?:[•*·▪–—-]\s|\(?\d{1,3}[.)]\s).*""", RegexOption.DOT_MATCHES_ALL)

internal class NarrationBlock(
    val position: ReaderPosition,
    val text: String,
    /** The usual length of a printed line when the book breaks its paragraphs into lines, otherwise 0. */
    val lineWidth: Int = 0,
) {
    val words by lazy { readerWords(text) }
    val startCharacter get() = words.getOrNull(position.offset)?.first
}

/** Text that is read without a halt: a paragraph, even when the book stores it as several lines. */
internal class NarrationPassage(
    val blocks: List<NarrationBlock>,
    /** The last passage of a chapter, or its title. */
    val endsSection: Boolean = false,
) {
    private val starts = IntArray(blocks.size)
    val text: String

    init {
        val joined = StringBuilder()
        blocks.forEachIndexed { index, block ->
            if (index > 0) {
                val line = joined.trimEnd().length
                joined.setLength(line)
                // "beau-" and "tiful" are one word. The parts of "well-known" still sound right as one.
                val split = joined.endsWith("-") && splitsWord(blocks[index - 1], block)
                if (split) joined.setLength(line - 1) else joined.append(' ')
            }
            starts[index] = joined.length
            joined.append(block.text)
        }
        text = joined.toString()
    }

    val words by lazy { readerWords(text) }
    val startWord get() = blocks.first().position.offset

    /** The offset of the first word to read, or null when there is none. */
    val startCharacter get() = words.getOrNull(startWord)?.first

    /** The text from there on. */
    val unread get() = startCharacter?.let(text::substring).orEmpty()

    /** The book's own place for a character of [text]. */
    fun place(character: Int): NarrationPlace {
        val index = starts.indexOfLast { it <= character }.coerceAtLeast(0)
        return NarrationPlace(blocks[index], character - starts[index])
    }

    /** The rest of the passage after a word that was already heard. */
    fun from(place: NarrationPlace): NarrationPassage {
        val index = blocks.indexOf(place.block).coerceAtLeast(0)
        val block = blocks[index]
        val word = block.words.wordAt(place.character)
        val rest = NarrationBlock(block.position.copy(offset = word), block.text, block.lineWidth)
        return NarrationPassage(listOf(rest) + blocks.drop(index + 1), endsSection)
    }
}

internal class NarrationPlace(
    val block: NarrationBlock,
    val character: Int,
)

private fun splitsWord(
    line: NarrationBlock,
    next: NarrationBlock,
): Boolean {
    val before =
        line.text
            .trimEnd()
            .dropLast(1)
            .lastOrNull()
    return before?.isLetter() == true && startsLower(next)
}

/** The usual line length of a chapter whose paragraphs are broken into printed lines, or 0. */
internal fun printedLineWidth(blocks: List<String>): Int {
    val lines = blocks.map { it.trim() }.filter(String::isNotEmpty)
    if (lines.size < 4) return 0
    val width = lines.map(String::length).sorted()[(lines.size - 1) * 9 / 10]
    val full = lines.filter { it.length >= width * FULL_LINE }
    val broken = full.count { !finished.containsMatchIn(it) }
    return if (width in PRINTED_LINES && full.size * 5 >= lines.size * 2 && broken * 2 >= full.size) width else 0
}

/** Joins lines that belong to one paragraph and drops page numbers between them. */
internal fun narrationPassages(blocks: Sequence<NarrationBlock>): Sequence<NarrationPassage> =
    sequence {
        var passage = mutableListOf<NarrationBlock>()
        for (block in blocks) {
            val last = passage.lastOrNull()
            when {
                last == null -> passage += block
                isPageNumber(block) -> Unit
                continues(last, block, passage.sumOf { it.text.length }) -> passage += block
                else -> {
                    val changes = last.position.chapter != block.position.chapter
                    yield(NarrationPassage(passage, endsSection = changes || last.position.item == 0))
                    passage = mutableListOf(block)
                }
            }
        }
        if (passage.isNotEmpty()) yield(NarrationPassage(passage, endsSection = true))
    }

private fun isPageNumber(block: NarrationBlock): Boolean {
    val text = block.text.trim()
    val number = text.length in 1..LONGEST_PAGE_NUMBER && text.all(Char::isDigit)
    return number && block.lineWidth > 0 && block.position.item > 0
}

/** Whether a sentence goes on from one printed line to the next. */
internal fun runsOn(
    line: NarrationBlock,
    next: NarrationBlock,
): Boolean = continues(line, next, 0) && !finished.containsMatchIn(line.text.trimEnd())

private fun continues(
    line: NarrationBlock,
    next: NarrationBlock,
    length: Int,
): Boolean {
    val text = line.text.trimEnd()
    val adjacent = next.position.item == line.position.item + 1
    val ended = finished.containsMatchIn(text)
    val full = line.lineWidth > 0 && text.length >= line.lineWidth * FULL_LINE
    return when {
        !canContinue(line, next, length) -> false
        // The importer divides very long paragraphs after a space.
        adjacent && isDivided(line.text) -> true
        // A sentence can run on over a page break.
        !ended && startsLower(next) && text.length >= SHORTEST_BROKEN_LINE -> adjacent || full
        else -> adjacent && full && (!ended || length < LONGEST_PASSAGE)
    }
}

private fun canContinue(
    line: NarrationBlock,
    next: NarrationBlock,
    length: Int,
): Boolean {
    val inChapter = line.position.item > 0 && line.position.chapter == next.position.chapter
    return inChapter && length <= JOINING_LIMIT && line.words.isNotEmpty() && !bullet.matches(next.text)
}

private fun isDivided(text: String) = text.length > 480 && text.endsWith(' ')

/** The rest of a text in parts that every system voice accepts, each ending with a sentence if it can. */
internal fun speechParts(
    text: String,
    from: Int,
): List<IntRange> {
    val parts = mutableListOf<IntRange>()
    var start = from
    while (text.length - start > LONGEST_PART) {
        val part = text.substring(start, start + LONGEST_PART)
        val sentence =
            sentenceBreak
                .findAll(part)
                .lastOrNull()
                ?.range
                ?.last
        val end = sentence ?: part.lastIndexOf(' ').takeIf { it > 0 } ?: part.lastIndex
        parts += start..start + end
        start += end + 1
    }
    parts += start..text.lastIndex
    return parts
}

private fun startsLower(block: NarrationBlock): Boolean {
    val first = block.text.firstOrNull { !it.isWhitespace() }
    return first?.isLowerCase() == true
}
