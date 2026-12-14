package com.ensignenterprises.audio.reader

internal data class ReaderSpine(
    val book: ReaderBook,
    val volume: Int?,
)

internal data class ReaderShelfGroup(
    val key: String,
    val title: String,
    val books: List<ReaderSpine>,
)

private val seriesName =
    Regex("""^(.+?)[\s_.-]+(?:vol(?:ume)?\.?|book|part)[\s_.-]+(\d+)(?:$|[\s_.:-])""", RegexOption.IGNORE_CASE)

internal fun readerShelves(books: List<ReaderBook>): List<ReaderShelfGroup> {
    val series = linkedMapOf<String, MutableList<ReaderSpine>>()
    val names = mutableMapOf<String, String>()
    val standalone = mutableListOf<ReaderSpine>()
    books.forEach { book ->
        val seriesMatch = seriesName.find(book.title)
        val name =
            seriesMatch
                ?.groupValues
                ?.get(1)
                ?.trim()
                ?.trimEnd('-', '.', '_')
                ?.trimEnd()
        val volume = seriesMatch?.groupValues?.get(2)?.toIntOrNull()
        if (name.isNullOrBlank() || volume == null) {
            standalone += ReaderSpine(book, null)
        } else {
            val key = name.lowercase()
            names.putIfAbsent(key, name)
            series.getOrPut(key, ::mutableListOf) += ReaderSpine(book, volume)
        }
    }
    return buildList {
        if (standalone.isNotEmpty()) {
            add(ReaderShelfGroup("", "Bookshelf", standalone.sortedBy { it.book.title.lowercase() }))
        }
        series.toSortedMap().forEach { (key, entries) ->
            add(ReaderShelfGroup(key, names.getValue(key), entries.sortedBy(ReaderSpine::volume)))
        }
    }
}
