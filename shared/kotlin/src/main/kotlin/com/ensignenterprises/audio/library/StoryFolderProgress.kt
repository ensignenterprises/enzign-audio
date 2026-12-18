package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.progress.BookPosition

/** Positions in folder playback order, with null for a story that hasn't been played. */
internal fun nextStoryIndex(positions: List<BookPosition?>): Int? {
    if (positions.isEmpty()) return null
    val mostRecent =
        positions.indices
            .filter { positions[it]?.finished == false }
            .maxByOrNull { requireNotNull(positions[it]).updatedAtMs }
    val afterFinished = positions.indexOfLast { it?.finished == true } + 1
    return mostRecent ?: (afterFinished until positions.size).firstOrNull { positions[it]?.finished != true } ?: 0
}

internal fun List<LibraryBookDetail>.matchingStories(query: String): List<IndexedValue<LibraryBookDetail>> {
    val term = query.trim()
    return withIndex().filter { (_, story) ->
        term.isEmpty() ||
            listOfNotNull(story.book.title, story.book.author, story.book.artist, story.book.narrator)
                .any { it.contains(term, ignoreCase = true) } ||
            story.parts.any { it.matchesDetail(term) }
    }
}

/** Continue from the most recent unfinished volume. Replay from the start after finishing the series. */
internal fun seriesPlaybackOrder(
    ids: List<String>,
    positions: Map<String, BookPosition>,
): List<String> {
    val unique = ids.distinct()
    val unfinished = unique.filter { positions[it]?.finished != true }
    val start = nextStoryIndex(unfinished.map(positions::get)) ?: return unique
    return unfinished.drop(start)
}
