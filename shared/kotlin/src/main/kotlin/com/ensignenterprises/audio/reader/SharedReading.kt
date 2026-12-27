package com.ensignenterprises.audio.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookBookmark
import com.ensignenterprises.audio.api.models.EbookReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.net.HttpURLConnection.HTTP_CONFLICT

@Suppress("TooManyFunctions")
internal class SharedReading(
    val api: EbooksApi,
    val id: String,
    opened: EbookReading,
    val document: ReaderDocument,
    private val book: Ebook? = null,
    private val unsent: UnsentPlaces? = null,
) {
    private val sending = Mutex()
    private val kept = book?.let { unsent?.get(it) }

    /** What the server last confirmed. */
    private var current = kept?.base ?: opened
    private var pending = (kept?.place ?: opened).copy(revision = current.revision)

    /** What was kept to send since. The server may have taken any one, if its answer was lost. */
    private val sent = kept?.sent.orEmpty().toMutableList()
    private val gone = kept?.gone.orEmpty().toMutableSet()
    private val added = kept?.added.orEmpty().toMutableSet()
    val revision: Int get() = current.revision
    val place: EbookReading get() = pending
    var marks by mutableStateOf(pending.marks)
    var bookmarks by mutableStateOf(pending.bookmarks.orEmpty())
        private set

    init {
        val here = book?.let { unsent?.device?.get(it.bookmarksKey) }.orEmpty()
        if (here.isNotEmpty()) {
            bookmarks = mergeBookmarks(emptyList(), here, bookmarks).take(MAX_BOOKMARKS)
            if (pending.bookmarks != null) {
                // The server was updated since. It gets them with the next save, and any that don't fit wait here.
                edit { it.copy(bookmarks = bookmarks) }
                book?.let { unsent?.device?.change(it.bookmarksKey, emptyList(), bookmarks) }
            }
        }
    }

    /** Changes the bookmarks in [place], or on this device only while the server is too old for them. */
    fun bookmark(
        place: EbookReading,
        next: List<EbookBookmark>,
    ): EbookReading {
        val removed = bookmarks - next.toSet()
        bookmarks = next
        if (place.bookmarks != null) return place.copy(bookmarks = next)
        book?.let { unsent?.device?.change(it.bookmarksKey, next, removed) }
        return place
    }

    /** Changes the place and keeps it on the device at once, even while [send] waits for an answer. */
    fun edit(change: (EbookReading) -> EbookReading) {
        val next = change(pending).copy(revision = current.revision)
        if (next == pending) return
        val removed = pending.bookmarks.orEmpty() - next.bookmarks.orEmpty().toSet()
        val new = next.bookmarks.orEmpty() - pending.bookmarks.orEmpty().toSet()
        gone += removed
        gone -= new.toSet()
        added += new
        added -= removed.toSet()
        pending = next
        keep()
    }

    /** Sends what the server hasn't confirmed. A call during another one leaves it to that one. */
    suspend fun send(): EbookReading {
        if (!sending.tryLock()) return current
        try {
            do {
                val more = pending != current || sent.isNotEmpty()
                if (more) deliver()
            } while (more && isLatest())
        } finally {
            sending.unlock()
        }
        return current
    }

    suspend fun save(change: (EbookReading) -> EbookReading): EbookReading {
        edit(change)
        return send()
    }

    private suspend fun deliver() {
        val place = pending
        val prints = sent.toSet()
        val revision =
            try {
                store(place)
            } catch (error: HttpException) {
                val stored = if (error.code() == HTTP_CONFLICT) api.getEbookReading(id) else null
                if (stored == null || !KeptPlace(current, place, sent).isOwn(stored)) throw error
                // The conflict was with this device's own save, whose answer was lost.
                book?.let { unsent?.keepUntaken(it, stored, place, gone) }
                confirm(stored)
                if (place.samePlace(stored)) {
                    stored.revision
                } else {
                    store(place.copy(revision = stored.revision))
                }
            }
        confirm(place.copy(revision = revision))
        // The reader may have moved on in the meantime. Those places still have to go.
        sent.removeAll(prints)
        if (pending == current && sent.isEmpty()) {
            gone.clear()
            added.clear()
            book?.let { unsent?.forget(it, pending) }
        } else {
            keepAgain()
        }
    }

    private suspend fun store(place: EbookReading): Int {
        val saved = api.saveEbookReading(id, place)
        book?.let { unsent?.keepUntaken(it, saved, place, gone) }
        return saved.revision
    }

    private fun confirm(stored: EbookReading) {
        current = stored
        pending = pending.copy(revision = stored.revision)
        if (pending != current) keepAgain()
    }

    /** False once the book was opened again and went on from there. */
    private fun isLatest(): Boolean {
        val onDevice = book?.let { unsent?.get(it) } ?: return true
        return onDevice.place.samePlace(pending)
    }

    private fun keep() {
        remember()
        val kept = KeptPlace(current, pending, sent.toList(), gone.toList(), added.toList())
        book?.let { unsent?.keep(it, kept) }
    }

    /**
     * Brings this reader's own record up to date. Without one the place has
     * arrived, and a reopened book may have gone on, so none is written.
     */
    private fun keepAgain() {
        val own = book?.let { unsent?.get(it) }?.place?.samePlace(pending) == true
        if (own) keep() else remember()
    }

    private fun remember() {
        val print = pending.fingerprint
        if (print !in sent) sent += print
        // The first and the latest are the likeliest to have arrived.
        if (sent.size > MAX_SENT) sent.removeAt(MAX_SENT / 2)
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
