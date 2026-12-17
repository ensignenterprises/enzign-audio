package com.ensignenterprises.audio.library

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibrarySong
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.playSpokenTracks
import com.ensignenterprises.audio.playback.playTracks
import com.ensignenterprises.audio.playback.playbackTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun FolderAudioBrowser(
    connection: DeviceConnection,
    player: PlaybackEngine?,
    spoken: Boolean = false,
) {
    var songs by remember(connection) { mutableStateOf<List<LibrarySong>>(emptyList()) }
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var complete by remember { mutableStateOf(false) }
    LaunchedEffect(connection, spoken, attempt) {
        failed = false
        complete = false
        songs = emptyList()
        val loaded = loadLibrary { connection.library.folderPages(spoken) { songs = it } }
        failed = loaded == null
        complete = loaded != null
    }
    Column {
        if (!complete && !failed) LibraryLoading(Modifier.fillMaxWidth())
        if (failed) LibraryMessage(LibraryText.LIBRARY_UNAVAILABLE, { attempt++ })
        if (songs.isNotEmpty() || complete) {
            MusicList(songs, player != null, complete, spoken) { tracks, index, shuffle ->
                if (spoken) {
                    player?.playSpokenTracks(tracks, index, shuffle)
                } else {
                    player?.playTracks(tracks, index, PairedOrigin, shuffle)
                }
            }
        }
    }
}

private suspend fun LibraryApi.folderPages(
    spoken: Boolean,
    publish: (List<LibrarySong>) -> Unit,
) {
    val kind = if (spoken) LibraryApi.KindListLibraryMusic.spoken else LibraryApi.KindListLibraryMusic.music
    val songs = linkedMapOf<String, LibrarySong>()
    var after: String? = null
    do {
        val page = listLibraryMusic(limit = PAGE_SIZE, after = after, kind = kind)
        page.items.filter { (it.track.bookId != null) == spoken }.forEach { songs[it.track.id] = it }
        if (after == null || page.nextAfter == null) publish(songs.values.toList())
        val next = page.nextAfter ?: break
        if (next.isEmpty() || next == after) throw java.io.IOException("Invalid folder page")
        after = next
    } while (true)
}

@Composable
internal fun MusicList(
    songs: List<LibrarySong>,
    enabled: Boolean,
    complete: Boolean,
    spoken: Boolean = false,
    start: (List<LibraryTrack>, Int, Boolean) -> Unit,
) {
    var folder by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var filter by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(MusicSort.TITLE) }
    var browse by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    val roots = remember(songs) { songs.subfolders(emptyList()) }
    val label = folderLabel(roots, folder, spoken)
    var tracks by remember { mutableStateOf(emptyList<LibraryTrack>()) }
    var ready by remember(songs, folder, filter, sort) { mutableStateOf(false) }
    LaunchedEffect(songs, folder, filter, sort) {
        if (songs.lostFolder(folder, complete)) {
            folder = emptyList()
            return@LaunchedEffect
        }
        tracks =
            withContext(Dispatchers.Default) {
                if (spoken) songs.selectSpoken(folder) else songs.selectMusic(folder, filter, sort)
            }
        ready = true
    }
    val play: (Int, Boolean) -> Unit = { index, shuffle ->
        try {
            start(tracks, index, shuffle)
            invalid = false
        } catch (_: IllegalArgumentException) {
            invalid = true
        }
    }
    FolderSearch(filter, spoken) { filter = it }
    val canPlay = ready && enabled
    FolderToolbar(
        browse = { browse = true }.takeIf { complete },
        play =
            if (complete && canPlay && tracks.isNotEmpty()) {
                { shuffle -> play(if (shuffle && !spoken) tracks.indices.random() else 0, shuffle) }
            } else {
                null
            },
        sortMenu = { if (!spoken) SortMenu(sort) { sort = it } },
    )
    if (browse) {
        FolderPicker(songs, folder, spoken, { browse = false }) {
            folder = it
            browse = false
        }
    }
    if (invalid) Text(LibraryText.INVALID_MEDIA)
    key(folder, filter, sort) {
        val playbackReady = canPlay && (!spoken || complete)
        FolderResults(tracks, filter, spoken, label, { index: Int -> play(index, false) }.takeIf { playbackReady })
    }
}

