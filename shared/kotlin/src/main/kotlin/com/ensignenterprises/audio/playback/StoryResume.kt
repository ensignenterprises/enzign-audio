package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.progress.BookPosition

/** Where to enter the story, relative to any of its queue entries. */
internal data class StoryResume(
    val partOffset: Int,
    val positionMs: Long,
)

internal fun storyFolderQueue(
    stories: List<LibraryBookDetail>,
    selected: Int,
    positions: Map<String, BookPosition>,
): QueueStart {
    val entries =
        stories.flatMap { story ->
            val book = story.book
            val saved = positions[book.id]?.takeUnless { it.finished }
            val partIndex = story.parts.indexOfFirst { it.id == saved?.partId }
            val position =
                saved?.positionMs?.takeIf { partIndex >= 0 }?.let {
                    val duration = story.parts[partIndex].durationMs
                    it.coerceIn(0, if (duration > 0) duration else Long.MAX_VALUE)
                }
            story.parts.mapIndexed { index, part ->
                part
                    .bookEntry(PairedOrigin, book.id, book.title, book.author ?: book.artist ?: part.artist)
                    .copy(storyResume = position?.let { StoryResume(partIndex - index, it) })
            }
        }
    val first = stories.take(selected).sumOf { it.parts.size }
    val resume = entries[first].storyResume
    val rate = positions[stories[selected].book.id]?.takeIf { resume != null }?.rate?.coerceIn(MIN_RATE, MAX_RATE)
    return QueueStart(
        entries,
        first + (resume?.partOffset ?: 0),
        resume?.positionMs ?: 0,
        repeat = RepeatMode.OFF,
        speed = rate,
    )
}

internal fun List<QueueEntry>.storyResume(
    from: Int,
    to: Int,
): StoryResume? = this[to].storyResume?.takeIf { this[from].item.bookId != this[to].item.bookId }
