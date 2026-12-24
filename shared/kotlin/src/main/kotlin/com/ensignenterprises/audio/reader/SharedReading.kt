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
import java.net.HttpURLConnection.HTTP_CONFLICT

internal class SharedReading(
    val api: EbooksApi,
    val id: String,
    opened: EbookReading,
    val document: ReaderDocument,
    private val book: Ebook? = null,
    private val unsent: UnsentPlaces? = null,
) {
    private val lock = Mutex()
    private val kept = book?.let { unsent?.get(it) }

    /** What the server last confirmed. */
    private var current = kept?.base ?: opened
    private var pending = (kept?.place ?: opened).copy(revision = current.revision)

    /** What was sent since. The server may have taken any one, if its answer was lost. */
    private val sent = kept?.sent.orEmpty().toMutableList()
    val revision: Int get() = current.revision
    var marks by mutableStateOf(pending.marks)

    suspend fun save(change: (EbookReading) -> EbookReading): EbookReading =
        lock.withLock {
            pending = change(pending)
            if (pending != current) {
                keep()
                current = send()
                sent.clear()
                book?.let { unsent?.forget(it, pending) }
                pending = current
            }
            current
        }

    private suspend fun send(): EbookReading =
        try {
            api.saveEbookReading(id, pending)
        } catch (error: HttpException) {
            val stored = if (error.code() == HTTP_CONFLICT) api.getEbookReading(id) else null
            if (stored == null || !KeptPlace(current, pending, sent).isOwn(stored)) throw error
            // The conflict was with this device's own save, whose answer was lost.
            current = stored
            pending = pending.copy(revision = stored.revision)
            keep()
            if (pending == stored) stored else api.saveEbookReading(id, pending)
        }

    /** Before sending, so that closing the app in between loses nothing. */
    private fun keep() {
        val print = pending.fingerprint
        if (print !in sent) sent += print
        // The first and the latest are the likeliest to have arrived.
        if (sent.size > MAX_SENT) sent.removeAt(MAX_SENT / 2)
        book?.let { unsent?.keep(it, KeptPlace(current, pending, sent.toList())) }
    }
}

private const val MAX_SENT = 200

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
