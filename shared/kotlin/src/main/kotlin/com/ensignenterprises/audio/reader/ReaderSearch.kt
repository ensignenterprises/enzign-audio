@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.text.Normalizer
import kotlin.math.ln

/** A passage a search found: [length] words of the book, the first of them number [word]. */
internal data class ReaderFind(
    val word: Int,
    val length: Int,
) {
    val words: IntRange get() = word until word + length
}

/** What a search found. Without [exact] matches these are passages that share most of the words, best first. */
internal data class ReaderFinds(
    val query: String,
    val finds: List<ReaderFind>,
    val exact: Boolean = true,
    /** How much of the phrase the best passage has. Less than 1 also when a word is only part of another. */
    val likeness: Double = 1.0,
)

/** The text around a find, with the characters that matched. */
internal data class ReaderSnippet(
    val text: String,
    val match: IntRange,
)

/**
 * Finds words and phrases in a book, on this device. Every word of the book
 * becomes a number, so a phrase is found across line breaks and whatever its
 * capitals, accents and punctuation are. The Swift reader does the same.
 */
internal class ReaderSearch(
    /** Which of the [spelled] words comes at each place in the book. */
    private val words: IntArray,
    private val spelled: List<String>,
    /** Where each chapter starts, and the end of the last. */
    private val edges: IntArray,
) {
    private val counts by lazy { IntArray(spelled.size).also { counts -> words.forEach { counts[it]++ } } }

    val wordCount get() = words.size

    /** One pass over the few thousand different words of a book, so nothing else has to be kept for it. */
    private fun numbers(terms: List<String>): Map<String, Int> {
        val wanted = terms.toSet()
        return buildMap { spelled.forEachIndexed { number, word -> if (word in wanted) put(word, number) } }
    }

    fun find(query: String): ReaderFinds {
        val typed = readerWords(query).take(MAX_TERMS)
        val terms = typed.map { searchWord(query.substring(it)) }.filter(String::isNotEmpty)
        // The last word may still be half typed.
        val last = terms.lastOrNull() ?: return ReaderFinds(query, emptyList())
        val finds = phrase(terms, matching { it.startsWith(last) })
        return when {
            finds.isNotEmpty() -> ReaderFinds(query, finds)
            terms.size == 1 -> ReaderFinds(query, phrase(terms, matching { last in it }), likeness = INSIDE)
            else -> close(query, terms)
        }
    }

    /** For [read]. Big-endian numbers, then the words with a line for each. */
    fun bytes(): ByteArray {
        val spelling = spelled.joinToString("\n").toByteArray()
        val sizes = intArrayOf(FORMAT, edges.size, words.size, spelling.size)
        val bytes = ByteBuffer.allocate((sizes.size + edges.size + words.size) * Int.SIZE_BYTES + spelling.size)
        listOf(sizes, edges, words).forEach { numbers -> numbers.forEach(bytes::putInt) }
        return bytes.put(spelling).array()
    }

    private fun matching(test: (String) -> Boolean) = BooleanArray(spelled.size) { test(spelled[it]) }

    private fun phrase(
        terms: List<String>,
        last: BooleanArray,
    ): List<ReaderFind> {
        val numbers = numbers(terms)
        val first = terms.dropLast(1).map { numbers[it] ?: return emptyList() }
        val finds = mutableListOf<ReaderFind>()
        edges.toList().zipWithNext { start, end ->
            for (at in start..end - terms.size) {
                if (last[words[at + first.size]] && first.indices.all { words[at + it] == first[it] }) {
                    finds += ReaderFind(at, terms.size)
                }
            }
        }
        return finds
    }

    /** Passages with most of the words close together, for a phrase remembered a little wrong. */
    private fun close(
        query: String,
        phrase: List<String>,
    ): ReaderFinds {
        val terms = phrase.distinct()
        // The last one typed can also be an earlier word again.
        val last = terms.indexOf(phrase.last())
        val termOf = IntArray(spelled.size) { if (spelled[it].startsWith(terms[last])) last else -1 }
        val numbers = numbers(terms)
        terms.forEachIndexed { term, word -> numbers[word]?.let { termOf[it] = term } }

        val found = IntArray(terms.size)
        termOf.forEachIndexed { word, term -> if (term >= 0) found[term] += counts[word] }
        val known = found.filter { it > 0 }.map(::weight)
        if (known.size < 2) return ReaderFinds(query, emptyList(), exact = false)
        // Rare words say more than "the". One that isn't in the book counts like the others.
        val weights = found.map { if (it > 0) weight(it) else known.average() }
        val window = CloseWindow(weights, weights.sum() * ENOUGH, reach = phrase.size * 2 + 4)
        edges.toList().zipWithNext { start, end ->
            for (at in start until end) termOf[words[at]].takeIf { it >= 0 }?.let { window.add(at, it) }
            window.endChapter()
        }
        val best = window.best.sortedByDescending { it.second }.take(MAX_CLOSE)
        val likeness = best.firstOrNull()?.let { it.second / weights.sum() } ?: 0.0
        return ReaderFinds(query, best.map { it.first }, exact = false, likeness)
    }

    private fun weight(count: Int) = ln(1.0 + words.size.toDouble() / count)

    companion object {
        private const val MAX_TERMS = 40
        private const val MAX_CLOSE = 50
        private const val ENOUGH = 0.6
        private const val INSIDE = 0.5

        /** Raise it when words are split or spelled differently, so every book is read again. */
        private const val FORMAT = 1

        private const val HEADER = 4 * Int.SIZE_BYTES

        /** How many edges, words and bytes of spelling a file has. Null when it isn't there or isn't whole. */
        private fun sizes(file: File): List<Int>? {
            val sizes =
                try {
                    DataInputStream(file.inputStream()).use { input -> List(4) { input.readInt() } }
                } catch (_: IOException) {
                    return null
                }
            val (edges, words, spelling) = sizes.drop(1)
            val whole = HEADER + (edges.toLong() + words) * Int.SIZE_BYTES + spelling
            return sizes.drop(1).takeIf { sizes[0] == FORMAT && sizes.min() >= 0 && file.length() == whole }
        }

        /** How many words the book in a file has, without reading it all. None in a book without text. */
        fun wordCount(file: File): Int? = sizes(file)?.get(1)

        fun read(file: File): ReaderSearch? {
            val (edges, words, spelling) = sizes(file) ?: return null
            val bytes = file.readBytes()
            val numbers = ByteBuffer.wrap(bytes, HEADER, bytes.size - HEADER).asIntBuffer()
            val from = IntArray(edges).also(numbers::get)
            val order = IntArray(words).also(numbers::get)
            val text = String(bytes, bytes.size - spelling, spelling)
            return ReaderSearch(order, if (words == 0) emptyList() else text.split('\n'), from)
        }
    }
}

