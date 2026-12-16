package com.ensignenterprises.audio.library

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibrarySong
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.playback.playTracks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun MusicBrowser(
    connection: DeviceConnection,
    player: Player?,
) {
    var songs by remember(connection) { mutableStateOf<List<LibrarySong>>(emptyList()) }
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var complete by remember { mutableStateOf(false) }
    LaunchedEffect(connection, attempt) {
        failed = false
        complete = false
        songs = emptyList()
        val loaded = loadLibrary { connection.library.musicPages { songs = it } }
        failed = loaded == null
        complete = loaded != null
    }
    Column {
        if (!complete && !failed) LibraryLoading(Modifier.fillMaxWidth())
        if (failed) LibraryMessage(R.string.library_unavailable, { attempt++ })
        if (songs.isNotEmpty() || complete) {
            MusicList(songs, player != null, complete) { tracks, index, shuffle ->
                player?.playTracks(tracks, index, PairedOrigin, shuffle)
            }
        }
    }
}

private suspend fun LibraryApi.musicPages(publish: (List<LibrarySong>) -> Unit) {
    val songs = linkedMapOf<String, LibrarySong>()
    var after: String? = null
    do {
        val page = listLibraryMusic(limit = PAGE_SIZE, after = after)
        page.items.forEach { songs[it.track.id] = it }
        if (after == null || page.nextAfter == null) publish(songs.values.toList())
        val next = page.nextAfter ?: break
        if (next.isEmpty() || next == after) throw java.io.IOException("Invalid music page")
        after = next
    } while (true)
}

@Composable
internal fun MusicList(
    songs: List<LibrarySong>,
    enabled: Boolean,
    complete: Boolean,
    start: (List<LibraryTrack>, Int, Boolean) -> Unit,
) {
    var folder by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var filter by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(MusicSort.TITLE) }
    var browse by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    val roots = remember(songs) { songs.subfolders(emptyList()) }
    val label = folderLabel(roots, folder)
    var tracks by remember { mutableStateOf(emptyList<LibraryTrack>()) }
    var ready by remember(songs, folder, filter, sort) { mutableStateOf(false) }
    LaunchedEffect(songs, folder, filter, sort) {
        if (complete && folder.isNotEmpty() && folder.first() !in roots) {
            folder = emptyList()
            return@LaunchedEffect
        }
        tracks = withContext(Dispatchers.Default) { songs.selectMusic(folder, filter, sort) }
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
    OutlinedTextField(
        value = filter,
        onValueChange = { filter = it },
        singleLine = true,
        label = { Text("Title, artist, album or codec") },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { browse = true }, enabled = complete) { Text("Folders") }
        SortMenu(sort) { sort = it }
        TextButton(
            onClick = { play(tracks.indices.random(), true) },
            enabled = complete && ready && tracks.isNotEmpty() && enabled,
        ) {
            Text("Shuffle")
        }
    }
    if (browse) {
        FolderPicker(songs, roots, folder, { browse = false }) {
            folder = it
            browse = false
        }
    }
    if (invalid) Text(stringResource(R.string.invalid_media))
    val count = if (tracks.size == 1) "1 track" else "${tracks.size} tracks"
    Text("$label · $count", Modifier.padding(horizontal = 20.dp))
    key(folder, filter, sort) {
        SongRows(tracks, enabled && ready) { play(it, false) }
    }
}

@Composable
private fun SongRows(
    tracks: List<LibraryTrack>,
    enabled: Boolean,
    play: (Int) -> Unit,
) {
    LazyColumn {
        itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
            LibraryRow(
                track.title,
                listOfNotNull(track.artist, track.collection).joinToString(" · "),
                DateUtils.formatElapsedTime(track.durationMs / SECOND_MS),
                { play(index) },
                enabled,
            )
        }
    }
}

private fun folderLabel(
    roots: List<String>,
    path: List<String>,
): String {
    if (path.isEmpty()) return "All music"
    val root =
        when {
            path.first() !in roots -> "Folder unavailable"
            roots.size == 1 -> "Music"
            else -> "Music ${roots.indexOf(path.first()) + 1}"
        }
    return (listOf(root) + path.drop(1)).joinToString(" / ")
}

@Composable
private fun FolderPicker(
    songs: List<LibrarySong>,
    roots: List<String>,
    initial: List<String>,
    dismiss: () -> Unit,
    select: (List<String>) -> Unit,
) {
    var path by remember { mutableStateOf(initial) }
    val children = remember(songs, path) { songs.subfolders(path) }
    val up = { path = path.dropLast(1) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(folderLabel(roots, path)) },
        text = {
            BackHandler(path.isNotEmpty(), up)
            LazyColumn {
                if (path.isNotEmpty()) item { TextButton(onClick = up) { Text("Up one level") } }
                items(children) { name ->
                    val label = if (path.isEmpty()) folderLabel(roots, listOf(name)) else name
                    LibraryRow(label, null, "›", { path = path + name })
                }
                if (children.isEmpty()) item { Text("No subfolders") }
            }
        },
        confirmButton = { TextButton(onClick = { select(path) }) { Text("Show tracks") } },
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
private const val SECOND_MS = 1000L
