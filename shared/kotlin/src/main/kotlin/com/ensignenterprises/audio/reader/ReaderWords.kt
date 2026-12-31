package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.EbookBookmark

// Word offsets are shared with Swift. The expressions use the same Unicode categories.
private const val COMPLETE_PERCENT = 100

private val wordPattern = Regex("""[\p{L}\p{M}\p{N}]+(?:['’][\p{L}\p{M}\p{N}]+)*""")
private val sentenceEnd = Regex("""[.!?。！？]+["'’”)]*\s*$""")

internal fun readerWords(text: String): List<IntRange> = wordPattern.findAll(text).map(MatchResult::range).toList()

internal fun List<IntRange>.wordAt(character: Int): Int {
    val index = binarySearchBy(character) { it.first }
    return if (index >= 0) index else (-index - 2).coerceAtLeast(0)
}

internal fun List<IntRange>.boundaryWord(character: Int): Int? {
    val index = wordAt(character)
    return index.takeIf { getOrNull(it)?.contains(character) == true }
}

/** Only cumulative word counts are retained. Character ranges are computed for visible or spoken blocks. */
@Suppress("TooManyFunctions")
internal class ReaderWordIndex(
    private val chapters: List<ReaderChapter>,
) {
    private val starts =
        chapters.map { chapter ->
            IntArray(chapter.blocks.size + 2).apply {
                this[1] = wordPattern.findAll(chapter.title).count()
                chapter.blocks.forEachIndexed { index, text ->
                    this[index + 2] = this[index + 1] + wordPattern.findAll(text).count()
                }
            }
        }
    private val chapterStarts = starts.runningFold(0) { total, blocks -> total + blocks.last() }

    private val lineWidths = chapters.map { lazy { printedLineWidth(it.blocks) } }

    /** The usual line length of a chapter that stores printed lines, or 0 when it stores paragraphs. */
    fun lineWidth(chapter: Int): Int = lineWidths[chapter].value

    fun text(
        chapter: Int,
        item: Int,
    ): String = if (item == 0) chapters[chapter].title else chapters[chapter].blocks[item - 1]

    fun position(
        chapter: Int,
        item: Int,
        offset: Int = 0,
    ): ReaderPosition {
        val safeChapter = chapter.coerceIn(chapters.indices)
        val blocks = starts[safeChapter]
        val safeItem = item.coerceIn(0, blocks.lastIndex - 1)
        val safeOffset = offset.coerceIn(0, (blocks[safeItem + 1] - blocks[safeItem] - 1).coerceAtLeast(0))
        val before = chapterStarts[safeChapter] + blocks[safeItem] + safeOffset
        val percent = (before.toLong() * COMPLETE_PERCENT / chapterStarts.last().coerceAtLeast(1)).toInt()
        return ReaderPosition(safeChapter, safeItem, safeOffset, percent)
    }

    val total: Int get() = chapterStarts.last()

    fun chapterStart(chapter: Int): Int = chapterStarts[chapter]

    fun chapterWords(chapter: Int): Int = starts[chapter].last()

    /** Words in the book before [at]. */
    fun wordNumber(at: ReaderPosition): Int = chapterStarts[at.chapter] + starts[at.chapter][at.item] + at.offset

    /** How much of its item is before [at]. */
    fun partOfItem(at: ReaderPosition): Float {
        val words = starts[at.chapter]
        return at.offset.toFloat() / (words[at.item + 1] - words[at.item]).coerceAtLeast(1)
    }

    /** Which words of an item are among these [words] of the book. */
    fun wordsOf(
        words: IntRange,
        chapter: Int,
        item: Int,
    ): IntRange? {
        val before = chapterStarts[chapter] + starts[chapter][item]
        val count = starts[chapter][item + 1] - starts[chapter][item]
        return (maxOf(0, words.first - before)..minOf(count - 1, words.last - before)).takeUnless(IntRange::isEmpty)
    }

    /** The place of the word with this number in the book. */
    fun positionOf(word: Int): ReaderPosition {
        val at = word.coerceIn(0, (total - 1).coerceAtLeast(0))
        // Empty chapters and blank lines start at the same word as what follows them.
        val chapter = (chapterStarts.indexOfFirst { it > at } - 1).coerceIn(chapters.indices)
        val within = at - chapterStarts[chapter]
        val item = (starts[chapter].indexOfFirst { it > within } - 1).coerceAtLeast(0)
        return position(chapter, item, within - starts[chapter][item])
    }

    /** Where a bookmark shows. One from another copy of the book can be past the end of this one. */
    fun position(bookmark: EbookBookmark): ReaderPosition = position(bookmark.chapter, bookmark.item, bookmark.offset)

    fun position(saved: ReaderPosition): ReaderPosition =
        position(saved.chapter, saved.item, saved.offset).let {
            if (saved.percent == COMPLETE_PERCENT) it.copy(percent = COMPLETE_PERCENT) else it
        }

    fun nextBlock(at: ReaderPosition): ReaderPosition? =
        if (at.item < chapters[at.chapter].blocks.size) {
            position(at.chapter, at.item + 1)
        } else if (at.chapter < chapters.lastIndex) {
            position(at.chapter + 1, 0)
        } else {
            null
        }

    /** Skip blank paragraphs while retaining chapter boundaries for the sleep timer. */
    fun nextNarrationBlock(at: ReaderPosition): ReaderPosition? =
        generateSequence(nextBlock(at), ::nextBlock).firstOrNull { block ->
            val counts = starts[block.chapter]
            block.item == 0 || counts[block.item + 1] > counts[block.item]
        }

    private fun previousBlock(at: ReaderPosition): ReaderPosition? =
        if (at.item > 0) {
            position(at.chapter, at.item - 1)
        } else if (at.chapter > 0) {
            position(at.chapter - 1, chapters[at.chapter - 1].blocks.size)
        } else {
            null
        }

    /** Whether the first word of a block is in the middle of a sentence. */
    private fun runsOnInto(block: ReaderPosition): Boolean {
        val line = previousBlock(block)?.takeIf { it.chapter == block.chapter } ?: return false
        val width = lineWidth(block.chapter)
        return runsOn(
            NarrationBlock(line, text(line.chapter, line.item), width),
            NarrationBlock(block, text(block.chapter, block.item), width),
        )
    }

    fun skipSentence(
        at: ReaderPosition,
        forward: Boolean,
    ): ReaderPosition {
        var block = at
        while (true) {
            val text = text(block.chapter, block.item)
            val words = readerWords(text)
            val boundaries =
                words.indices.filter { index ->
                    if (index == 0) {
                        !runsOnInto(block)
                    } else {
                        val gap = text.substring(words[index - 1].last + 1, words[index].first)
                        sentenceEnd.containsMatchIn(gap)
                    }
                }
            val offset =
                if (block == at) {
                    if (forward) boundaries.firstOrNull { it > at.offset } else boundaries.lastOrNull { it < at.offset }
                } else {
                    if (forward) boundaries.firstOrNull() else boundaries.lastOrNull()
                }
            if (offset != null) return position(block.chapter, block.item, offset)
            block = (if (forward) nextBlock(block) else previousBlock(block)) ?: return at
        }
    }
}

// Old device books stored a pixel offset. The sign distinguishes persisted word indexes from those offsets.
internal fun ReaderPosition.toLocalStorage(): ReaderPosition = copy(offset = -1 - offset)

internal fun ReaderPosition.fromLocalStorage(): ReaderPosition = copy(offset = if (offset < 0) -1 - offset else 0)
