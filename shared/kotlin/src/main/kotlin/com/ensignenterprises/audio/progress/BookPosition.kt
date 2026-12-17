package com.ensignenterprises.audio.progress

import com.ensignenterprises.audio.api.models.Progress
import com.ensignenterprises.audio.platform.ShelfPreferences

/** A spoken position: a part of a book, the offset within it and when it was recorded. */
internal data class BookPosition(
    val bookId: String,
    val partId: String,
    val positionMs: Long,
    val updatedAtMs: Long,
    val rate: Float = 1f,
    val finished: Boolean = false,
)

/**
 * Book positions saved on this phone. Earlier versions cleared the part when
 * a book finished and saved no time; those count as older than any other.
 */
internal fun ShelfPreferences.devicePositions(): List<BookPosition> =
    read {
        keys.filter { it.startsWith(PART_PREFIX) }.mapNotNull { savedPosition(it.removePrefix(PART_PREFIX)) }
    }

internal fun ShelfPreferences.devicePosition(book: String): BookPosition? = read { savedPosition(book) }

private fun ShelfPreferences.savedPosition(book: String): BookPosition? {
    val part = getString(PART_PREFIX + book, null)?.takeIf { it.isNotEmpty() } ?: return null
    return BookPosition(
        book,
        part,
        getLong(POSITION_PREFIX + book, 0),
        getLong(UPDATED_PREFIX + book, 0),
        getFloat(RATE_PREFIX + book, 1f),
        getBoolean(FINISHED_PREFIX + book, false),
    )
}

/**
 * Picks where to resume a book: the newer of this phone's and the server's
 * position, or nowhere if the newer one finished the book.
 */
internal fun newerPosition(
    local: BookPosition?,
    server: Progress?,
): BookPosition? {
    val remote =
        server?.let {
            BookPosition(
                it.id,
                it.trackId,
                it.positionMs,
                it.updatedAt.toInstant().toEpochMilli(),
                it.playbackRate,
                it.finishedAt != null,
            )
        }
    val newer =
        when {
            remote == null -> local
            local == null -> remote
            local.updatedAtMs > remote.updatedAtMs -> local
            else -> remote
        }
    return newer?.takeUnless { it.finished }
}

internal const val PART_PREFIX = "part/book/"
internal const val POSITION_PREFIX = "position/book/"
internal const val UPDATED_PREFIX = "updated/book/"
internal const val RATE_PREFIX = "rate/book/"
internal const val FINISHED_PREFIX = "finished/book/"
internal const val UPLOADED_PREFIX = "uploaded/book/"

internal fun ShelfPreferences.savePosition(position: BookPosition) {
    val book = position.bookId
    update(
        PART_PREFIX + book to position.partId,
        POSITION_PREFIX + book to position.positionMs,
        UPDATED_PREFIX + book to position.updatedAtMs,
        RATE_PREFIX + book to position.rate,
        FINISHED_PREFIX + book to position.finished,
    )
}
