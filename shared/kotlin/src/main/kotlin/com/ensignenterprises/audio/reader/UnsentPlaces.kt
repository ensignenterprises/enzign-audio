package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookBookmark
import com.ensignenterprises.audio.api.models.EbookReading
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.squareup.moshi.JsonDataException
import retrofit2.HttpException
import java.io.IOException
import java.net.HttpURLConnection.HTTP_CONFLICT

/**
 * Places in shared books that the server hasn't taken yet, so that closing
 * the reader without a connection loses nothing. They are kept by title and
 * format, because a book's ID changes when its file is copied again.
 */
internal class UnsentPlaces(
    private val preferences: ShelfPreferences,
) {
    val device = DeviceBookmarks(preferences)

    operator fun get(book: Ebook): KeptPlace? =
        try {
            preferences.getString(book.unsentKey, null)?.let(adapter::fromJson)
        } catch (_: JsonDataException) {
            null
        } catch (_: IOException) {
            null
        }

    fun keep(
        book: Ebook,
        kept: KeptPlace,
    ) = synchronized(lock) { preferences.update(book.unsentKey to adapter.toJson(kept)) }

    /** Returns false, and changes nothing, if the reader has moved on from [expected]. */
    fun replace(
        book: Ebook,
        expected: KeptPlace,
        kept: KeptPlace,
    ): Boolean =
        synchronized(lock) {
            val unchanged = get(book) == expected
            if (unchanged) keep(book, kept)
            unchanged
        }

    /** Keeps the bookmarks of [place] here if the server that gave [answer] went back to a version without them. */
    fun keepUntaken(
        book: Ebook,
        answer: EbookReading,
        place: EbookReading,
        gone: Collection<EbookBookmark>,
    ) {
        val bookmarks = place.bookmarks
        if (answer.bookmarks == null && bookmarks != null) device.change(book.bookmarksKey, bookmarks, gone)
    }

    /** Drops [sent], unless the reader has moved on since. */
    fun forget(
        book: Ebook,
        sent: EbookReading,
    ) = synchronized(lock) {
        if (get(book)?.place?.samePlace(sent) == true) preferences.update(book.unsentKey to null)
    }

    private val Ebook.unsentKey get() = "unsent-place/$title.${format.value}"

    private companion object {
        /** Shared, because the shelf and an open book each have their own instance. */
        val lock = Any()
        val adapter = Serializer.moshi.adapter(KeptPlace::class.java)
    }
}

/** The profile's place in [book], after sending what this device still kept. */
@Suppress("ReturnCount")
internal suspend fun EbooksApi.settledPlace(
    book: Ebook,
    unsent: UnsentPlaces?,
): EbookReading {
    var stored = getEbookReading(book.id)
    repeat(SETTLE_TRIES) {
        val kept = unsent?.get(book) ?: return stored
        // The open book saved while this answer was on its way.
        if (stored.revision < kept.base.revision) stored = getEbookReading(book.id)
        unsent.keepUntaken(book, stored, kept.place, kept.gone)
        unsent.device.change(book.bookmarksKey, kept.overflow(stored), emptyList())
        val place = kept.resolve(stored)
        if (place == stored) {
            unsent.forget(book, kept.place)
            return stored
        }
        // Nothing sent for an earlier revision can still be taken.
        val same = stored.revision == kept.base.revision
        val sent = (if (same) kept.sent else emptyList()) + place.fingerprint
        val next =
            if (same) {
                KeptPlace(stored, place, sent.distinct(), kept.gone, kept.added)
            } else {
                KeptPlace(stored, place, sent)
            }
        if (unsent.replace(book, kept, next)) {
            try {
                val saved = saveEbookReading(book.id, place)
                unsent.keepUntaken(book, saved, place, kept.gone)
                unsent.forget(book, place)
                return saved
            } catch (error: HttpException) {
                if (error.code() != HTTP_CONFLICT) return place
            } catch (_: IOException) {
                return place
            }
        }
        // The open book or another device saved in between.
        stored = getEbookReading(book.id)
    }
    return unsent?.get(book)?.place ?: stored
}

private const val SETTLE_TRIES = 3
