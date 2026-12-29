@file:Suppress("LongMethod", "LongParameterList", "TooGenericExceptionCaught", "MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookReading
import com.ensignenterprises.audio.connection.apiKey
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.platform.LocalPreferences
import com.ensignenterprises.audio.platform.OnFindKey
import com.ensignenterprises.audio.platform.ShelfPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.io.InputStream

@Composable
internal fun SharedShelf(
    api: EbooksApi,
    owner: Boolean,
    state: ReaderLibraryState,
    libraryKey: String?,
    books: SharedBooks? = null,
    onSearch: () -> Unit = {},
    close: () -> Unit,
) {
    val narration = LocalReader.current.narration
    val shelf = rememberSharedShelf(api, state, libraryKey, books)
    OnFindKey(onSearch)
    LaunchedEffect(shelf) { shelf.browse(0) }
    LaunchedEffect(shelf.books) { shelf.loadProgress() }
    LaunchedEffect(narration.openRequest) {
        if (narration.openRequest) shelf.reopenNarration()
    }

    val opened = shelf.selected
    val held = shelf.held
    BackHandler { if (opened == null) close() else shelf.dismiss() }
    if (opened != null && shelf.reading) {
        SharedBookPage(shelf, opened, shelf::dismiss)
    } else {
        Box(Modifier.behind(shelf.pull).quietWhile(held != null)) {
            SharedShelfBrowse(shelf, owner, onSearch, close)
        }
        if (held != null) ReaderBookPreview(held, opened?.document, shelf.pull, shelf::read, shelf::dismiss)
    }
}

@Composable
private fun rememberSharedShelf(
    api: EbooksApi,
    state: ReaderLibraryState,
    libraryKey: String?,
    books: SharedBooks?,
): SharedShelfState {
    val narration = LocalReader.current.narration
    val preferences = LocalPreferences.current
    return remember(apiKey(api), state, libraryKey) {
        SharedShelfState(api, state, narration, libraryKey?.let { preferences("shelf-$it") }, books)
    }
}

/** A shared book that a search of all books found. */
@Composable
internal fun SharedFound(
    book: Ebook,
    sought: Sought,
    state: ReaderLibraryState,
    libraryKey: String?,
    books: SharedBooks,
    close: () -> Unit,
) {
    val shelf = rememberSharedShelf(books.api, state, libraryKey, books)
    LaunchedEffect(shelf) {
        shelf.open(book, aloud = false)
        if (shelf.selected == null) close()
    }
    val opened = shelf.selected
    if (opened != null) {
        SharedBookPage(shelf, opened, close, sought)
    } else {
        BackHandler(onBack = close)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
private fun SharedBookPage(
    shelf: SharedShelfState,
    opened: SharedReading,
    close: () -> Unit,
    sought: Sought? = null,
) {
    val scope = rememberCoroutineScope()
    ReaderPage(
        opened.document,
        shelf.library.settings,
        { scope.launch { shelf.library.changeSettings(it) } },
        onPosition = { position ->
            shelf.save(opened) {
                it.copy(
                    chapter = position.chapter,
                    item = position.item,
                    offset = position.offset,
                    percent = position.percent,
                )
            }
        },
        onMarks = { marks ->
            shelf.save(opened) { it.copy(marks = marks) }
        },
        onBookmarks = { bookmarks -> shelf.save(opened) { opened.bookmark(it, bookmarks) } },
        onClose = close,
        shared = opened,
        listenOnOpen = shelf.listen,
        sought = sought,
    )
}

@Composable
private fun SharedShelfBrowse(
    shelf: SharedShelfState,
    owner: Boolean,
    onSearch: () -> Unit,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val upload =
        LocalReader.current.rememberImport(
            onImport = { action -> scope.launch { shelf.upload(action) } },
            consume = shelf::uploadFile,
            onUnavailable = { shelf.library.error = "File picker unavailable" },
        )
    Column(Modifier.fillMaxSize().bookcase(LocalShelfPictures.current)) {
        BookcaseCrown("Shared books", close) {
            SearchAllButton(onSearch)
            IconButton(enabled = !shelf.busy, onClick = { scope.launch { shelf.refresh() } }) {
                Icon(ReaderIcons.Refresh, "Refresh", tint = Gilt)
            }
            if (owner) {
                IconButton(enabled = !shelf.busy, onClick = upload) {
                    Icon(ReaderIcons.Upload, "Upload a book for everyone", tint = Gilt)
                }
            }
        }
        if (shelf.busy) LinearProgressIndicator()
        if (!shelf.busy && shelf.books.isEmpty()) Text("No books shared yet", Modifier.padding(16.dp))
        val books = remember(shelf.books, shelf.progress, shelf.lastRead) { shelf.metadata() }
        Bookshelves(
            books,
            shelf.pull,
            onOpen = { id -> shelf.take(books.first { it.id == id }, scope) },
            onListen = { id -> scope.launch { shelf.open(id, listen = true) } },
            footer =
                shelf.next?.let { offset ->
                    {
                        val load = {
                            scope.launch { shelf.browse(offset) }
                            Unit
                        }
                        TextButton(enabled = !shelf.busy, onClick = load) { Text("Load more") }
                    }
                },
        )
    }
}

@Suppress("TooManyFunctions")
private class SharedShelfState(
    private val api: EbooksApi,
    val library: ReaderLibraryState,
    private val narration: ReaderNarration,
    private val preferences: ShelfPreferences?,
    private val kept: SharedBooks?,
) {
    private val unsent = preferences?.let(::UnsentPlaces)
    var books by mutableStateOf(emptyList<Ebook>())
        private set
    var progress by mutableStateOf(emptyMap<String, EbookReading>())
        private set
    var next by mutableStateOf<Int?>(0)
        private set
    var selected by mutableStateOf<SharedReading?>(null)
        private set

    /** The book taken off the shelf. Its text may still be loading. */
    var held by mutableStateOf<ReaderBook?>(null)
        private set
    val pull = BookPull()
    var lastRead by mutableStateOf(preferences?.getString("lastSharedBook", null))
        private set
    var listen by mutableStateOf(false)
        private set
    var reading by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set

    suspend fun browse(offset: Int) =
        attempt("Couldn’t load shared books") {
            val page = api.listEbooks(offset)
            books = if (offset == 0) page.items else books + page.items
            next = page.nextOffset
        }

    private var opening: Job? = null

    /** Takes a book off the shelf while its text loads. Putting it back stops the loading. */
    fun take(
        book: ReaderBook,
        scope: CoroutineScope,
    ) {
        if (held != null) return
        if (busy) {
            pull.release()
            return
        }
        held = book
        opening =
            scope.launch {
                open(book.id)
                if (selected == null) dismiss()
            }
    }

    suspend fun open(
        id: Long,
        listen: Boolean = false,
    ) = attempt("Couldn’t open this book") {
        load(books[id.toInt()])
        if (listen) read(true)
    }

    /** Opens the pages at once, without the book on the shelf. */
    suspend fun open(
        book: Ebook,
        aloud: Boolean,
    ) = attempt("Couldn’t open this book") {
        load(book)
        read(aloud)
    }

    private suspend fun load(book: Ebook) {
        val attached = narration.sharedReading?.takeIf { it.api === api && it.id == book.id }
        selected = attached ?: api.openShared(book, unsent, kept)
    }

    fun read(aloud: Boolean) {
        val id = selected?.id ?: return
        lastRead = id
        preferences?.update("lastSharedBook" to id)
        listen = aloud
        reading = true
    }

    fun reopenNarration() {
        val attached = narration.sharedReading?.takeIf { it.api === api } ?: return
        selected = attached
        reading = true
        narration.bookOpened()
    }

    fun dismiss() {
        opening?.cancel()
        opening = null
        selected = null
        held = null
        pull.release()
        reading = false
        listen = false
    }

    fun save(
        opened: SharedReading,
        change: (EbookReading) -> EbookReading,
    ) {
        opened.edit(change)
        progress = progress + (opened.id to opened.place)
        narration.deliver {
            library.attempt("Your place is kept on this device until the server answers.") { send(opened) }
        }
    }

    private suspend fun send(opened: SharedReading) {
        try {
            opened.send()
            progress = progress + (opened.id to opened.place)
        } catch (failure: HttpException) {
            if (failure.code() == 409 && narration.sharedReading === opened) {
                narration.stop(rememberSpot = false)
            }
            throw failure
        }
    }

    suspend fun upload(action: suspend () -> Unit) {
        attempt("Couldn’t upload this book", action)
        browse(0)
    }

    suspend fun uploadFile(
        name: String,
        input: InputStream,
    ) {
        withContext(Dispatchers.IO) {
            val data = input.boundedBytes(MAX_SOURCE)
            api.uploadEbook(name, data.toRequestBody("application/octet-stream".toMediaType()))
        }
    }

    suspend fun refresh() {
        browse(0)
        loadProgress(again = true)
    }

    suspend fun loadProgress(again: Boolean = false) {
        var missed = false
        books.filter { again || it.id !in progress }.chunked(4).forEach { group ->
            val batch =
                coroutineScope {
                    group
                        .map { book ->
                            async {
                                try {
                                    book.id to api.settledPlace(book, unsent)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    missed = true
                                    unsent?.get(book)?.let { book.id to it.place }
                                }
                            }
                        }.awaitAll()
                        .filterNotNull()
                }
            // A slow shelf request must not overwrite the progress just saved by the open book.
            val newer = batch.filter { (id, place) -> place.revision >= (progress[id]?.revision ?: 0) }
            progress = progress + newer
        }
        // Without this a book that didn't load looks as if it was never opened.
        if (missed) library.error = "Couldn’t load your place in some books. Tap Refresh."
    }

    fun metadata(): List<ReaderBook> =
        books.mapIndexed { index, book ->
            val spot = progress[book.id]
            ReaderBook(
                index.toLong(),
                book.title,
                ReaderPosition(spot?.chapter ?: 0, spot?.item ?: 0, spot?.offset ?: 0, spot?.percent ?: 0),
                when {
                    book.id == lastRead -> 2
                    spot != null && (spot.revision > 0 || spot.chapter > 0 || spot.item > 0) -> 1
                    else -> 0
                },
                sizeBytes = book.sizeBytes,
            )
        }

    private suspend fun attempt(
        failure: String,
        action: suspend () -> Unit,
    ) {
        if (busy) return
        busy = true
        try {
            library.attempt(failure, action)
        } finally {
            busy = false
        }
    }
}

private suspend fun ReaderLibraryState.attempt(
    failure: String,
    action: suspend () -> Unit,
) {
    try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (exception: HttpException) {
        error = if (exception.code() == 409) CONFLICT else failure
    } catch (_: ReaderImportException.TooLarge) {
        error = "Limit: 32 MiB source and 8 MiB of readable text."
    } catch (_: Exception) {
        error = failure
    }
}

private const val CONFLICT = "Another device changed this book. Reopen it to go on from the furthest place."
