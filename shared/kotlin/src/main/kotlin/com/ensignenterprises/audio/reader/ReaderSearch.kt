@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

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
    chapters: List<ReaderChapter>,
    private val index: ReaderWordIndex,
) {
    private val vocabulary = HashMap<String, Int>()
    private val spelled = ArrayList<String>()
    private val words = IntArray(index.total)
    private val counts: IntArray

    /** Where each chapter starts, and the end of the last. */
    private val edges = chapters.indices.map(index::chapterStart) + index.total

    init {
        var next = 0
        chapters.forEach { chapter ->
            (sequenceOf(chapter.title) + chapter.blocks).forEach { text ->
                readerWords(text).forEach { range ->
                    val plain = searchWord(text.substring(range))
                    words[next++] = vocabulary.getOrPut(plain) { spelled.size.also { spelled += plain } }
                }
            }
        }
        counts = IntArray(spelled.size).also { counts -> words.forEach { counts[it]++ } }
    }

    fun find(query: String): ReaderFinds {
        val typed = readerWords(query).take(MAX_TERMS)
        val terms = typed.map { searchWord(query.substring(it)) }.filter(String::isNotEmpty)
        // The last word may still be half typed.
        val last = terms.lastOrNull() ?: return ReaderFinds(query, emptyList())
        val finds =
            phrase(terms, matching { it.startsWith(last) }).ifEmpty {
                if (terms.size == 1) phrase(terms, matching { last in it }) else emptyList()
            }
        val exact = finds.isNotEmpty() || terms.size == 1
        return ReaderFinds(query, if (exact) finds else close(terms), exact)
    }

    private fun matching(test: (String) -> Boolean) = BooleanArray(spelled.size) { test(spelled[it]) }

    private fun phrase(
        terms: List<String>,
        last: BooleanArray,
    ): List<ReaderFind> {
        val first = terms.dropLast(1).map { vocabulary[it] ?: return emptyList() }
        val finds = mutableListOf<ReaderFind>()
        edges.zipWithNext { start, end ->
            for (at in start..end - terms.size) {
                if (last[words[at + first.size]] && first.indices.all { words[at + it] == first[it] }) {
                    finds += ReaderFind(at, terms.size)
                }
            }
        }
        return finds
    }

    /** Passages with most of the words close together, for a phrase remembered a little wrong. */
    private fun close(phrase: List<String>): List<ReaderFind> {
        val terms = phrase.distinct()
        // The last one typed can also be an earlier word again.
        val last = terms.indexOf(phrase.last())
        val termOf = IntArray(spelled.size) { if (spelled[it].startsWith(terms[last])) last else -1 }
        terms.forEachIndexed { term, word -> vocabulary[word]?.let { termOf[it] = term } }

        val found = IntArray(terms.size)
        termOf.forEachIndexed { word, term -> if (term >= 0) found[term] += counts[word] }
        val known = found.filter { it > 0 }.map(::weight)
        if (known.size < 2) return emptyList()
        // Rare words say more than "the". One that isn't in the book counts like the others.
        val weights = found.map { if (it > 0) weight(it) else known.average() }
        val window = CloseWindow(weights, weights.sum() * ENOUGH, reach = phrase.size * 2 + 4)
        edges.zipWithNext { start, end ->
            for (at in start until end) termOf[words[at]].takeIf { it >= 0 }?.let { window.add(at, it) }
            window.endChapter()
        }
        return window.best
            .sortedByDescending { it.second }
            .take(MAX_CLOSE)
            .map { it.first }
    }

    private fun weight(count: Int) = ln(1.0 + words.size.toDouble() / count)

    fun snippet(find: ReaderFind): ReaderSnippet {
        val chapter = index.positionOf(find.word).chapter
        // The title is listed on its own, so the text starts after it.
        val body = index.wordNumber(index.position(chapter, 1))
        val begin = if (body <= find.word) body else edges[chapter]
        val from = maxOf(begin, find.word - WORDS_BEFORE)
        val to = minOf(edges[chapter + 1], find.word + find.length + WORDS_AFTER) - 1
        val text = StringBuilder(if (from > begin) "…" else "")
        var start = 0
        var end = 0
        for (item in index.positionOf(from).item..index.positionOf(to).item) {
            val shown = index.wordsOf(from..to, chapter, item) ?: continue
            val block = index.text(chapter, item)
            val ranges = readerWords(block)
            if (text.isNotEmpty() && text.toString() != "…") text.append(' ')
            val cut = if (shown.first == 0) block.indexOfFirst { !it.isWhitespace() } else ranges[shown.first].first
            val shift = text.length - cut
            index.wordsOf(find.words, chapter, item)?.let { match ->
                if (end == 0) start = ranges[match.first].first + shift
                end = ranges[match.last].last + 1 + shift
            }
            val whole = shown.last == ranges.lastIndex
            text.append(block.substring(cut, if (whole) block.length else ranges[shown.last].last + 1).trimEnd())
            if (!whole) text.append('…')
        }
        return ReaderSnippet(text.toString(), start until end)
    }

    private companion object {
        const val MAX_TERMS = 40
        const val MAX_CLOSE = 50
        const val ENOUGH = 0.6
        const val WORDS_BEFORE = 6
        const val WORDS_AFTER = 14
    }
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
