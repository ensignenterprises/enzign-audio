package com.ensignenterprises.audio.playlists

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.models.PlaylistDetail
import com.ensignenterprises.audio.api.models.PlaylistOrder
import com.ensignenterprises.audio.api.models.PlaylistRename
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.downloads.DownloadButton
import com.ensignenterprises.audio.downloads.SavedKind
import com.ensignenterprises.audio.library.LibraryLoading
import com.ensignenterprises.audio.library.LibraryMessage
import com.ensignenterprises.audio.library.LibraryRow
import com.ensignenterprises.audio.library.LibraryText
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.playTracks
import com.ensignenterprises.audio.playback.playbackTime
import kotlinx.coroutines.launch

@Composable
internal fun PlaylistDetailScreen(
    connection: DeviceConnection,
    id: String,
    player: PlaybackEngine?,
    close: () -> Unit,
) {
    val api = connection.playlists
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<PlaylistDetail?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        loading = true
        detail = loadLibrary { api.getPlaylist(id) }
        loading = false
    }
    val change: (suspend () -> PlaylistDetail?) -> Unit = { request ->
        scope.launch {
            val updated = loadLibrary { request() }
            failed = updated == null
            if (updated != null) detail = updated
        }
    }
    val current = detail
    when {
        loading && current == null -> LibraryLoading()
        current == null -> LibraryMessage(LibraryText.PLAYLIST_UNAVAILABLE, { attempt++ })
        else -> {
            // Missing tracks keep their place on the server but cannot play.
            val playable = current.items.mapNotNull { it.track }
            val play: (Int, Boolean) -> Unit = { index, shuffle ->
                player?.playTracks(playable, index, connection.server, shuffle)
            }
            val actions =
                PlaylistActions(
                    canPlay = player != null && playable.isNotEmpty(),
                    play = { play(0, false) },
                    shuffle = { play(playable.indices.random(), true) },
                    rename = { renaming = true },
                    delete = {
                        scope.launch { if (loadLibrary { api.deletePlaylist(id) } != null) close() else failed = true }
                    },
                )
            val download: @Composable () -> Unit = {
                connection.downloads?.let { DownloadButton(it, SavedKind.PLAYLIST, id) }
            }
            PlaylistItems(current, failed, actions, download, player != null, play) { request ->
                change { request(api) }
            }
            if (renaming) {
                PlaylistNameDialog(LibraryText.RENAME, current.playlist.name, { name ->
                    renaming = false
                    scope.launch {
                        val renamed = loadLibrary { api.renamePlaylist(id, PlaylistRename(name)) }
                        failed = renamed == null
                        if (renamed != null) detail = current.copy(playlist = renamed)
                    }
                }) { renaming = false }
            }
        }
    }
}

private class PlaylistActions(
    val canPlay: Boolean,
    val play: () -> Unit,
    val shuffle: () -> Unit,
    val rename: () -> Unit,
    val delete: () -> Unit,
)

@Composable
@Suppress("LongParameterList")
private fun PlaylistItems(
    detail: PlaylistDetail,
    failed: Boolean,
    actions: PlaylistActions,
    download: @Composable () -> Unit,
    canPlay: Boolean,
    play: (Int, Boolean) -> Unit,
    change: (suspend (PlaylistsApi) -> PlaylistDetail) -> Unit,
) {
    val id = detail.playlist.id
    val ids = detail.items.map { it.id }
    LazyColumn {
        item { PlaylistHeader(detail.playlist.name, failed, actions) }
        item { download() }
        itemsIndexed(detail.items, key = { _, item -> item.id }) { index, item ->
            val track = item.track
            LibraryRow(
                track?.title ?: LibraryText.TRACK_MISSING,
                track?.artist ?: track?.collection,
                track?.let { playbackTime(it.durationMs) }.orEmpty(),
                { play(detail.items.take(index).count { it.track != null }, false) },
                enabled = track != null && canPlay,
            ) {
                Row {
                    IconButton(onClick = {
                        change { it.reorderPlaylist(id, PlaylistOrder(ids.moved(index, index - 1))) }
                    }, enabled = index > 0) { Icon(Icons.Default.KeyboardArrowUp, LibraryText.MOVE_UP) }
                    IconButton(onClick = {
                        change { it.reorderPlaylist(id, PlaylistOrder(ids.moved(index, index + 1))) }
                    }, enabled = index < ids.lastIndex) {
                        Icon(Icons.Default.KeyboardArrowDown, LibraryText.MOVE_DOWN)
                    }
                    IconButton(onClick = { change { it.removePlaylistItem(id, item.id) } }) {
                        Icon(Icons.Default.Clear, LibraryText.REMOVE_FROM_PLAYLIST)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistHeader(
    name: String,
    failed: Boolean,
    actions: PlaylistActions,
) {
    Text(name, Modifier.padding(20.dp), fontFamily = FontFamily.Serif, fontSize = 26.sp)
    if (failed) Text(LibraryText.PLAYLIST_UNAVAILABLE, Modifier.padding(horizontal = 20.dp))
    Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = actions.play, enabled = actions.canPlay) {
            Icon(Icons.Default.PlayArrow, null)
            Text(LibraryText.PLAY)
        }
        OutlinedButton(onClick = actions.shuffle, enabled = actions.canPlay) { Text(LibraryText.SHUFFLE) }
        IconButton(onClick = actions.rename) { Icon(Icons.Default.Edit, LibraryText.RENAME) }
        IconButton(onClick = actions.delete) { Icon(Icons.Default.Delete, LibraryText.DELETE_PLAYLIST) }
    }
}
