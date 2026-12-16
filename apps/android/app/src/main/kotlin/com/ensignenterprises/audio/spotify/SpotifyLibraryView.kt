package com.ensignenterprises.audio.spotify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.streaming.privateArtworkLoader
import kotlinx.coroutines.launch

/** The signed-in user's Spotify playlists, liked songs and saved albums, kept on their own page. */
@Composable
internal fun SpotifyLibraryView(
    library: SpotifyLibrary,
    player: SpotifyPlayer?,
    signOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val artworkLoader = remember(context) { privateArtworkLoader(context.applicationContext) }
    DisposableEffect(artworkLoader) { onDispose(artworkLoader::shutdown) }
    var selected by rememberSaveable { mutableStateOf(SpotifyShelf.PLAYLISTS) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var fallback by remember { mutableStateOf<SpotifyFallback?>(null) }
    val shelves = remember(library) { SpotifyShelf.entries.associateWith { SpotifyShelfState(it, library) } }
    val shelf = shelves.getValue(selected)
    val nowPlaying = player?.nowPlaying?.collectAsState()?.value
    val play = { item: SpotifyItem ->
        fallback = null
        if (player == null) {
            openInSpotify(context, item)
        } else {
            player.play(item.uri) { reason ->
                fallback = reason
                openInSpotify(context, item)
            }
        }
    }
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.spotify), Modifier.weight(1f), fontFamily = FontFamily.Serif, fontSize = 32.sp)
            TextButton(onClick = { confirmSignOut = true }) { Text(stringResource(R.string.spotify_sign_out)) }
        }
        PrimaryTabRow(selectedTabIndex = selected.ordinal) {
            SpotifyShelf.entries.forEach { tab ->
                Tab(tab == selected, onClick = { selected = tab }, text = { Text(stringResource(tab.label)) })
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(shelf.items, key = { it.uri }) { item -> SpotifyRow(item, artworkLoader) { play(item) } }
            item { ShelfFooter(shelf) }
        }
        fallback?.let { Text(stringResource(it.message), Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
        if (nowPlaying != null) SpotifyNowPlayingBar(nowPlaying, player::togglePause)
    }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(stringResource(R.string.spotify_sign_out_title)) },
            text = { Text(stringResource(R.string.spotify_sign_out_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    player?.close()
                    signOut()
                }) { Text(stringResource(R.string.spotify_sign_out)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

/** The end of a shelf: the next page loading, what went wrong, or the link out to Spotify. */
@Composable
private fun ShelfFooter(shelf: SpotifyShelfState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val problem = shelf.problem
    Column(
        Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            problem != null -> {
                Text(stringResource(problem.message), color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { scope.launch { shelf.loadMore() } }) { Text(stringResource(R.string.retry)) }
            }
            shelf.hasMore -> {
                CircularProgressIndicator()
                // Reaching the end of the list loads the next page.
                LaunchedEffect(shelf, shelf.nextOffset) { shelf.loadMore() }
            }
            shelf.finishedEmpty ->
                Text(stringResource(R.string.spotify_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val installed = remember(context) { spotifyInstalled(context) }
        OutlinedButton(onClick = { openSpotifyApp(context) }) {
            Text(stringResource(if (installed) R.string.spotify_open else R.string.spotify_get))
        }
    }
}
