package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.api.models.LibrarySong
import com.ensignenterprises.audio.api.models.LibraryTrack

internal enum class MusicSort(
    val label: String,
) {
    TITLE("Title"),
    ARTIST("Artist"),
    ALBUM("Album"),
    DURATION("Duration"),
}

// The first component is an opaque root ID. Only its display label reaches
// the screen. Components are compared individually so Live never matches Live2.
internal fun LibrarySong.inFolder(folder: List<String>): Boolean =
    folder.isEmpty() ||
        (
            rootId == folder.first() &&
                folders.size >= folder.size - 1 &&
                folders.subList(0, folder.size - 1) == folder.drop(1)
        )

internal fun List<LibrarySong>.subfolders(folder: List<String>): List<String> =
    asSequence()
        .filter { it.inFolder(folder) }
        .mapNotNull { if (folder.isEmpty()) it.rootId else it.folders.getOrNull(folder.size - 1) }
        .distinct()
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
        .toList()

internal fun List<LibrarySong>.selectMusic(
    folder: List<String>,
    filter: String,
    sort: MusicSort,
): List<LibraryTrack> {
    val term = filter.trim()
    val tracks =
        asSequence().filter { it.inFolder(folder) }.map { it.track }.filter {
            term.isEmpty() ||
                listOfNotNull(it.title, it.artist, it.collection, it.codec).any { field ->
                    field.contains(term, true)
                }
        }
    val order =
        when (sort) {
            MusicSort.TITLE -> compareBy<LibraryTrack> { it.title.lowercase() }
            MusicSort.ARTIST -> compareBy<LibraryTrack> { it.artist.orEmpty().lowercase() }
            MusicSort.ALBUM ->
                compareBy<LibraryTrack> { it.collection.orEmpty().lowercase() }
                    .thenBy { it.discNumber ?: 1 }
                    .thenBy { it.trackNumber ?: Int.MAX_VALUE }
            MusicSort.DURATION -> compareBy<LibraryTrack> { it.durationMs }
        }
    return tracks.sortedWith(order.thenBy { it.title.lowercase() }.thenBy { it.id }).toList()
}

internal fun List<LibrarySong>.selectSpoken(folder: List<String>): List<LibraryTrack> =
    filter { it.inFolder(folder) }
        .sortedWith(
            compareBy<LibrarySong> { it.rootId }
                .thenBy { it.folders.joinToString("/").lowercase() }
                .thenBy { it.folders.joinToString("/") }
                .thenBy { it.folderStoryIndex ?: Int.MAX_VALUE }
                .thenBy {
                    it.track.collection
                        .orEmpty()
                        .lowercase()
                }.thenBy { it.partIndex ?: Int.MAX_VALUE }
                .thenBy { it.track.id },
        ).groupBy { it.track.bookId }
        .values
        .flatten()
        .map { it.track }
