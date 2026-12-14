package com.ensignenterprises.audio.favorites

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.library.LibraryRow
import com.ensignenterprises.audio.library.ShelfEntry
import com.ensignenterprises.audio.library.shelfRows

@Composable
internal fun FavoritesShelf(
    favorites: ServerFavorites,
    open: (ShelfEntry) -> Unit,
) {
    val shelf = favorites.shelf
    val tracks = favorites.tracks
    LazyColumn {
        if (favorites.failed) item { Message(R.string.favorites_unavailable) }
        if (shelf.isEmpty() && tracks.isEmpty()) item { Message(R.string.empty_shelf) }
        shelfRows(shelf, open)
        items(tracks, key = { "track/" + it.id }) { track ->
            LibraryRow(
                track.title,
                track.collection ?: track.artist,
                DateUtils.formatElapsedTime(track.durationMs / MILLIS),
                { track.collectionEntry()?.let(open) },
            )
        }
    }
}

@Composable
private fun Message(
    @StringRes text: Int,
) = Text(stringResource(text), Modifier.padding(20.dp))

/** The album or book that holds a favorite track, to open it. */
internal fun LibraryTrack.collectionEntry(): ShelfEntry? {
    val title = collection ?: return null
    return bookId?.let { ShelfEntry(it, title, artist, true) } ?: albumId?.let { ShelfEntry(it, title, artist, false) }
}

private const val MILLIS = 1000L
