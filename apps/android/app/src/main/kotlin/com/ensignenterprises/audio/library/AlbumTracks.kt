package com.ensignenterprises.audio.library

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.Progress
import com.ensignenterprises.audio.api.models.ProgressKind
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.favorites.ServerFavorites
import com.ensignenterprises.audio.playback.enqueueMusic
import com.ensignenterprises.audio.playback.playAlbum
import com.ensignenterprises.audio.playback.playBook
import com.ensignenterprises.audio.playlists.AddToPlaylistDialog
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.newerPosition
import kotlinx.coroutines.launch

@Composable
internal fun CollectionDetail(
    id: String,
    connection: DeviceConnection,
    player: Player?,
    listening: Listening,
) {
    key(id) {
        val scope = rememberCoroutineScope()
        var remote by remember { mutableStateOf<Progress?>(null) }
        var album by remember { mutableStateOf<LibraryAlbumDetail?>(null) }
        var book by remember { mutableStateOf<LibraryBookDetail?>(null) }
        var loading by remember { mutableStateOf(true) }
        var attempt by remember { mutableIntStateOf(0) }
        var invalid by remember { mutableStateOf(false) }
        LaunchedEffect(attempt) {
            loading = true
            val key = id.substringAfter('/')
            if (id.startsWith("book/")) {
                book = loadLibrary { connection.library.getLibraryBook(key) }
                remote = loadLibrary { connection.progress.getProgress(ProgressKind.book, key) }
            } else {
                album = loadLibrary { connection.library.getLibraryAlbum(key) }
            }
            loading = false
        }
        val entry = book?.book?.entry() ?: album?.album?.entry()
        when {
            loading -> LibraryLoading(Modifier.fillMaxWidth())
            entry == null -> LibraryMessage(R.string.tracks_unavailable, { attempt++ })
            else -> {
                val tracks = book?.parts ?: album?.tracks.orEmpty()
                val play: (Int, Long, Boolean) -> Unit = { i, ms, shuffle ->
                    if (player != null) {
                        try {
                            book?.let { player.playBook(it, i, connection.server, ms) }
                            album?.let { player.playAlbum(it, i, connection.server, shuffle) }
                            scope.launch { listening.server.listened(entry) }
                            invalid = false
                        } catch (_: IllegalArgumentException) {
                            invalid = true
                        }
                    }
                }
                val resume = { if (entry.book) newerPosition(listening.history.position(entry), remote) else null }
                val favorites = listening.favorites
                TrackList(entry, tracks, resume, favorites, connection.playlists, player, invalid, play)
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun TrackList(
    entry: ShelfEntry,
    tracks: List<LibraryTrack>,
    resume: () -> BookPosition?,
    favorites: ServerFavorites,
    playlists: PlaylistsApi,
    player: Player?,
    invalid: Boolean,
    play: (Int, Long, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val enabled = player != null
    var adding by remember { mutableStateOf<String?>(null) }
    adding?.let { AddToPlaylistDialog(playlists, it) { adding = null } }
    val kind = if (entry.book) FavoriteKind.book else FavoriteKind.album
    val favorite = favorites.contains(kind, entry.id)
    val savedPart = resume()?.partId
    val index = tracks.indexOfFirst { it.id == savedPart }
    LazyColumn {
        item {
            DetailHeader(entry, favorite) { scope.launch { favorites.toggle(kind, entry.id) } }
            if (invalid) Text(stringResource(R.string.invalid_media), Modifier.padding(16.dp))
            if (tracks.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        val position = resume()
                        val at = tracks.indexOfFirst { it.id == position?.partId }
                        play(at.coerceAtLeast(0), if (at < 0) 0 else position?.positionMs ?: 0, false)
                    }, enabled = enabled, modifier = Modifier.padding(horizontal = 20.dp)) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text(if (index < 0) "Play" else "Resume")
                    }
                    if (!entry.book) {
                        Button(onClick = { play(tracks.indices.random(), 0L, true) }, enabled = enabled) {
                            Text(stringResource(R.string.shuffle))
                        }
                    }
                }
            }
        }
        itemsIndexed(tracks, key = { _, track -> track.id }) { i, track ->
            LibraryRow(
                track.title,
                track.artist,
                DateUtils.formatElapsedTime(track.durationMs / SECOND),
                { play(i, 0L, false) },
                enabled,
            ) {
                val liked = favorites.contains(FavoriteKind.track, track.id)
                IconButton(onClick = { scope.launch { favorites.toggle(FavoriteKind.track, track.id) } }) {
                    FavoriteIcon(liked)
                }
                AddTrackMenu(if (entry.book) null else player, track) { adding = track.id }
            }
            if (entry.book) {
                BookChapters(track, enabled) { play(i, it, false) }
            }
        }
    }
}

@Composable
private fun BookChapters(
    track: LibraryTrack,
    enabled: Boolean,
    play: (Long) -> Unit,
) {
    track.chapters.forEach { chapter ->
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) {
                    play(chapter.startMs)
                }.padding(start = 36.dp, end = 20.dp, top = 14.dp, bottom = 14.dp),
        ) {
            Text(chapter.title, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                DateUtils.formatElapsedTime(chapter.startMs / SECOND),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

private const val SECOND = 1000L

@Composable
private fun DetailHeader(
    entry: ShelfEntry,
    favorite: Boolean,
    toggle: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Cover(entry, Modifier.width(114.dp).aspectRatio(if (entry.book) BOOK_RATIO else 1f))
        Column(Modifier.weight(1f)) {
            Text(entry.title, fontFamily = FontFamily.Serif, fontSize = 23.sp)
            entry.artist?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            IconButton(onClick = toggle) { FavoriteIcon(favorite) }
        }
    }
}

@Composable
private fun FavoriteIcon(favorite: Boolean) {
    if (favorite) {
        Icon(Icons.Default.Favorite, "Remove favorite")
    } else {
        Icon(Icons.Default.FavoriteBorder, "Favorite")
    }
}

@Composable
private fun AddTrackMenu(
    player: Player?,
    track: LibraryTrack,
    playlist: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val enqueue: (Boolean) -> Unit = { next ->
        open = false
        try {
            player?.enqueueMusic(track, next)
        } catch (_: IllegalArgumentException) {
            android.widget.Toast
                .makeText(context, R.string.invalid_media, android.widget.Toast.LENGTH_SHORT)
                .show()
        }
    }
    Box {
        IconButton(onClick = {
            val music = player?.currentMediaItem?.mediaMetadata?.mediaType == MediaMetadata.MEDIA_TYPE_MUSIC
            if (music) open = true else playlist()
        }) {
            Icon(Icons.Default.Add, "Add ${track.title}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val suffix = if (player?.shuffleModeEnabled == true) " (turns off shuffle)" else ""
            DropdownMenuItem(text = { Text("Play next$suffix") }, onClick = { enqueue(true) })
            DropdownMenuItem(text = { Text("Add to queue$suffix") }, onClick = { enqueue(false) })
            DropdownMenuItem(text = { Text(stringResource(R.string.add_to_playlist)) }, onClick = {
                open = false
                playlist()
            })
        }
    }
}
