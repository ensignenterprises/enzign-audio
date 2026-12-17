package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.api.models.LibraryAlbum
import com.ensignenterprises.audio.api.models.LibraryBook

internal data class ShelfEntry(
    val id: String,
    val title: String,
    val artist: String?,
    val book: Boolean,
    val count: Int = 0,
    val narrator: String? = null,
    val series: String? = null,
    val seriesIndex: Double? = null,
) {
    val key get() = if (book) "book/$id" else "album/$id"
}

internal fun LibraryAlbum.entry() = ShelfEntry(id, title, artist, false, trackCount)

internal fun LibraryBook.entry() =
    ShelfEntry(
        id = id,
        title = title,
        artist = author ?: artist,
        book = true,
        count = partCount,
        narrator = narrator,
        series = series,
        seriesIndex = seriesIndex,
    )

internal fun List<ShelfEntry>.promote(entry: ShelfEntry) = listOf(entry) + filterNot { it.key == entry.key }
