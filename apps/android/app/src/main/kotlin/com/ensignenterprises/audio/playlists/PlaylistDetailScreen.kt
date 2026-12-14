package com.ensignenterprises.audio.playlists

import android.text.format.DateUtils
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.models.PlaylistDetail
import com.ensignenterprises.audio.api.models.PlaylistOrder
import com.ensignenterprises.audio.api.models.PlaylistRename
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.library.LibraryLoading
import com.ensignenterprises.audio.library.LibraryMessage
import com.ensignenterprises.audio.library.LibraryRow
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.playback.playTracks
import kotlinx.coroutines.launch

@Composable
internal fun PlaylistDetailScreen(
    connection: DeviceConnection,
    id: String,
    player: Player?,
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
        current == null -> LibraryMessage(R.string.playlist_unavailable, { attempt++ })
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
            PlaylistItems(current, failed, actions, player != null, play) { request -> change { request(api) } }
            if (renaming) {
                PlaylistNameDialog(stringResource(R.string.rename), current.playlist.name, { name ->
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
    canPlay: Boolean,
    play: (Int, Boolean) -> Unit,
    change: (suspend (PlaylistsApi) -> PlaylistDetail) -> Unit,
) {
    val id = detail.playlist.id
    val ids = detail.items.map { it.id }
    LazyColumn {
        item { PlaylistHeader(detail.playlist.name, failed, actions) }
        itemsIndexed(detail.items, key = { _, item -> item.id }) { index, item ->
            val track = item.track
            LibraryRow(
                track?.title ?: stringResource(R.string.track_missing),
                track?.artist ?: track?.collection,
                track?.let { DateUtils.formatElapsedTime(it.durationMs / MILLIS) }.orEmpty(),
                { play(detail.items.take(index).count { it.track != null }, false) },
                enabled = track != null && canPlay,
            ) {
                Row {
                    IconButton(onClick = {
                        change { it.reorderPlaylist(id, PlaylistOrder(ids.moved(index, index - 1))) }
                    }, enabled = index > 0) { Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.move_up)) }
                    IconButton(onClick = {
                        change { it.reorderPlaylist(id, PlaylistOrder(ids.moved(index, index + 1))) }
                    }, enabled = index < ids.lastIndex) {
                        Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.move_down))
                    }
                    IconButton(onClick = { change { it.removePlaylistItem(id, item.id) } }) {
                        Icon(Icons.Default.Clear, stringResource(R.string.remove_from_playlist))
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
    if (failed) Text(stringResource(R.string.playlist_unavailable), Modifier.padding(horizontal = 20.dp))
    Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = actions.play, enabled = actions.canPlay) {
            Icon(Icons.Default.PlayArrow, null)
            Text(stringResource(R.string.play))
        }
        OutlinedButton(onClick = actions.shuffle, enabled = actions.canPlay) { Text(stringResource(R.string.shuffle)) }
        IconButton(onClick = actions.rename) { Icon(Icons.Default.Edit, stringResource(R.string.rename)) }
        IconButton(onClick = actions.delete) { Icon(Icons.Default.Delete, stringResource(R.string.delete_playlist)) }
    }
}

private const val MILLIS = 1000L
