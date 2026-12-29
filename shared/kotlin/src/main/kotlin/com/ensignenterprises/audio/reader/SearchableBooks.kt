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

internal data class ListedBook(
    val book: ShelfBook,
    /** Whether its text can be searched, and not only its title. */
    val read: Boolean,
)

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

    /** Null when the book has to be read first, and 0 when there is no text in it. */
    fun wordCount(book: ShelfBook): Int? {
        val count = ReaderSearch.wordCount(index(book))
        // The system may have deleted the text alone, and showing a passage needs it.
        val textIsGone = count != 0 && book.shared != null && !checkNotNull(server).has(book.shared)
        return count.takeUnless { textIsGone }
    }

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
            val file = index(book)
            val bytes = search.bytes()
            if (book.shared != null) checkNotNull(server).keep(file, bytes) else file.replaceWith(bytes)
            search.wordCount
        }
    }

    /** Finds only the title of a book that wasn't read. */
    suspend fun find(
        listed: ListedBook,
        query: String,
    ): BookFind =
        withContext(Dispatchers.Default) {
            val search = if (listed.read) ReaderSearch.read(index(listed.book)) else null
            BookFind(listed, titleHas(listed.book.title, query), search?.find(query) ?: ReaderFinds(query, emptyList()))
        }

    /** The first few passages of a book. One book at a time, because a long one takes a lot of memory. */
    suspend fun passages(find: BookFind): List<ReaderPassage> =
        opening.withLock {
            if (find.hits.isEmpty() || waitsForWifi(find.book)) return emptyList()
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
