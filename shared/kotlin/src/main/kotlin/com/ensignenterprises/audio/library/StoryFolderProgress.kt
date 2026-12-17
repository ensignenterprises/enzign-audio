package com.ensignenterprises.audio.library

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
