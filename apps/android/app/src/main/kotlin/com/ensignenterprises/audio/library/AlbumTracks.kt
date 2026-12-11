package com.ensignenterprises.audio.library

import android.text.format.DateUtils
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.connection.DeviceConnection
import java.util.concurrent.TimeUnit.MILLISECONDS

@Composable
internal fun AlbumTracks(
    albumId: String,
    connection: DeviceConnection,
    onPlay: (LibraryAlbumDetail, Int) -> Unit,
    modifier: Modifier = Modifier,
    canPlay: Boolean = true,
) {
    var detail by remember(connection, albumId) { mutableStateOf<LibraryAlbumDetail?>(null) }
    var loading by remember(connection, albumId) { mutableStateOf(true) }
    var attempt by remember(connection, albumId) { mutableIntStateOf(0) }
    LaunchedEffect(connection, albumId, attempt) {
        loading = true
        detail = loadLibrary { connection.library.getLibraryAlbum(albumId) }
        loading = false
    }

    val album = detail
    when {
        loading -> LibraryLoading(modifier)
        album == null -> LibraryMessage(R.string.tracks_unavailable, { attempt++ }, modifier)
        else ->
            LazyColumn(modifier) {
                itemsIndexed(album.tracks, key = { _, track -> track.id }) { index, track ->
                    LibraryRow(
                        title = track.title,
                        secondary = track.artist,
                        trailing = DateUtils.formatElapsedTime(MILLISECONDS.toSeconds(track.durationMs)),
                        enabled = canPlay,
                        onClick = { onPlay(album, index) },
                    )
                    HorizontalDivider()
                }
            }
    }
}
