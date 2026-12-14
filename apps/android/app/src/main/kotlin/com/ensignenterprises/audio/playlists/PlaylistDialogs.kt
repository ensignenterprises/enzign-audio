package com.ensignenterprises.audio.playlists

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.models.Playlist
import com.ensignenterprises.audio.api.models.PlaylistAdd
import com.ensignenterprises.audio.api.models.PlaylistCreate
import com.ensignenterprises.audio.library.loadLibrary
import kotlinx.coroutines.launch

/** Asks for a playlist name. */
@Composable
internal fun PlaylistNameDialog(
    title: String,
    initial: String,
    save: (String) -> Unit,
    dismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it.take(NAME_LIMIT) }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = { save(name.trim()) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** Adds one track to a chosen or new playlist. */
@Composable
internal fun AddToPlaylistDialog(
    api: PlaylistsApi,
    trackId: String,
    dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var playlists by remember { mutableStateOf<List<Playlist>?>(null) }
    var naming by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(api) { playlists = loadLibrary { api.listPlaylists() }?.items ?: emptyList() }
    val finish: (Boolean) -> Unit = { done -> if (done) dismiss() else failed = true }
    if (naming) {
        PlaylistNameDialog(stringResource(R.string.new_playlist), "", { name ->
            scope.launch { finish(loadLibrary { api.createPlaylist(PlaylistCreate(name, listOf(trackId))) } != null) }
        }, dismiss)
        return
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.add_to_playlist)) },
        text = {
            Column {
                if (failed) Text(stringResource(R.string.playlist_unavailable))
                Text(
                    stringResource(R.string.new_playlist),
                    Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 14.dp),
                )
                playlists.orEmpty().forEach { playlist ->
                    Text(
                        playlist.name,
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    val request = PlaylistAdd(listOf(trackId))
                                    finish(loadLibrary { api.addPlaylistItems(playlist.id, request) } != null)
                                }
                            }.padding(vertical = 14.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

private const val NAME_LIMIT = 100
