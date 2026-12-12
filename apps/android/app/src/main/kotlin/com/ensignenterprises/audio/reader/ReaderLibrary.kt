package com.ensignenterprises.audio.reader

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.database.SQLException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun ReaderLibrary(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val state = remember(context) { ReaderLibraryState(ReaderStore(context)) }
    val snackbar = remember { SnackbarHostState() }
    val shelfState = rememberSaveableStateHolder()
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var isReading by rememberSaveable { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(LocalTextPicker()) { uri ->
            if (uri != null) scope.launch { state.changeLibrary("Couldn’t import this file") { import(uri) } }
        }

    LaunchedEffect(state) { state.load() }
    LaunchedEffect(state.error) {
        state.error?.let {
            snackbar.showSnackbar(it)
            state.error = null
        }
    }

    val close = {
        selectedId = null
        isReading = false
    }
    Surface(modifier.fillMaxSize(), color = ReaderColors.Background, contentColor = ReaderColors.Ivory) {
        Box {
            val selected = selectedId
            if (selected == null) {
                shelfState.SaveableStateProvider("shelf") {
                    ReaderShelf(
                        books = state.books,
                        busy = state.busy,
                        onOpen = { selectedId = it },
                        onImport = {
                            try {
                                picker.launch(arrayOf("text/plain"))
                            } catch (_: ActivityNotFoundException) {
                                state.error = "The system file picker is unavailable."
                            }
                        },
                        onRetry = { scope.launch { state.load() } },
                    )
                }
            } else {
                key(selected) {
                    ReaderSelection(
                        state = state,
                        id = selected,
                        reading = isReading,
                        onRead = { isReading = true },
                        onClose = close,
                    )
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun ReaderSelection(
    state: ReaderLibraryState,
    id: Long,
    reading: Boolean,
    onRead: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val document by produceState<ReaderDocument?>(null, id) {
        value = state.loadBook(id)
        if (value == null) onClose()
    }
    val openBook = document
    when {
        openBook == null -> {
            BackHandler(onBack = onClose)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        reading -> {
            val opened = remember { System.currentTimeMillis() }
            ReaderPage(
                document = openBook,
                settings = state.settings,
                onSettings = { settings ->
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        withContext(NonCancellable) { state.changeSettings(settings) }
                    }
                },
                onPosition = { position ->
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        withContext(NonCancellable) { state.savePosition(openBook.book.id, position, opened) }
                    }
                },
                onClose = onClose,
            )
        }
        else ->
            ReaderBookPreview(
                document = openBook,
                onRead = onRead,
                onClose = onClose,
                onRemove = {
                    scope.launch {
                        if (state.changeLibrary("Couldn’t remove this book") { remove(id) }) onClose()
                    }
                },
            )
    }
}

internal class LocalTextPicker : ActivityResultContracts.OpenDocument() {
    override fun createIntent(
        context: Context,
        input: Array<String>,
    ): Intent = super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private class ReaderLibraryState(
    private val store: ReaderStore,
) {
    var books by mutableStateOf<List<ReaderBook>?>(null)
        private set
    var settings by mutableStateOf(ReaderSettings())
        private set
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(true)
        private set
    private var hasSettings = false

    suspend fun load() {
        changeLibrary("Couldn’t load the reader library") {
            if (!hasSettings) {
                settings = settings()
                hasSettings = true
            }
        }
    }

    suspend fun loadBook(id: Long): ReaderDocument? =
        runCatching { store.document(id) }
            .onFailure { showFailure(it, "Couldn’t open this book") }
            .getOrNull()

    suspend fun changeLibrary(
        failure: String,
        change: suspend ReaderStore.() -> Unit,
    ): Boolean {
        busy = true
        return try {
            change(store)
            books = store.books()
            true
        } catch (exception: IOException) {
            showFailure(exception, failure)
            false
        } catch (exception: SQLException) {
            showFailure(exception, failure)
            false
        } catch (exception: SecurityException) {
            showFailure(exception, failure)
            false
        } finally {
            busy = false
        }
    }

    suspend fun changeSettings(newSettings: ReaderSettings) {
        settings = newSettings
        runCatching { store.saveSettings(newSettings) }.onFailure { showFailure(it, "Couldn’t save reading settings") }
    }

    suspend fun savePosition(
        id: Long,
        position: ReaderPosition,
        opened: Long,
    ) {
        val existing = books?.firstOrNull { it.id == id }
        if (existing?.lastOpened == opened && existing.position == position) return
        runCatching { store.savePosition(id, position, opened) }
            .onSuccess {
                books = books?.map { if (it.id == id) it.copy(position = position, lastOpened = opened) else it }
            }.onFailure { showFailure(it, "Couldn’t save your place") }
    }

    private fun showFailure(
        exception: Throwable,
        fallback: String,
    ) {
        if (exception is CancellationException) throw exception
        error =
            when (exception) {
                is ReaderImportException.TooLarge -> "Choose a text file of 1 MiB or less."
                is ReaderImportException.InvalidText -> "Choose a non-empty UTF-8 text file."
                is ReaderImportException.LibraryFull -> "The shelf is full. Remove a book to import another."
                else -> fallback
            }
    }
}
