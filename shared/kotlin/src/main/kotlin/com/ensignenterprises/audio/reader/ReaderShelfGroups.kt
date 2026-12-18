@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class ReaderSpine(
    val book: ReaderBook,
    val volume: Int?,
)

internal data class ReaderShelfGroup(
    val key: String,
    val title: String,
    val books: List<ReaderSpine>,
)

internal data class ReaderSeries(
    val name: String,
    val volume: Int,
)

private val volumeFirst = Regex("""^vol(?:ume)?\.?\s*(\d+|[ivxlcdm]+)\s*[—–:-]+\s*(.+)$""", RegexOption.IGNORE_CASE)
private val volumeLast =
    Regex(
        """^(.+?)[\s,_.:-]+(?:vol(?:ume)?\.?|book|part)[\s_.-]*(\d+|[ivxlcdm]+)$""",
        RegexOption.IGNORE_CASE,
    )
private val romanDigits = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)

internal fun readerSeries(title: String): ReaderSeries? {
    val first = volumeFirst.matchEntire(title.trim())
    val last = volumeLast.matchEntire(title.trim())
    val name = first?.groupValues?.get(2) ?: last?.groupValues?.get(1) ?: return null
    val number = if (first != null) first.groupValues[1] else checkNotNull(last).groupValues[2]
    val digits = number.uppercase().mapNotNull { romanDigits[it] }
    val volume =
        number.toIntOrNull() ?: digits
            .mapIndexed { index, value ->
                if (value < (digits.getOrNull(index + 1) ?: 0)) -value else value
            }.sum()
    return ReaderSeries(name.trim(), volume).takeIf { volume in 1..999 }
}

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
                            .map { (book, series) -> ReaderSpine(book, series?.volume) }
                            .sortedBy(ReaderSpine::volume),
                    ),
                )
            }
        }
        if (standalone.isNotEmpty()) {
            add(ReaderShelfGroup("", "Books", standalone.map { ReaderSpine(it.first, null) }))
        }
    }
}

internal enum class ReaderCoverStyle { CLOTH, PAPER, BANDS, LEATHER }

private const val FNV_OFFSET = 2166136261u
private const val FNV_PRIME = 16777619u

internal fun coverHash(title: String): UInt =
    title.fold(FNV_OFFSET) { hash, char ->
        (hash xor char.code.toUInt()) * FNV_PRIME
    }

internal fun coverStyle(title: String): ReaderCoverStyle = ReaderCoverStyle.entries[(coverHash(title) % 4u).toInt()]

internal fun spineWidth(book: ReaderBook): Int =
    if (book.sizeBytes > 0) {
        (16 + sqrt(book.sizeBytes / 6.0) / 16).roundToInt().coerceIn(24, 52)
    } else {
        30 + (coverHash(book.title) % 18u).toInt()
    }

internal fun spineHeight(book: ReaderBook): Int = 176 + (coverHash(book.title) % 23u).toInt()
