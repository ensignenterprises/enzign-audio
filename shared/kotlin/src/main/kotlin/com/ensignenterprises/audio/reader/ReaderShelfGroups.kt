@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class ReaderSpine(
    val book: ReaderBook,
    val volume: Int?,
    val part: Int? = null,
    /** The title without its volume and part. */
    val name: String = book.title,
)

internal data class ReaderShelfGroup(
    val key: String,
    val title: String,
    val books: List<ReaderSpine>,
)

internal data class ReaderSeries(
    val name: String,
    val volume: Int,
    val part: Int? = null,
)

private val volumeFirst = Regex("""^vol(?:ume)?\.?\s*(\d+|[ivxlcdm]+)\s*[—–:-]+\s*(.+)$""", RegexOption.IGNORE_CASE)
private val volumeLast =
    Regex(
        """^(.+?)[\s,_.:-]+(?:vol(?:ume)?\.?|book|part)[\s_.-]*(\d+|[ivxlcdm]+)$""",
        RegexOption.IGNORE_CASE,
    )
private val partLast =
    Regex("""^(.+?)[\s,_.:(—–-]+part[\s_.-]*(\d+|[ivxlcdm]+)(?:\s+of\s+\d+)?\)?$""", RegexOption.IGNORE_CASE)
private val romanDigits = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)

internal fun readerSeries(title: String): ReaderSeries? {
    // "Vol. 7 — Name - Part 1 of 2" is volume 7 of Name, not a series called "Name - Part 1 of 2".
    partLast.matchEntire(title.trim())?.let { split ->
        val part = seriesNumber(split.groupValues[2])
        if (part in 1..99) numberedSeries(split.groupValues[1])?.let { return it.copy(part = part) }
    }
    return numberedSeries(title.trim())
}

private fun numberedSeries(title: String): ReaderSeries? {
    val first = volumeFirst.matchEntire(title)
    val last = volumeLast.matchEntire(title)
    val name = first?.groupValues?.get(2) ?: last?.groupValues?.get(1) ?: return null
    val volume = seriesNumber(if (first != null) first.groupValues[1] else checkNotNull(last).groupValues[2])
    return ReaderSeries(name.trim(), volume).takeIf { volume in 1..999 }
}

private fun seriesNumber(number: String): Int {
    val digits = number.uppercase().mapNotNull { romanDigits[it] }
    return number.toIntOrNull() ?: digits
        .mapIndexed { index, value ->
            if (value < (digits.getOrNull(index + 1) ?: 0)) -value else value
        }.sum()
}

internal fun readerSpine(
    book: ReaderBook,
    series: ReaderSeries? = readerSeries(book.title),
): ReaderSpine = ReaderSpine(book, series?.volume, series?.part, series?.name ?: book.title)

internal fun readerShelves(books: List<ReaderBook>): List<ReaderShelfGroup> {
    val entries = books.map { book -> book to readerSeries(book.title) }
    val grouped =
        entries.filter { it.second != null }.groupBy {
            it.second
                ?.name
                ?.lowercase()
                .orEmpty()
        }
    val standalone = entries.filter { (_, series) -> series == null || grouped[series.name.lowercase()]?.size == 1 }
    return buildList {
        grouped.toSortedMap().forEach { (key, group) ->
            if (group.size > 1) {
                add(
                    ReaderShelfGroup(
                        key,
                        checkNotNull(group.first().second).name,
                        group
                            .map { (book, series) -> readerSpine(book, series) }
                            .sortedWith(compareBy(ReaderSpine::volume, ReaderSpine::part)),
                    ),
                )
            }
        }
        if (standalone.isNotEmpty()) {
            add(ReaderShelfGroup("", "Books", standalone.map { (book, series) -> readerSpine(book, series) }))
        }
    }
}

private const val FNV_OFFSET = 2166136261u
private const val FNV_PRIME = 16777619u

internal fun coverHash(title: String): UInt =
    title.fold(FNV_OFFSET) { hash, char ->
        (hash xor char.code.toUInt()) * FNV_PRIME
    }

/** Volumes need room for their number; other books are as thick as their text is long. */
internal fun spineWidth(entry: ReaderSpine): Int {
    val book = entry.book
    val width =
        if (book.sizeBytes > 0) {
            (16 + sqrt(book.sizeBytes / 6.0) / 16).roundToInt().coerceIn(24, 52)
        } else {
            30 + (coverHash(book.title) % 18u).toInt()
        }
    return if (entry.volume == null) width else width.coerceAtLeast(37)
}

/** The volumes of a set are nearly the same height. */
internal fun spineHeight(entry: ReaderSpine): Int =
    if (entry.volume == null) 164 + (coverHash(entry.book.title) % 25u).toInt() else 177 + entry.volume * 5 % 4

/** Fills each shelf before starting the next. */
internal fun shelfRows(
    books: List<ReaderSpine>,
    available: Float,
): List<List<ReaderSpine>> {
    val rows = mutableListOf(mutableListOf<ReaderSpine>())
    var used = 0
    for (entry in books) {
        val width = spineWidth(entry) + 1
        if (rows.last().isNotEmpty() && used + width > available) {
            rows += mutableListOf<ReaderSpine>()
            used = 0
        }
        rows.last() += entry
        used += width
    }
    return rows
}

/** The last book on a shelf with room to spare leans on the others, unless it belongs to a set. */
internal fun lastBookLeans(
    row: List<ReaderSpine>,
    available: Float,
): Boolean = row.size > 2 && row.last().volume == null && available - row.sumOf { spineWidth(it) + 1 } > 40
