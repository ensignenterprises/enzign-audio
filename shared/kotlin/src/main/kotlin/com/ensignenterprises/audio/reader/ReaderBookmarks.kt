package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookBookmark
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Types
import java.io.IOException

internal const val MAX_BOOKMARKS = 100

/**
 * Bookmarks that stay on this device: those of its own books, and those of
 * shared books while their server is too old to take them.
 */
internal class DeviceBookmarks(
    private val preferences: ShelfPreferences,
) {
    operator fun get(key: String): List<EbookBookmark> =
        try {
            preferences
                .getString(PREFIX + key, null)
                ?.let(adapter::fromJson)
                .orEmpty()
        } catch (_: JsonDataException) {
            emptyList()
        } catch (_: IOException) {
            emptyList()
        }

    operator fun set(
        key: String,
        bookmarks: List<EbookBookmark>,
    ) = preferences.update(PREFIX + key to bookmarks.ifEmpty { null }?.let(adapter::toJson))

    /** Adds [bookmarks] and takes [gone] away. Others that wait here stay. */
    fun change(
        key: String,
        bookmarks: List<EbookBookmark>,
        gone: Collection<EbookBookmark>,
    ) {
        this[key] = (get(key) - gone.toSet() + bookmarks).distinct()
    }

    private companion object {
        const val PREFIX = "bookmarks/"
        val adapter =
            Serializer.moshi.adapter<List<EbookBookmark>>(
                Types.newParameterizedType(List::class.java, EbookBookmark::class.java),
            )
    }
}

/** A book's ID changes when its file is copied again, so its title and format name it. */
internal val Ebook.bookmarksKey get() = "$title.${format.value}"

internal val EbookBookmark.position get() = ReaderPosition(chapter, item, offset)

internal val ReaderPosition.bookmark get() = EbookBookmark(chapter, item, offset)

/** Compares places in reading order. */
internal val readingOrder = compareBy(ReaderPosition::chapter, ReaderPosition::item, ReaderPosition::offset)

/** The words on screen, from the start of the first line to the start of the last one. */
internal data class ReaderSpan(
    val top: ReaderPosition,
    val bottom: ReaderPosition,
) {
    operator fun contains(at: ReaderPosition): Boolean {
        val started = readingOrder.compare(at, top) >= 0
        return started && readingOrder.compare(at, bottom) <= 0
    }
}

/**
 * The bookmark button: takes the page's bookmarks away, or adds one at [at] if
 * it has none. [placeOf] tells where a bookmark shows in this copy of the book.
 */
internal fun List<EbookBookmark>.toggled(
    page: ReaderSpan,
    at: ReaderPosition,
    placeOf: (EbookBookmark) -> ReaderPosition = { it.position },
): List<EbookBookmark> {
    val others = filterNot { placeOf(it) in page }
    return when {
        others.size < size -> others
        size < MAX_BOOKMARKS -> (this + at.bookmark).sortedWith(compareBy(readingOrder) { it.position })
        else -> this
    }
}

/**
 * Keeps what was added on either side since [base], and leaves out what was
 * removed on either. Can be over the limit.
 */
internal fun mergeBookmarks(
    base: List<EbookBookmark>,
    here: List<EbookBookmark>,
    there: List<EbookBookmark>,
): List<EbookBookmark> =
    (there + here)
        .distinct()
        .filter { (it in here && it in there) || it !in base }
