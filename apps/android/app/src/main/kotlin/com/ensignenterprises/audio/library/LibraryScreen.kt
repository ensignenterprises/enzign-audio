package com.ensignenterprises.audio.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.playback.NowPlayingBar
import com.ensignenterprises.audio.playback.playAlbum
import com.ensignenterprises.audio.playback.rememberPlaybackController

@Composable
internal fun LibraryScreen(
    connection: DeviceConnection,
    onForget: () -> Unit,
    forgetFailed: Boolean,
) {
    var albumId by rememberSaveable { mutableStateOf<String?>(null) }
    var albumTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmForget by remember { mutableStateOf(false) }
    var controllerAttempt by remember { mutableIntStateOf(0) }
    var invalidMedia by remember { mutableStateOf(false) }
    val playback by rememberPlaybackController(controllerAttempt)
    val controller = playback.controller
    val back = {
        albumId = null
        albumTitle = null
        invalidMedia = false
    }

    BackHandler(enabled = albumId != null, onBack = back)
    Scaffold(
        topBar = { LibraryTopBar(albumTitle, back, onForget = { confirmForget = true }) },
        bottomBar = {
            Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                if (playback.failed) LibraryMessage(R.string.playback_unavailable, { controllerAttempt++ })
                val error = if (forgetFailed) R.string.pairing_removal_failed else R.string.invalid_media
                if (invalidMedia || forgetFailed) {
                    Text(
                        stringResource(error),
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (controller != null) NowPlayingBar(controller)
            }
        },
    ) { padding ->
        val selected = albumId
        val content = Modifier.fillMaxWidth().padding(padding)
        if (selected == null) {
            Albums(connection, onAlbum = {
                albumId = it.id
                albumTitle = it.title
            }, modifier = content)
        } else {
            AlbumTracks(
                selected,
                connection,
                onPlay = { detail, index ->
                    invalidMedia =
                        try {
                            controller?.playAlbum(detail, index, connection.server)
                            false
                        } catch (_: IllegalArgumentException) {
                            true
                        }
                },
                modifier = content,
                canPlay = controller != null,
            )
        }
    }
    if (confirmForget) ForgetDialog(onForget, dismiss = { confirmForget = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryTopBar(
    albumTitle: String?,
    back: () -> Unit,
    onForget: () -> Unit,
) {
    TopAppBar(
        title = {
            Text(
                albumTitle ?: stringResource(R.string.albums),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            if (albumTitle != null) {
                IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back_to_albums))
                }
            }
        },
        actions = {
            IconButton(onClick = onForget) {
                Icon(Icons.AutoMirrored.Filled.ExitToApp, stringResource(R.string.pair_again))
            }
        },
    )
}

@Composable
private fun ForgetDialog(
    onForget: () -> Unit,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.pair_again)) },
        text = { Text(stringResource(R.string.pair_again_confirmation)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                onForget()
            }) { Text(stringResource(R.string.pair_again)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
