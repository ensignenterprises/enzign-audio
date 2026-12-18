package com.ensignenterprises.audio.playback

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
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
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.SpokenBookmark
import com.ensignenterprises.audio.api.models.SpokenPosition
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.library.loadLibrary
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
internal fun BookmarkButton(
    api: ProgressApi,
    player: PlaybackEngine,
    progress: PlaybackProgress,
    library: LibraryApi?,
) {
    val book = progress.item?.bookId ?: return
    var showing by remember(System.identityHashCode(api), book) { mutableStateOf(false) }
    Row {
        TextButton(onClick = { showing = true }) { Text("Bookmarks") }
        QuickBookmarkButton(api, player, book)
    }
    if (showing) {
        BookmarkDialog(api, book, player, library) { showing = false }
    }
}

@Composable
internal fun BookmarkDialog(
    api: ProgressApi,
    book: String,
    player: PlaybackEngine,
    library: LibraryApi? = null,
    dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var jumping by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf<List<SpokenBookmark>?>(null) }
    var edit by remember { mutableStateOf<SpokenBookmark?>(null) }
    var deleting by remember { mutableStateOf<SpokenBookmark?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    // Retrofit proxies can compare unequal to themselves. Recomposition must not reload stale rows.
    LaunchedEffect(System.identityHashCode(api), book) {
        entries = loadLibrary { api.listSpokenBookmarks(book).items }
        if (entries == null) error = "Couldn’t load bookmarks. Check your connection."
    }
    edit?.let { mark ->
        BookmarkEditor(mark, { edit = null }) { updated ->
            val saved = loadLibrary { api.saveSpokenBookmark(book, updated.id, updated.position) }
            if (saved != null) {
                entries = listOf(updated) + entries.orEmpty().filterNot { it.id == updated.id }
                edit = null
                error = null
            }
            saved != null
        }
        return
    }
    deleting?.let { mark ->
        ConfirmRemoval(mark, { deleting = null }) {
            deleting = null
            scope.launch {
                val removed = loadLibrary { api.deleteSpokenBookmark(book, mark.id) } != null
                if (removed) entries = entries.orEmpty().filterNot { it.id == mark.id }
                error = if (removed) null else "Couldn’t remove bookmark."
            }
        }
        return
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Bookmarks") },
        text = {
            BookmarkRows(entries, error, { edit = it }, { deleting = it }) {
                if (!jumping) {
                    jumping = true
                    scope.launch {
                        if (player.jumpToBookmark(book, it, library)) dismiss() else error = "Couldn’t open that part."
                        jumping = false
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = entries != null, onClick = {
                edit = player.currentProgress().newBookmark(book)
                if (edit == null) error = "Reopen the book to add a bookmark."
            }) { Text("Add here") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}

private fun PlaybackProgress.newBookmark(book: String): SpokenBookmark? {
    val track = item?.takeIf { it.bookId == book } ?: return null
    return SpokenBookmark(UUID.randomUUID().toString(), SpokenPosition(track.id, positionMs, "", ""))
}

internal suspend fun PlaybackEngine.jumpToBookmark(
    book: String,
    at: SpokenPosition,
    library: LibraryApi?,
): Boolean {
    val state = currentProgress()
    val index = state.timeline.items.indexOfFirst { it.id == at.trackId && it.bookId == book }
    if (index < 0) return state.item?.bookId == book && loadBookmarkPart(book, at, library)
    val same = index == state.itemIndex
    val command = if (same) PlaybackCommand.SEEK else PlaybackCommand.SEEK_ITEM
    val enabled = state.item?.bookId == book && command in state.commands
    if (enabled) {
        if (same) seekTo(at.positionMs) else seekTo(index, at.positionMs)
    }
    return enabled
}

@Composable
private fun BookmarkRows(
    entries: List<SpokenBookmark>?,
    error: String?,
    edit: (SpokenBookmark) -> Unit,
    remove: (SpokenBookmark) -> Unit,
    jump: (SpokenPosition) -> Unit,
) {
    Column {
        if (error != null) Text(error)
        if (entries == null && error == null) Text("Loading…")
        if (entries?.isEmpty() == true) Text("Add a bookmark at your current position.")
        LazyColumn {
            items(entries.orEmpty(), key = { it.id }) { mark ->
                val at = mark.position
                TextButton(onClick = { jump(at) }) {
                    val time = playbackTime(at.positionMs)
                    Text(at.label.ifBlank { "Bookmark" } + " · " + time)
                }
                if (at.note.isNotBlank()) Text(at.note)
                Row {
                    TextButton(onClick = { edit(mark) }) { Text("Edit") }
                    TextButton(onClick = { remove(mark) }) { Text("Delete") }
                }
            }
        }
    }
}

@Composable
private fun ConfirmRemoval(
    mark: SpokenBookmark,
    cancel: () -> Unit,
    remove: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("Delete bookmark?") },
        text = { Text(mark.position.label.ifBlank { "This removes the bookmark and its note." }) },
        confirmButton = { TextButton(onClick = remove) { Text("Delete") } },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
    )
}

private const val LABEL_LIMIT = 160
private const val NOTE_LIMIT = 4096

@Composable
private fun BookmarkEditor(
    mark: SpokenBookmark,
    dismiss: () -> Unit,
    save: suspend (SpokenBookmark) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf(mark.position.label) }
    var note by remember { mutableStateOf(mark.position.note) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val labelFits = label.codePointCount(0, label.length) <= LABEL_LIMIT
    val valid = labelFits && note.codePointCount(0, note.length) <= NOTE_LIMIT
    val time = playbackTime(mark.position.positionMs)
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Bookmark at $time") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(label, { label = it }, enabled = !busy, singleLine = true, label = { Text("Label") })
                OutlinedTextField(note, { note = it }, enabled = !busy, label = { Text("Note") })
                if (!valid) Text("Use up to $LABEL_LIMIT characters for the label and $NOTE_LIMIT for the note.")
                if (failed) Text("Couldn’t save. Check your connection and try again.")
            }
        },
        confirmButton = {
            TextButton(enabled = valid && !busy, onClick = {
                busy = true
                scope.launch {
                    failed = !save(mark.copy(position = mark.position.copy(label = label, note = note)))
                    busy = false
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("Cancel") } },
    )
}

private suspend fun PlaybackEngine.loadBookmarkPart(
    book: String,
    at: SpokenPosition,
    library: LibraryApi?,
): Boolean {
    val detail = loadLibrary { library?.getLibraryBook(book) } ?: return false
    val index = detail.parts.indexOfFirst { it.id == at.trackId && it.bookId == book }
    val available = index >= 0 && detail.book.id == book && currentProgress().item?.bookId == book
    if (available) playBook(detail, index, PairedOrigin, at.positionMs)
    return available
}

@Composable
internal fun QuickBookmarkButton(
    api: ProgressApi,
    player: PlaybackEngine,
    book: String,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(book) { mutableStateOf(false) }
    var result by remember(book) { mutableStateOf<String?>(null) }
    Column {
        TextButton(enabled = !busy, onClick = {
            val mark = player.currentProgress().newBookmark(book)
            if (mark != null) {
                busy = true
                result = null
                scope.launch {
                    val saved = loadLibrary { api.saveSpokenBookmark(book, mark.id, mark.position) }
                    result = if (saved != null) "Bookmark saved" else "Couldn’t save bookmark"
                    busy = false
                }
            }
        }) { Text("Add bookmark") }
        result?.let { Text(it) }
    }
}
