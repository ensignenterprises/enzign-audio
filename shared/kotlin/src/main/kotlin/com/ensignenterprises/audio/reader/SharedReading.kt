package com.ensignenterprises.audio.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.IOException
import java.net.HttpURLConnection.HTTP_CONFLICT

internal class SharedReading(
    val api: EbooksApi,
    val id: String,
    private var current: EbookReading,
    val document: ReaderDocument,
    private val book: Ebook? = null,
    private val unsent: UnsentPlaces? = null,
) {
    private val lock = Mutex()
    private var pending = current
    val revision: Int get() = current.revision
    var marks by mutableStateOf(current.marks)

    /** Saves without an answer. The server may have taken any one of them. */
    private val unanswered = ArrayDeque<EbookReading>()

    suspend fun save(change: (EbookReading) -> EbookReading): EbookReading =
        lock.withLock {
            pending = change(pending)
            if (pending != current) {
                val place = pending
                book?.let { unsent?.keep(it, place) }
                current = send(place)
                pending = current
                book?.let { unsent?.forget(it, place) }
            }
            current
        }

    private suspend fun send(place: EbookReading): EbookReading {
        val saved =
            try {
                api.saveEbookReading(id, place)
            } catch (error: HttpException) {
                val stored = if (error.code() == HTTP_CONFLICT) ownSave() else null
                if (stored == null) {
                    if (error.code() != HTTP_CONFLICT) remember(place)
                    throw error
                }
                api.saveEbookReading(id, place.copy(revision = stored.revision))
            } catch (error: IOException) {
                remember(place)
                throw error
            }
        unanswered.clear()
        return saved
    }

    /** A conflict may be with this reader's own save, whose answer was lost. */
    private suspend fun ownSave(): EbookReading? {
        val stored = api.getEbookReading(id)
        return stored.takeIf { unanswered.any { it.samePlace(stored) } }
    }

    private fun remember(place: EbookReading) {
        unanswered += place
        if (unanswered.size > MAX_UNANSWERED) unanswered.removeFirst()
    }
}

private const val MAX_UNANSWERED = 20

internal suspend fun EbooksApi.openShared(
    book: Ebook,
    unsent: UnsentPlaces? = null,
): SharedReading =
    withContext(Dispatchers.IO) {
        if (book.sizeBytes > MAX_SOURCE) throw ReaderImportException.TooLarge()
        val state = settledPlace(book, unsent)
        val text =
            getEbookContent(book.id).use { body ->
                importText("book." + book.format.value, body.byteStream(), ::pdfText)
            }
        val position = ReaderPosition(state.chapter, state.item, state.offset, state.percent)
        val metadata = ReaderBook(-1, book.title, position, 0, state.marks, book.sizeBytes)
        val key = "shared:${System.identityHashCode(this@openShared)}:${book.id}"
        SharedReading(
            this@openShared,
            book.id,
            state,
            ReaderDocument(metadata.copy(lastOpened = if (state.revision > 0) 1 else 0), readerChapters(text), key),
            book,
            unsent,
        )
    }
