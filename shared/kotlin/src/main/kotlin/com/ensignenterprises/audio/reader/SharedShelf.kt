@file:Suppress("LongMethod", "TooGenericExceptionCaught", "MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException

@Composable
internal fun SharedShelf(
    api: EbooksApi,
    owner: Boolean,
    state: ReaderLibraryState,
    player: PlaybackEngine?,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val identity = System.identityHashCode(api)
    var books by remember(identity) { mutableStateOf(emptyList<Ebook>()) }
    var next by remember(identity) { mutableStateOf<Int?>(0) }
    var reading by remember(identity) { mutableStateOf<SharedReading?>(null) }
    var busy by remember { mutableStateOf(false) }

    suspend fun browse(offset: Int) {
        busy = true
        try {
            state.attempt("Couldn’t load shared books") {
                val page = api.listEbooks(offset)
                books = if (offset == 0) page.items else books + page.items
                next = page.nextOffset
            }
        } finally {
            busy = false
        }
    }
    LaunchedEffect(identity) { browse(0) }
    val selected = reading
    BackHandler { if (selected != null) reading = null else close() }
    if (selected != null) {
        fun save(change: (EbookReading) -> EbookReading) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) {
                    state.attempt("Couldn’t save to the server") { selected.save(change) }
                }
            }
        }
        ReaderPage(
            selected.document,
            state.settings,
            { scope.launch { state.changeSettings(it) } },
            onPosition = { p -> save { it.copy(chapter = p.chapter, item = p.item, offset = 0, percent = p.percent) } },
            onMarks = { marks -> save { it.copy(marks = marks) } },
            player = player,
            onClose = { reading = null },
        )
        return
    }
    Column(Modifier.fillMaxSize()) {
        ReaderToolbar("Shared books", close) {
            TextButton(enabled = !busy, onClick = { scope.launch { browse(0) } }) { Text("Refresh") }
        }
        if (owner) {
            val upload =
                LocalReader.current.rememberImport(
                    onImport = { action ->
                        scope.launch {
                            busy = true
                            try {
                                state.attempt("Couldn’t upload this book") {
                                    action()
                                    browse(0)
                                }
                            } finally {
                                busy = false
                            }
                        }
                    },
                    consume = { name, input ->
                        withContext(Dispatchers.IO) {
                            val data = input.boundedBytes(MAX_SOURCE)
                            api.uploadEbook(name, data.toRequestBody("application/octet-stream".toMediaType()))
                        }
                    },
                    onUnavailable = { state.error = "File picker unavailable" },
                )
            TextButton(enabled = !busy, onClick = upload) { Text("Upload a book for everyone") }
        }
        if (busy) CircularProgressIndicator()
        if (!busy && books.isEmpty()) Text("No books shared yet", Modifier.padding(16.dp))
        LazyColumn {
            items(books) { book ->
                ListItem(
                    modifier =
                        Modifier.clickable(enabled = !busy) {
                            scope.launch {
                                busy = true
                                try {
                                    state.attempt("Couldn’t open this book") { reading = api.openShared(book) }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    supportingContent = { Text(book.format.value.uppercase()) },
                ) { Text(book.title) }
            }
            next?.let { offset ->
                item {
                    TextButton(enabled = !busy, onClick = { scope.launch { browse(offset) } }) { Text("Load more") }
                }
            }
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
        error = if (exception.code() == 409) "Conflict. Refresh and check the server copy." else failure
    } catch (_: ReaderImportException.TooLarge) {
        error = "Limit: 32 MiB source and 1 MiB of readable text."
    } catch (_: Exception) {
        error = failure
    }
}