/** Reads a whole book, which takes a moment. */
internal fun readerSearch(
    chapters: List<ReaderChapter>,
    index: ReaderWordIndex,
): ReaderSearch {
    val vocabulary = HashMap<String, Int>()
    val spelled = ArrayList<String>()
    val words = IntArray(index.total)
    var next = 0
    chapters.forEach { chapter ->
        (sequenceOf(chapter.title) + chapter.blocks).forEach { text ->
            readerWords(text).forEach { range ->
                val plain = searchWord(text.substring(range))
                words[next++] = vocabulary.getOrPut(plain) { spelled.size.also { spelled += plain } }
            }
        }
    }
    return ReaderSearch(words, spelled, IntArray(chapters.size + 1, index::chapterStart))
}

private const val WORDS_BEFORE = 6
private const val WORDS_AFTER = 14

/** The text around a find. */
internal fun ReaderWordIndex.snippet(find: ReaderFind): ReaderSnippet {
    val chapter = positionOf(find.word).chapter
    // The title is listed on its own, so the text starts after it.
    val body = wordNumber(position(chapter, 1))
    val begin = if (body <= find.word) body else chapterStart(chapter)
    val from = maxOf(begin, find.word - WORDS_BEFORE)
    val to = minOf(chapterStart(chapter + 1), find.word + find.length + WORDS_AFTER) - 1
    val shownText = StringBuilder(if (from > begin) "…" else "")
    var start = 0
    var end = 0
    for (item in positionOf(from).item..positionOf(to).item) {
        val shown = wordsOf(from..to, chapter, item) ?: continue
        val block = text(chapter, item)
        val ranges = readerWords(block)
        if (shownText.isNotEmpty() && shownText.toString() != "…") shownText.append(' ')
        val cut = if (shown.first == 0) block.indexOfFirst { !it.isWhitespace() } else ranges[shown.first].first
        val shift = shownText.length - cut
        wordsOf(find.words, chapter, item)?.let { match ->
            if (end == 0) start = ranges[match.first].first + shift
            end = ranges[match.last].last + 1 + shift
        }
        val whole = shown.last == ranges.lastIndex
        shownText.append(block.substring(cut, if (whole) block.length else ranges[shown.last].last + 1).trimEnd())
        if (!whole) shownText.append('…')
    }
    return ReaderSnippet(shownText.toString(), start until end)
}

/** Slides over the words of a phrase and keeps the best passage wherever enough of them are within [reach] words. */
private class CloseWindow(
    private val weights: List<Double>,
    private val enough: Double,
    private val reach: Int,
) {
    val best = mutableListOf<Pair<ReaderFind, Double>>()
    private val hits = ArrayDeque<Pair<Int, Int>>()
    private val seen = IntArray(weights.size)

    fun add(
        at: Int,
        term: Int,
    ) {
        hits.addLast(at to term)
        seen[term]++
        while (at - hits.first().first >= reach || seen[hits.first().second] > 1) seen[hits.removeFirst().second]--
        val score = weights.indices.sumOf { if (seen[it] > 0) weights[it] else 0.0 }
        if (score < enough) return
        val find = ReaderFind(hits.first().first, at - hits.first().first + 1)
        val before = best.lastOrNull()
        if (before == null || before.first.words.last < find.word) {
            best += find to score
        } else if (score > before.second || score == before.second && find.length < before.first.length) {
            best[best.lastIndex] = find to score
        }
    }

    fun endChapter() {
        hits.clear()
        seen.fill(0)
    }
}

private val accents = Regex("[\\u0300-\\u036F]")

/** A word without capitals, accents, apostrophes and ligatures. */
internal fun searchWord(word: String): String {
    val ascii = word.all { it.code < 128 }
    val plain = if (ascii) word else Normalizer.normalize(word, Normalizer.Form.NFKD).replace(accents, "")
    return plain.lowercase().filterNot { it == '\'' || it == '’' }
}

/** Writes beside the file first, so an app closed midway never leaves half of one. */
internal fun File.replaceWith(bytes: ByteArray) {
    parentFile.mkdirs()
    // Other accounts of a computer can't read a file made this way.
    val unfinished = Files.createTempFile(parentFile.toPath(), name, ".new")
    try {
        Files.write(unfinished, bytes)
        Files.move(unfinished, toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(unfinished)
    }
}
