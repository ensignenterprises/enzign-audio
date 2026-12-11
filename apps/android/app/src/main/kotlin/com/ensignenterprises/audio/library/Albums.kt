package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.LibraryAlbum
import com.ensignenterprises.audio.connection.DeviceConnection

@Composable
internal fun Albums(
    connection: DeviceConnection,
    onAlbum: (LibraryAlbum) -> Unit,
    modifier: Modifier = Modifier,
) {
    var albums by remember(connection) { mutableStateOf(emptyList<LibraryAlbum>()) }
    var nextOffset by remember(connection) { mutableStateOf<Int?>(0) }
    var request by remember(connection) { mutableIntStateOf(0) }
    var loading by remember(connection) { mutableStateOf(true) }
    var failed by remember(connection) { mutableStateOf(false) }
    LaunchedEffect(connection, request) {
        val offset = nextOffset ?: return@LaunchedEffect
        loading = true
        failed = false
        val page = loadLibrary { connection.library.listLibraryAlbums(offset = offset) }
        if (page != null) {
            albums = (albums + page.items).distinctBy { it.id }
            nextOffset = page.nextOffset
        } else {
            failed = true
        }
        loading = false
    }

    LazyColumn(modifier) {
        items(albums, key = { it.id }) { album ->
            LibraryRow(album.title, album.artist, album.trackCount.toString(), onClick = { onAlbum(album) })
            HorizontalDivider()
        }
        item {
            AlbumPageFooter(loading, failed, albums.isEmpty(), nextOffset != null) {
                if (nextOffset == null) nextOffset = 0
                request++
            }
        }
    }
}

@Composable
private fun AlbumPageFooter(
    loading: Boolean,
    failed: Boolean,
    empty: Boolean,
    hasMore: Boolean,
    fetch: () -> Unit,
) {
    when {
        loading -> LibraryLoading(Modifier.fillMaxWidth())
        failed -> LibraryMessage(R.string.albums_unavailable, fetch)
        empty -> LibraryMessage(R.string.no_albums, fetch)
        hasMore ->
            Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                TextButton(onClick = fetch) { Text(stringResource(R.string.more_albums)) }
            }
    }
}
