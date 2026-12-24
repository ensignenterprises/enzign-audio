package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.api.models.LibraryAlbum
import com.ensignenterprises.audio.api.models.LibraryBook
import com.ensignenterprises.audio.api.models.LibraryStoryFolder

/** An album or story on a shelf. In recents it can also be a [song], which opens its [album]. */
internal data class ShelfEntry(
    val id: String,
    val title: String,
    val artist: String?,
    val book: Boolean,
    val count: Int = 0,
    val narrator: String? = null,
    val series: String? = null,
    val seriesIndex: Double? = null,
    val folder: LibraryStoryFolder? = null,
    val folderCard: Boolean = false,
    val song: Boolean = false,
    val album: ShelfEntry? = null,
) {
    val key
        get() =
            when {
                folderCard -> "story-folder/$id"
                book -> "book/$id"
                song -> "track/$id"
                else -> "album/$id"
            }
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
        folder = folder,
    )

internal fun List<ShelfEntry>.promote(entry: ShelfEntry) = listOf(entry) + filterNot { it.key == entry.key }

internal fun List<ShelfEntry>.storyCards(): List<ShelfEntry> =
    map { entry ->
        val folder = entry.folder ?: return@map entry
        ShelfEntry(
            id = "${folder.rootId}/${folder.path}",
            title = folder.name,
            artist = null,
            book = true,
            folderCard = true,
        )
    }.distinctBy(ShelfEntry::key)

internal fun LibraryBook.continueEntry(): ShelfEntry {
    val entry = entry()
    val folder = folder ?: return entry
    return entry.copy(artist = listOfNotNull(folder.name, entry.artist).distinct().joinToString(" · "))
}
