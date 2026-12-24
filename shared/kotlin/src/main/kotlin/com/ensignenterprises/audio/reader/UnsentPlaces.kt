package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookReading
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.squareup.moshi.JsonDataException
import retrofit2.HttpException
import java.io.IOException

/**
 * Places in shared books that the server hasn't taken yet, so that closing
 * the reader without a connection loses nothing. Each keeps the revision it
 * was changed from. They are kept by title and format, because a book's ID
 * changes when its file is copied again.
 */
internal class UnsentPlaces(
    private val preferences: ShelfPreferences,
) {
    operator fun get(book: Ebook): EbookReading? =
        try {
            preferences.getString(book.unsentKey, null)?.let(adapter::fromJson)
        } catch (_: JsonDataException) {
            null
        } catch (_: IOException) {
            null
        }

    fun keep(
        book: Ebook,
        place: EbookReading,
    ) = preferences.update(book.unsentKey to adapter.toJson(place))

    /** Drops [sent], unless the reader has moved on since. */
    fun forget(
        book: Ebook,
        sent: EbookReading,
    ) {
        if (get(book)?.samePlace(sent) == true) preferences.update(book.unsentKey to null)
    }

    private val Ebook.unsentKey get() = "unsent-place/$title.${format.value}"

    private companion object {
        val adapter = Serializer.moshi.adapter(EbookReading::class.java)
    }
}

internal fun EbookReading.samePlace(other: EbookReading) = copy(revision = other.revision) == other

private const val MAX_MARKS = 100
private val furthest =
    compareBy(EbookReading::percent, EbookReading::chapter, EbookReading::item, EbookReading::offset)

/**
 * The place to go on from. If another device saved after [kept] was read,
 * the furthest place wins, with the highlights of both.
 */
internal fun resolvePlace(
    kept: EbookReading?,
    server: EbookReading,
): EbookReading =
    when {
        kept == null || kept.samePlace(server) -> server
        kept.revision == server.revision -> kept
        else -> {
            val further = if (furthest.compare(kept, server) > 0) kept else server
            val marks = (server.marks + kept.marks).distinctBy { it.chapter to it.item }.take(MAX_MARKS)
            further.copy(revision = server.revision, marks = marks)
        }
    }

/** The profile's place in [book], after sending what this device still kept. */
internal suspend fun EbooksApi.settledPlace(
    book: Ebook,
    unsent: UnsentPlaces?,
): EbookReading {
    val server = getEbookReading(book.id)
    val kept = unsent?.get(book) ?: return server
    val place = resolvePlace(kept, server)
    return try {
        val settled = if (place == server) server else saveEbookReading(book.id, place)
        unsent.forget(book, kept)
        settled
    } catch (_: HttpException) {
        place
    } catch (_: IOException) {
        place
    }
}
