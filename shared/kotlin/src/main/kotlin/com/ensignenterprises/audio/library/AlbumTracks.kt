package com.ensignenterprises.audio.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.models.FavoriteKind
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.Progress
import com.ensignenterprises.audio.api.models.ProgressKind
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.downloads.DownloadButton
import com.ensignenterprises.audio.downloads.SavedKind
import com.ensignenterprises.audio.favorites.ServerFavorites
import com.ensignenterprises.audio.platform.LocalNotice
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.enqueueMusic
import com.ensignenterprises.audio.playback.playAlbum
import com.ensignenterprises.audio.playback.playBook
import com.ensignenterprises.audio.playback.playbackTime
import com.ensignenterprises.audio.playlists.AddToPlaylistDialog
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.newerPosition
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The server's place in a book. Without an answer soon, this device's own place has to do. */
private suspend fun DeviceConnection.bookProgress(id: String): Progress? =
    withTimeoutOrNull(PROGRESS_PATIENCE_MS) { loadLibrary { progress.getProgress(ProgressKind.book, id) } }

private const val PROGRESS_PATIENCE_MS = 3_000L

@Composable
@Suppress("LongParameterList", "LongMethod")
internal fun CollectionDetail(
    id: String,
    connection: DeviceConnection,
    player: PlaybackEngine?,
    listening: Listening,
    moves: LibraryMoves?,
    moved: (String, ShelfEntry) -> Unit,
    gone: () -> Unit,
) {
    key(id) {
        val scope = rememberCoroutineScope()
        var remote by remember { mutableStateOf<Progress?>(null) }
        var album by remember { mutableStateOf<LibraryAlbumDetail?>(null) }
        var book by remember { mutableStateOf<LibraryBookDetail?>(null) }
        var loading by remember { mutableStateOf(true) }
        var attempt by remember { mutableIntStateOf(0) }
        var invalid by remember { mutableStateOf(false) }
        val deletes = rememberDeletes(connection, gone) { attempt++ }
        LaunchedEffect(attempt) {
            loading = true
            val key = id.substringAfter('/')
            if (id.startsWith("book/")) {
                // Another device may have listened further, so the book opens only once that is known.
                remote = connection.bookProgress(key)
                connection.savedFirst({ it.getLibraryBook(key) }, gone = { book = null }) {
                    book = it
                    loading = false
                }
            } else {
                connection.savedFirst({ it.getLibraryAlbum(key) }, gone = { album = null }) {
                    album = it
                    loading = false
                }
            }
            loading = false
        }
        val entry = book?.book?.entry() ?: album?.album?.entry()
        when {
            loading -> LibraryLoading(Modifier.fillMaxWidth())
            entry == null -> LibraryMessage(LibraryText.TRACKS_UNAVAILABLE, { attempt++ })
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
                val resume = {
                    book?.let { newerPosition(listening.history.position(entry.id), remote) }
                }
                val favorites = listening.favorites
                val download: @Composable () -> Unit = { DownloadCollection(entry, connection) }
                TrackList(
                    entry,
                    tracks,
                    resume,
                    favorites,
                    connection.playlists,
                    player,
                    invalid,
                    deletes,
                    play,
                    download,
                ) {
                    moves?.let { MoveCollection(entry, connection.library, it) { to -> moved(id, to) } }
                }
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
    player: PlaybackEngine?,
    invalid: Boolean,
    deletes: DeviceDeletes?,
    play: (Int, Long, Boolean) -> Unit,
    download: @Composable () -> Unit,
    moveButton: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val enabled = player != null
    var adding by remember { mutableStateOf<String?>(null) }
    adding?.let { AddToPlaylistDialog(playlists, it) { adding = null } }
    val kind = if (entry.book) FavoriteKind.book else FavoriteKind.album
    val favorite = favorites.contains(kind, entry.id)
    var query by rememberSaveable { mutableStateOf("") }
    val visible =
        remember(tracks, query) {
            tracks.withIndex().filter { (_, track) -> track.matchesDetail(query) }
        }
    val savedPart = resume()?.partId
    val index = tracks.indexOfFirst { it.id == savedPart }
    LazyColumn {
        item {
            DetailHeader(entry, favorite, { scope.launch { favorites.toggle(kind, entry.id) } }, moveButton)
            if (invalid) Text(LibraryText.INVALID_MEDIA, Modifier.padding(16.dp))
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
                            Text(LibraryText.SHUFFLE)
                        }
                    }
                }
                download()
                deletes?.let { DeleteActions(it, tracks) }
            }
        }
        item { DetailSearch(query, { query = it }, if (entry.book) "Search parts and chapters" else "Search tracks") }
        if (visible.isEmpty() && query.isNotBlank()) item { Text("No matching tracks", Modifier.padding(20.dp)) }
        itemsIndexed(visible, key = { _, entry -> entry.value.id }) { _, (i, track) ->
            LibraryRow(
                track.title,
                track.artist,
                playbackTime(track.durationMs),
                { play(i, 0L, false) },
                enabled,
            ) {
                TrackActions(track, favorites, player.takeUnless { entry.book }, deletes) { adding = track.id }
            }
            if (entry.book) {
                BookChapters(track, enabled) { play(i, it, false) }
            }
        }
    }
}

