package com.ensignenterprises.audio.playlists

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.Playlist
import com.ensignenterprises.audio.api.models.PlaylistCreate
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.library.LibraryLoading
import com.ensignenterprises.audio.library.LibraryMessage
import com.ensignenterprises.audio.library.LibraryRow
import com.ensignenterprises.audio.library.loadLibrary
import kotlinx.coroutines.launch

@Composable
internal fun PlaylistsScreen(
    connection: DeviceConnection,
    player: Player?,
) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(selected != null) { selected = null }
    selected?.let { id ->
        PlaylistDetailScreen(connection, id, player) { selected = null }
        return
    }
    val api = connection.playlists
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var playlists by remember { mutableStateOf<List<Playlist>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var naming by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        loading = true
        playlists = loadLibrary { api.listPlaylists() }?.items
        loading = false
    }
    LazyColumn {
        item {
            TextButton(onClick = { naming = true }, modifier = Modifier.padding(horizontal = 12.dp)) {
                Icon(Icons.Default.Add, null)
                Text(stringResource(R.string.new_playlist), Modifier.padding(start = 8.dp))
            }
        }
        val list = playlists
        when {
            loading -> item { LibraryLoading() }
            list == null -> item { LibraryMessage(R.string.playlist_unavailable, { attempt++ }) }
            list.isEmpty() -> item { Text(stringResource(R.string.empty_shelf), Modifier.padding(20.dp)) }
            else ->
                items(list, key = { it.id }) { playlist ->
                    LibraryRow(
                        playlist.name,
                        pluralStringResource(R.plurals.track_count, playlist.itemCount, playlist.itemCount),
                        "",
                        { selected = playlist.id },
                    )
                }
        }
    }
    if (naming) {
        PlaylistNameDialog(stringResource(R.string.new_playlist), "", { name ->
            naming = false
            scope.launch {
                loadLibrary { api.createPlaylist(PlaylistCreate(name)) }?.let { selected = it.playlist.id }
                attempt++
            }
        }) { naming = false }
    }
}
