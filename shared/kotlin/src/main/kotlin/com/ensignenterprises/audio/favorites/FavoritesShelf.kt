package com.ensignenterprises.audio.favorites

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.library.LibraryRow
import com.ensignenterprises.audio.library.LibraryText
import com.ensignenterprises.audio.library.ShelfEntry
import com.ensignenterprises.audio.library.shelfRows
import com.ensignenterprises.audio.platform.LocalNotice
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.playTracks
import com.ensignenterprises.audio.playback.playbackTime

@Composable
internal fun FavoritesShelf(
    favorites: ServerFavorites,
    player: PlaybackEngine?,
    open: (ShelfEntry) -> Unit,
) {
    val notice = LocalNotice.current
    val shelf = favorites.shelf
    val tracks = favorites.tracks
    LazyColumn {
        if (favorites.failed) item { Message(LibraryText.FAVORITES_UNAVAILABLE) }
        if (shelf.isEmpty() && tracks.isEmpty()) item { Message(LibraryText.EMPTY_SHELF) }
        shelfRows(shelf, open)
        itemsIndexed(tracks, key = { _, track -> "track/" + track.id }) { _, track ->
            LibraryRow(
                track.title,
                track.collection ?: track.artist,
                playbackTime(track.durationMs),
                {
                    // Spoken parts open their story, which knows where to go on.
                    if (track.bookId != null || player == null) {
                        track.collectionEntry()?.let(open)
                    } else {
                        val songs = tracks.filter { it.bookId == null }
                        try {
                            player.playTracks(songs, songs.indexOf(track), PairedOrigin)
                        } catch (_: IllegalArgumentException) {
                            notice(LibraryText.INVALID_MEDIA)
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun Message(text: String) = Text(text, Modifier.padding(20.dp))

/** The album or book that holds a favorite track, to open it. */
internal fun LibraryTrack.collectionEntry(): ShelfEntry? {
    val title = collection ?: return null
    return bookId?.let { ShelfEntry(it, title, artist, true) } ?: albumId?.let { ShelfEntry(it, title, artist, false) }
}
