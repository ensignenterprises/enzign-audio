package com.ensignenterprises.audio.progress

import android.content.SharedPreferences
import com.ensignenterprises.audio.api.models.Progress

/** A spoken position: a part of a book, the offset within it and when it was recorded. */
internal data class BookPosition(
    val bookId: String,
    val partId: String,
    val positionMs: Long,
    val updatedAtMs: Long,
    val rate: Float = 1f,
    val finished: Boolean = false,
)

/** Book positions this phone saved before progress moved to the server. */
internal fun SharedPreferences.devicePositions(): List<BookPosition> =
    all.keys
        .filter { it.startsWith(PART_PREFIX) }
        .mapNotNull { key ->
            val book = key.removePrefix(PART_PREFIX)
            val part = getString(key, null)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            BookPosition(book, part, getLong(POSITION_PREFIX + book, 0), getLong(UPDATED_PREFIX + book, 0))
        }

/**
 * Picks where to resume a book: the newer of this phone's and the server's
 * position. A position this phone saved before it recorded times counts as
 * older than any server position.
 */
internal fun newerPosition(
    local: BookPosition?,
    server: Progress?,
): BookPosition? {
    val remote =
        server?.takeIf { it.finishedAt == null }?.let {
            BookPosition(it.id, it.trackId, it.positionMs, it.updatedAt.toInstant().toEpochMilli(), it.playbackRate)
        }
    return when {
        remote == null -> local
        local == null -> remote
        local.updatedAtMs > remote.updatedAtMs -> local
        else -> remote
    }
}

internal const val PART_PREFIX = "part/book/"
internal const val POSITION_PREFIX = "position/book/"
internal const val UPDATED_PREFIX = "updated/book/"
internal const val POSITIONS_MOVED = "positions-moved"