@Composable
private fun TrackActions(
    track: LibraryTrack,
    favorites: ServerFavorites,
    player: PlaybackEngine?,
    deletes: DeviceDeletes?,
    playlist: () -> Unit,
) {
    if (deletes?.editing == true) return DeleteTrackButton(deletes, track)
    val scope = rememberCoroutineScope()
    IconButton(onClick = { scope.launch { favorites.toggle(FavoriteKind.track, track.id) } }) {
        FavoriteIcon(favorites.contains(FavoriteKind.track, track.id))
    }
    AddTrackMenu(player, track, playlist)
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
                playbackTime(chapter.startMs),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun DetailHeader(
    entry: ShelfEntry,
    favorite: Boolean,
    toggle: () -> Unit,
    moveButton: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Cover(entry, 114.dp)
        Column(Modifier.weight(1f)) {
            Text(entry.title, fontFamily = FontFamily.Serif, fontSize = 23.sp)
            entry.artist?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = toggle) { FavoriteIcon(favorite) }
                moveButton()
            }
        }
    }
}

@Composable
private fun DownloadCollection(
    entry: ShelfEntry,
    connection: DeviceConnection,
) {
    val downloads = connection.downloads ?: return
    DownloadButton(downloads, if (entry.book) SavedKind.BOOK else SavedKind.ALBUM, entry.id)
}

@Composable
private fun MoveCollection(
    entry: ShelfEntry,
    library: LibraryApi,
    moves: LibraryMoves,
    moved: (ShelfEntry) -> Unit,
) {
    val kind = if (entry.book) LibraryApi.KindMoveLibraryItem.book else LibraryApi.KindMoveLibraryItem.album
    val to = if (entry.book) LibraryKind.music else LibraryKind.spoken
    val notice = LocalNotice.current
    MoveButton(entry.title, to, enabled = !moves.busy) {
        moves.move(kind, entry.id, to, { notice(LibraryText.MOVE_FAILED) }) { id ->
            // A story can return to an album with another name.
            val there =
                loadLibrary {
                    if (entry.book) {
                        library.getLibraryAlbum(id).album.entry()
                    } else {
                        library.getLibraryBook(id).book.entry()
                    }
                }
            moved(there ?: ShelfEntry(id, entry.title, entry.artist, !entry.book))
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
    player: PlaybackEngine?,
    track: LibraryTrack,
    playlist: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val notice = LocalNotice.current
    val enqueue: (Boolean) -> Unit = { next ->
        open = false
        try {
            player?.enqueueMusic(track, next)
        } catch (_: IllegalArgumentException) {
            notice(LibraryText.INVALID_MEDIA)
        }
    }
    Box {
        IconButton(onClick = {
            val music = player?.currentProgress()?.item?.music == true
            if (music) open = true else playlist()
        }) {
            Icon(Icons.Default.Add, "Add ${track.title}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val suffix = if (player?.currentProgress()?.shuffle == true) " (turns off shuffle)" else ""
            DropdownMenuItem(text = { Text("Play next$suffix") }, onClick = { enqueue(true) })
            DropdownMenuItem(text = { Text("Add to queue$suffix") }, onClick = { enqueue(false) })
            DropdownMenuItem(text = { Text(LibraryText.ADD_TO_PLAYLIST) }, onClick = {
                open = false
                playlist()
            })
        }
    }
}
