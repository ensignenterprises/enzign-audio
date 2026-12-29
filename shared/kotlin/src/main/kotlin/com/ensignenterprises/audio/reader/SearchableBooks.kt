package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.models.Ebook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** A book on this device, or one that a server shares. */
internal data class ShelfBook(
    val title: String,
    val sizeBytes: Long,
    val local: Long? = null,
    val shared: Ebook? = null,
) {
    val key: String get() = shared?.id ?: "book-$local"
}

/**
 * The books on this device and a server's shared ones, each with its words in a
 * file, so that a search reads a few megabytes instead of every book again.
 */
internal class SearchableBooks(
    private val storage: ReaderStorage,
    private val folder: File,
    private val server: SharedBooks?,
) {
    private val opening = Mutex()

    suspend fun onDevice(): List<ShelfBook> {
        val books = storage.books().map { ShelfBook(it.title, it.sizeBytes, local = it.id) }
        withContext(Dispatchers.IO) { folder.keepOnly(books.map(::index)) }
        return books
    }

    suspend fun shared(): List<ShelfBook> {
        val books = server?.all().orEmpty()
        return books.map { ShelfBook(it.title, it.sizeBytes, shared = it) }
    }

    private fun index(book: ShelfBook): File =
        if (book.shared != null) checkNotNull(server).index(book.shared) else File(folder, "${book.key}.words")

    /** Null when the book hasn't been read yet, and 0 when there is no text in it. */
    fun wordCount(book: ShelfBook): Int? = ReaderSearch.wordCount(index(book))

    fun waitsForWifi(book: ShelfBook): Boolean =
        book.shared != null && checkNotNull(server).let { !it.has(book.shared) && it.waitsForWifi() }

    /** Reads a book for the first time, and returns how many words it has. */
    suspend fun read(book: ShelfBook): Int {
        val search =
            try {
                document(book)?.let { withContext(Dispatchers.Default) { readerSearch(it.chapters, it.words) } }
            } catch (_: ReaderImportException) {
                // Such as a scan. It is remembered as a book without words, so it isn't downloaded each time.
                null
            } ?: readerSearch(emptyList(), ReaderWordIndex(emptyList()))
        return withContext(Dispatchers.IO) {
            search.write(index(book))
            wordCount(book) ?: 0
        }
    }

    suspend fun find(
        book: ShelfBook,
        query: String,
    ): BookFind =
        withContext(Dispatchers.Default) {
            val finds = ReaderSearch.read(index(book))?.find(query) ?: ReaderFinds(query, emptyList())
            BookFind(book, titleHas(book.title, query), finds)
        }

    /** The first few passages of a book. One book at a time, because a long one takes a lot of memory. */
    suspend fun passages(find: BookFind): List<ReaderPassage> =
        opening.withLock {
            val document = document(find.book) ?: return emptyList()
            withContext(Dispatchers.Default) { find.hits.take(PASSAGES).map(document::passage) }
        }

    private suspend fun document(book: ShelfBook): ReaderDocument? {
        if (book.local != null) return storage.document(book.local)
        val text = checkNotNull(server).read(checkNotNull(book.shared))
        return withContext(Dispatchers.Default) {
            ReaderDocument(ReaderBook(-1, book.title, ReaderPosition(), 0), readerChapters(text), book.key)
        }
    }

    private companion object {
        const val PASSAGES = 3
    }
}

/** Whether a title has these words, where the last one may be half typed. */
internal fun titleHas(
    title: String,
    query: String,
): Boolean {
    val (words, terms) = listOf(title, query).map { text -> readerWords(text).map { searchWord(text.substring(it)) } }
    return terms.isNotEmpty() &&
        words.windowed(terms.size).any {
            it.dropLast(1) == terms.dropLast(1) && it.last().startsWith(terms.last())
        }
}
