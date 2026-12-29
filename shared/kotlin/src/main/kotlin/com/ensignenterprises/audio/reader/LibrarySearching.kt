package com.ensignenterprises.audio.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.IOException

private const val TYPING_PAUSE = 300L

/** What a search found in one book. */
internal class BookFind(
    val book: ShelfBook,
    /** The title has what was typed. */
    val titled: Boolean,
    private val finds: ReaderFinds,
) {
    val exact get() = titled || finds.exact && finds.finds.isNotEmpty()
    val likeness get() = finds.likeness

    /** Passages that are only alike say nothing about a book that was found by its title. */
    val hits get() = if (titled && !finds.exact) emptyList() else finds.finds

    /** The first of the [hits] with their text, once the list got to them. */
    var passages by mutableStateOf<List<ReaderPassage>?>(null)
}

/** What a search found in every book it has been through. */
internal class LibraryFinds(
    val query: String,
    val searched: List<BookFind>,
) {
    /** Without exact matches [shown] has the books with passages that come close, the closest first. */
    val exact = searched.any(BookFind::exact)
    val shown =
        if (exact) {
            searched.filter(BookFind::exact).sortedByDescending(BookFind::titled)
        } else {
            searched.filter { it.hits.isNotEmpty() }.sortedByDescending(BookFind::likeness)
        }
}

/** What to show of a book that was opened from a search of all of them. */
internal data class Sought(
    /** Null when only the title was found, which opens the book where the reader left it. */
    val query: String?,
    /** Null for the whole list of finds. */
    val find: ReaderFind?,
)

/** The search of all books. It outlives the sheet, so another book is one tap away. */
internal class LibrarySearching(
    private val books: SearchableBooks,
    query: String = "",
    open: Boolean = false,
) {
    var open by mutableStateOf(open)
    var query by mutableStateOf(query)
    var finds by mutableStateOf<LibraryFinds?>(null)
        private set
    val list = LazyListState()

    /** Books that were read, in the order of the shelves. */
    private val ready = MutableStateFlow(emptyList<ShelfBook>())
    private var searching by mutableStateOf(false)

    /** Books being read for the first time: how many are done, and of how many. */
    var progress by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    private var listing by mutableStateOf(false)

    /** Books without any text, such as scans. */
    var unreadable by mutableStateOf(0)
        private set

    /** Shared books that would use mobile data. */
    var waiting by mutableStateOf(emptyList<ShelfBook>())
        private set

    /** Whether shared books are missing because the server didn't answer. */
    var unreachable by mutableStateOf(false)
        private set

    /** Raised to read the books again, after mobile data was allowed or the server was away. */
    var round by mutableStateOf(0)
        private set
    private var mobileData = false

    val busy get() = searching || listing || progress != null

    /** Whether [finds] belong to what is typed now. Older ones stay in sight, but don't open. */
    val current get() = finds?.query == query

    fun close() {
        open = false
        finds = null
    }

    fun tryAgain() {
        round++
    }

    fun useMobileData() {
        mobileData = true
        round++
    }

    /** Lists all books and reads those that are new. */
    suspend fun prepare() {
        listing = true
        waiting = emptyList()
        unreachable = false
        try {
            val all = reached { books.onDevice() }.orEmpty().toMutableList()
            sort(all)
            val shared = reached { books.shared() }
            unreachable = shared == null
            all += shared.orEmpty()
            val missing = sort(all)
            listing = false
            read(missing, all)
        } finally {
            listing = false
            progress = null
        }
    }

    /** Offers the books that were read to the search, and returns the others. */
    private suspend fun sort(all: List<ShelfBook>): List<ShelfBook> {
        val counts = withContext(Dispatchers.IO) { all.associateWith(books::wordCount) }
        ready.value = all.filter { (counts[it] ?: 0) > 0 }
        unreadable = counts.values.count { it == 0 }
        return all.filter { counts[it] == null }
    }

    private suspend fun read(
        missing: List<ShelfBook>,
        all: List<ShelfBook>,
    ) {
        val (later, now) = missing.partition { !mobileData && books.waitsForWifi(it) }
        waiting = later
        for ((index, book) in now.withIndex()) {
            progress = index to now.size
            var offline = false
            val words = reached({ offline = book.shared != null }) { books.read(book) }
            // The next one would only wait for the server as long as this one did.
            if (offline) {
                unreachable = true
                return
            }
            if (words == 0) unreadable++
            if (words != null && words > 0) {
                val known = ready.value.toSet() + book
                ready.value = all.filter { it in known }
            }
        }
    }

    /** Null when it failed, which leaves the other books to search. */
    private suspend fun <T> reached(
        offline: () -> Unit = {},
        action: suspend () -> T,
    ): T? =
        try {
            action()
        } catch (_: HttpException) {
            null
        } catch (_: JsonDataException) {
            null
        } catch (_: IOException) {
            offline()
            null
        }

    /** Goes on for as long as books are being read. */
    suspend fun search() {
        val wanted = query
        if (wanted.isBlank()) {
            finds = null
            return
        }
        val before = finds?.takeIf { it.query == wanted }
        if (before == null) delay(TYPING_PAUSE)
        val found =
            before
                ?.searched
                .orEmpty()
                .associateBy { it.book.key }
                .toMutableMap()
        if (before == null) list.requestScrollToItem(0)
        try {
            ready.collect { books ->
                searching = true
                for (book in books) {
                    if (book.key in found) continue
                    val find = this.books.find(book, wanted)
                    found[book.key] = find
                    if (find.exact) finds = LibraryFinds(wanted, books.mapNotNull { found[it.key] })
                }
                finds = LibraryFinds(wanted, books.mapNotNull { found[it.key] })
                searching = false
            }
        } finally {
            searching = false
        }
    }

    suspend fun load(find: BookFind) {
        if (find.passages == null) find.passages = reached { books.passages(find) }.orEmpty()
    }

    companion object {
        fun saver(books: SearchableBooks) =
            listSaver<LibrarySearching, Any>(
                save = { listOf(it.query, it.open) },
                restore = { LibrarySearching(books, it[0] as String, it[1] as Boolean) },
            )
    }
}
