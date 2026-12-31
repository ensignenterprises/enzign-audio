package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.EbookBookmark
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.api.models.EbookReading
import okio.ByteString.Companion.encodeUtf8

/** A place in a shared book that the server hasn't confirmed. */
internal data class KeptPlace(
    /** What the server last confirmed. The reader went on from here. */
    val base: EbookReading,
    val place: EbookReading,
    /** Fingerprints of what was sent since. The server may have taken any one. */
    val sent: List<String> = emptyList(),
    /** Bookmarks removed since. One may have reached the server and come back with another device's save. */
    val gone: List<EbookBookmark> = emptyList(),
    /** Bookmarks added since, also those that [base] had and that were removed in between. */
    val added: List<EbookBookmark> = emptyList(),
) {
    fun isOwn(stored: EbookReading) = stored.samePlace(base) || stored.fingerprint in sent

    /**
     * The place to go on from when the server has [stored]. If that came from
     * another device, only what changed on one side is taken from that side.
     */
    fun resolve(stored: EbookReading): EbookReading {
        if (stored.revision == base.revision || isOwn(stored)) {
            // Without bookmarks, one side is from before they existed, and the server's answer holds.
            val bookmarks = stored.bookmarks?.let { place.bookmarks ?: it }
            return place.copy(revision = stored.revision, bookmarks = bookmarks)
        }
        val here =
            when {
                stored.sameSpot(base) -> place
                place.sameSpot(base) -> stored
                else -> maxOf(stored, place, furthest)
            }
        val bookmarks = mergedBookmarks(stored)?.take(MAX_BOOKMARKS)
        val marks = mergeMarks(base.marks, place.marks, stored.marks)
        return here.copy(revision = stored.revision, marks = marks, bookmarks = bookmarks)
    }

    /** What didn't fit when [resolve] took in the bookmarks of another device. */
    fun overflow(stored: EbookReading): List<EbookBookmark> =
        if (stored.revision == base.revision || isOwn(stored)) {
            emptyList()
        } else {
            mergedBookmarks(stored).orEmpty().drop(MAX_BOOKMARKS)
        }

    private fun mergedBookmarks(stored: EbookReading): List<EbookBookmark>? {
        val there = stored.bookmarks
        val here = place.bookmarks
        if (there == null || here == null) return there
        return mergeBookmarks(base.bookmarks.orEmpty() + gone - added.toSet(), here, there)
    }
}

internal fun EbookReading.samePlace(other: EbookReading) =
    copy(revision = other.revision, bookmarks = other.bookmarks) == other &&
        bookmarks.orEmpty() == other.bookmarks.orEmpty()

internal val EbookReading.fingerprint: String
    get() =
        adapter
            // No bookmarks read the same as from a server or an app that has none.
            .toJson(copy(revision = 0, bookmarks = bookmarks?.ifEmpty { null }))
            .encodeUtf8()
            .sha256()
            .hex()
            .take(FINGERPRINT)

private fun EbookReading.sameSpot(other: EbookReading) =
    copy(revision = other.revision, marks = other.marks, bookmarks = other.bookmarks) == other

private fun mergeMarks(
    base: List<EbookMark>,
    here: List<EbookMark>,
    there: List<EbookMark>,
): List<EbookMark> {
    val (old, ours, theirs) = listOf(base, here, there).map { marks -> marks.associateBy { it.chapter to it.item } }
    return (theirs.keys + ours.keys)
        .mapNotNull { key ->
            val mine = ours[key]
            val other = theirs[key]
            when {
                mine == old[key] -> other
                other == old[key] || mine == other -> mine
                mine == null || other == null -> mine ?: other
                else -> mine.copy(note = joinNotes(mine.note, other.note))
            }
        }.take(MAX_MARKS)
}

/** Both devices edited the note, so both texts stay, as far as they fit. */
private fun joinNotes(
    mine: String,
    other: String,
): String {
    val joined = listOf(mine, other).filter(String::isNotEmpty).joinToString("\n")
    val length = joined.codePointCount(0, joined.length).coerceAtMost(MAX_NOTE)
    return joined.substring(0, joined.offsetByCodePoints(0, length))
}

private val adapter = Serializer.moshi.adapter(EbookReading::class.java)
private val furthest =
    compareBy(EbookReading::percent, EbookReading::chapter, EbookReading::item, EbookReading::offset)
private const val MAX_MARKS = 100
private const val MAX_NOTE = 512
private const val FINGERPRINT = 16