private fun List<LibrarySong>.lostFolder(
    folder: List<String>,
    complete: Boolean,
): Boolean = complete && folder.isNotEmpty() && none { it.inFolder(folder) }

@Composable
private fun FolderSearch(
    filter: String,
    spoken: Boolean,
    edit: (String) -> Unit,
) {
    OutlinedTextField(
        value = filter,
        onValueChange = edit,
        singleLine = true,
        label = { Text(if (spoken) "Title, author or story" else "Title, artist, album or codec") },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
}

@Composable
private fun FolderToolbar(
    browse: (() -> Unit)?,
    play: ((Boolean) -> Unit)?,
    sortMenu: @Composable () -> Unit,
) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { browse?.invoke() }, enabled = browse != null) { Text("Folders") }
        sortMenu()
        TextButton(onClick = { play?.invoke(false) }, enabled = play != null) { Text("Play folder") }
        TextButton(onClick = { play?.invoke(true) }, enabled = play != null) { Text("Shuffle") }
    }
}

@Composable
private fun FolderResults(
    tracks: List<LibraryTrack>,
    filter: String,
    spoken: Boolean,
    label: String,
    play: ((Int) -> Unit)?,
) {
    val rows =
        remember(tracks, filter, spoken) {
            tracks.withIndex().filter { !spoken || it.value.matchesDetail(filter) }
        }
    val unit = if (spoken) "part" else "track"
    val count = if (rows.size == 1) "1 $unit" else "${rows.size} ${unit}s"
    Text("$label · $count", Modifier.padding(horizontal = 20.dp))
    SongRows(rows, play != null) { play?.invoke(it) }
}

@Composable
private fun SongRows(
    tracks: List<IndexedValue<LibraryTrack>>,
    enabled: Boolean,
    play: (Int) -> Unit,
) {
    LazyColumn {
        items(tracks, key = { it.value.id }) { (index, track) ->
            LibraryRow(
                track.title,
                listOfNotNull(track.artist, track.collection).joinToString(" · "),
                playbackTime(track.durationMs),
                { play(index) },
                enabled,
            )
        }
    }
}

private fun folderLabel(
    roots: List<String>,
    path: List<String>,
    spoken: Boolean,
): String {
    val kind = if (spoken) "Stories" else "Music"
    if (path.isEmpty()) return if (spoken) "All stories" else "All music"
    val root =
        when {
            path.first() !in roots -> "Folder unavailable"
            roots.size == 1 -> kind
            else -> "$kind ${roots.indexOf(path.first()) + 1}"
        }
    return (listOf(root) + path.drop(1)).joinToString(" / ")
}

@Composable
private fun FolderPicker(
    songs: List<LibrarySong>,
    initial: List<String>,
    spoken: Boolean,
    dismiss: () -> Unit,
    select: (List<String>) -> Unit,
) {
    var path by remember { mutableStateOf(initial) }
    val roots = remember(songs) { songs.subfolders(emptyList()) }
    val children = remember(songs, path) { songs.subfolders(path) }
    val up = { path = path.dropLast(1) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(folderLabel(roots, path, spoken)) },
        text = {
            BackHandler(path.isNotEmpty(), up)
            LazyColumn {
                if (path.isNotEmpty()) item { TextButton(onClick = up) { Text("Up one level") } }
                items(children) { name ->
                    val label = if (path.isEmpty()) folderLabel(roots, listOf(name), spoken) else name
                    LibraryRow(label, null, "›", { path = path + name })
                }
                if (children.isEmpty()) item { Text("No subfolders") }
            }
        },
        confirmButton = {
            TextButton(onClick = { select(path) }) { Text(if (spoken) "Show parts" else "Show tracks") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SortMenu(
    sort: MusicSort,
    select: (MusicSort) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("Sort by ${sort.label}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MusicSort.entries.forEach { choice ->
                DropdownMenuItem(text = { Text(choice.label) }, onClick = {
                    select(choice)
                    open = false
                })
            }
        }
    }
}

private const val PAGE_SIZE = 100
