package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.connection.apiKey
import com.ensignenterprises.audio.platform.BackHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
internal fun ReaderLibrary(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    api: EbooksApi? = null,
    owner: Boolean = false,
    libraryKey: String? = null,
    sharedBooks: SharedBooks? = null,
) {
    val platform = LocalReader.current
    val scope = rememberCoroutineScope()
    val narration = platform.narration
    val state = remember(platform) { ReaderLibraryState(platform.storage) }
    val snackbar = remember { SnackbarHostState() }
    val shelfState = rememberSaveableStateHolder()
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var isReading by rememberSaveable { mutableStateOf(false) }
    var listen by remember { mutableStateOf(false) }
    var shared by rememberSaveable { mutableStateOf(false) }
    val searchable = remember(platform, sharedBooks) { SearchableBooks(platform.storage, platform.cache, sharedBooks) }
    val search =
        rememberSaveable(searchable, saver = LibrarySearching.saver(searchable)) { LibrarySearching(searchable) }
    var found by rememberSaveable(libraryKey, stateSaver = foundSaver) { mutableStateOf(null) }
    val pull = rememberSaveable(saver = BookPull.saver) { BookPull() }
    val importBook =
        platform.rememberImport(
            consume = platform.storage::import,
            onImport = { source -> scope.launch { state.changeLibrary("Couldn’t import this file") { source() } } },
            onUnavailable = { state.error = "The system file picker is unavailable." },
        )

    LaunchedEffect(state) { state.load() }
    LaunchedEffect(narration.openRequest, apiKey(api)) {
        if (narration.openRequest) {
            search.close()
            found = null
            val attached = narration.sharedReading
            if (attached != null && attached.api === api) {
                shared = true
            } else if (attached == null) {
                selectedId = narration.document?.book?.id
                isReading = true
                shared = false
                narration.bookOpened()
            }
        }
    }
    LaunchedEffect(state.error) {
        state.error?.let {
            snackbar.showSnackbar(it)
            state.error = null
        }
    }

    val close = {
        pull.release()
        listen = false
        selectedId = null
        isReading = false
        found = null
    }
    Surface(modifier.fillMaxSize(), color = ReaderColors.Background, contentColor = ReaderColors.Ivory) {
        WithShelfPictures {
            Box {
                val selected = selectedId
                val foundShared = found?.first?.shared
                if (foundShared != null && sharedBooks != null) {
                    SharedFound(foundShared, found!!.second, state, libraryKey, sharedBooks) { found = null }
                } else if (shared && api != null && found == null) {
                    SharedShelf(api, owner, state, libraryKey, sharedBooks, { search.open = true }) { shared = false }
                } else {
                    if (selected == null || !isReading) {
                        shelfState.SaveableStateProvider("shelf") {
                            Box(Modifier.behind(pull).quietWhile(selected != null)) {
                                ReaderShelf(
                                    books = state.books,
                                    busy = state.busy,
                                    pull = pull,
                                    onOpen = { if (selectedId == null) selectedId = it },
                                    onListen = {
                                        selectedId = it
                                        listen = true
                                        isReading = true
                                    },
                                    onShared = if (api != null) ({ shared = true }) else null,
                                    onImport = importBook,
                                    onRetry = { scope.launch { state.load() } },
                                    onBack = onBack,
                                    onSearch = { search.open = true },
                                )
                            }
                        }
                    }
                    if (selected != null) {
                        key(selected) {
                            ReaderSelection(
                                state = state,
                                id = selected,
                                pull = pull,
                                reading = isReading,
                                listen = listen,
                                onRead = {
                                    listen = it
                                    isReading = true
                                },
                                onClose = close,
                                sought = found?.second,
                            )
                        }
                    }
                }
                // Closing a found book leads back to what was found.
                if (search.open && selected == null && found == null) {
                    LibrarySearchSheet(search) { book, sought ->
                        found = book to sought
                        if (book.local != null) {
                            selectedId = book.local
                            isReading = true
                        }
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun ReaderSelection(
    state: ReaderLibraryState,
    id: Long,
    pull: BookPull,
    reading: Boolean,
    listen: Boolean,
    onRead: (Boolean) -> Unit,
    onClose: () -> Unit,
    sought: Sought? = null,
) {
    val scope = rememberCoroutineScope()
    val platformNarration = LocalReader.current.narration
    val document by produceState<ReaderDocument?>(null, id) {
        value = state.loadBook(id)
        if (value == null) onClose()
    }
    val openBook = document
    when {
        openBook == null && reading -> {
            BackHandler(onBack = onClose)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        openBook != null && reading -> {
            val opened = remember { System.currentTimeMillis() }
            ReaderPage(
                document = openBook,
                listenOnOpen = listen,
                onMarks = { marks ->
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        withContext(NonCancellable) {
                            state.changeLibrary("Couldn’t save highlights") { saveMarks(id, marks) }
                        }
                    }
                },
                settings = state.settings,
                onSettings = { settings ->
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        withContext(NonCancellable) { state.changeSettings(settings) }
                    }
                },
                onPosition = { position -> state.savePosition(openBook.book.id, position, opened) },
                onClose = onClose,
                sought = sought,
            )
        }
        else -> {
            val book = openBook?.book ?: state.books?.firstOrNull { it.id == id } ?: return
            ReaderBookPreview(
                book = book,
                document = openBook,
                pull = pull,
                onRead = onRead,
                onClose = onClose,
                onRemove = {
                    scope.launch {
                        if (state.changeLibrary("Couldn’t remove this book") { remove(id) }) {
                            val narration = platformNarration
                            if (openBook != null && narration.document?.key == openBook.key) narration.stop()
                            onClose()
                        }
                    }
                },
            )
        }
    }
}
