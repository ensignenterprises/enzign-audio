@file:Suppress("LongMethod", "TooGenericExceptionCaught", "MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.models.Ebook
import com.ensignenterprises.audio.api.models.EbookReading
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.playback.PlaybackEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
    player: PlaybackEngine?,
    close: () -> Unit,
) {
    val narration = LocalReader.current.narration
    val shelf = remember(api, state) { SharedShelfState(api, state, narration) }
    LaunchedEffect(shelf) { shelf.browse(0) }
    LaunchedEffect(shelf.books) { shelf.loadProgress() }
    LaunchedEffect(narration.openRequest) {
        if (narration.openRequest) shelf.reopenNarration()
    }

    val opened = shelf.selected
    BackHandler { if (opened == null) close() else shelf.dismiss() }
    when {
        opened == null -> SharedShelfBrowse(shelf, owner, close)
        shelf.reading -> SharedBookPage(shelf, opened, player)
        else -> ReaderBookPreview(opened.document, { shelf.reading = true }, shelf::dismiss)
    }
}

@Composable
private fun SharedBookPage(
    shelf: SharedShelfState,
    opened: SharedReading,
    player: PlaybackEngine?,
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
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) { shelf.save(opened) { it.copy(marks = marks) } }
            }
        },
        player = player,
        onClose = shelf::dismiss,
        shared = opened,
    )
}

@Composable
private fun SharedShelfBrowse(
    shelf: SharedShelfState,
    owner: Boolean,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        ReaderToolbar("Shared books", close) {
            TextButton(enabled = !shelf.busy, onClick = { scope.launch { shelf.browse(0) } }) { Text("Refresh") }
        }
        if (owner) {
            val upload =
                LocalReader.current.rememberImport(
                    onImport = { action -> scope.launch { shelf.upload(action) } },
                    consume = shelf::uploadFile,
                    onUnavailable = { shelf.library.error = "File picker unavailable" },
                )
            TextButton(enabled = !shelf.busy, onClick = upload) { Text("Upload a book for everyone") }
        }
        if (shelf.busy) LinearProgressIndicator()
        if (!shelf.busy && shelf.books.isEmpty()) Text("No books shared yet", Modifier.padding(16.dp))
        val books = remember(shelf.books, shelf.progress) { shelf.metadata() }
        Bookshelves(
            books,
            onOpen = { id -> scope.launch { shelf.open(id) } },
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

private class SharedShelfState(
    private val api: EbooksApi,
    val library: ReaderLibraryState,
    private val narration: ReaderNarration,
) {
    var books by mutableStateOf(emptyList<Ebook>())
        private set
    var progress by mutableStateOf(emptyMap<String, EbookReading>())
        private set
    var next by mutableStateOf<Int?>(0)
        private set
    var selected by mutableStateOf<SharedReading?>(null)
        private set
    var reading by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set

    suspend fun browse(offset: Int) =
        attempt("Couldn’t load shared books") {
            val page = api.listEbooks(offset)
            books = if (offset == 0) page.items else books + page.items
            next = page.nextOffset
        }

    suspend fun open(id: Long) =
        attempt("Couldn’t open this book") {
            val book = books[id.toInt()]
            selected = narration.sharedReading?.takeIf { it.api === api && it.id == book.id } ?: api.openShared(book)
        }

    fun reopenNarration() {
        val attached = narration.sharedReading?.takeIf { it.api === api } ?: return
        selected = attached
        reading = true
        narration.bookOpened()
    }

    fun dismiss() {
        selected = null
        reading = false
    }

    suspend fun save(
        opened: SharedReading,
        change: (EbookReading) -> EbookReading,
    ) {
        library.attempt("Couldn’t save to the server") {
            try {
                progress = progress + (opened.id to opened.save(change))
            } catch (failure: HttpException) {
                if (failure.code() == 409 && narration.sharedReading === opened) {
                    narration.stop(rememberSpot = false)
                }
                throw failure
            }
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

    suspend fun loadProgress() {
        books.filterNot { it.id in progress }.chunked(4).forEach { group ->
            val batch =
                coroutineScope {
                    group
                        .map { book ->
                            async {
                                try {
                                    book.id to api.getEbookReading(book.id)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    null
                                }
                            }
                        }.awaitAll()
                        .filterNotNull()
                }
            // A slow shelf request must not overwrite the progress just saved by the open book.
            progress = batch.toMap() + progress
        }
    }

    fun metadata(): List<ReaderBook> =
        books.mapIndexed { index, book ->
            val spot = progress[book.id]
            ReaderBook(
                index.toLong(),
                book.title,
                ReaderPosition(spot?.chapter ?: 0, spot?.item ?: 0, spot?.offset ?: 0, spot?.percent ?: 0),
                if ((spot?.revision ?: 0) > 0) 1 else 0,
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
        error = if (exception.code() == 409) "Conflict. Reopen to check the server copy." else failure
    } catch (_: ReaderImportException.TooLarge) {
        error = "Limit: 32 MiB source and 8 MiB of readable text."
    } catch (_: Exception) {
        error = failure
    }
}
