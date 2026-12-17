package com.ensignenterprises.audio.playback

import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.library.loadLibrary
import java.io.IOException

@Composable
internal fun ArtistShuffle(
    api: LibraryApi,
    player: PlaybackEngine,
    artistId: String,
    currentId: String? = null,
) {
    var loading by remember(artistId, currentId) { mutableStateOf(false) }
    var error by remember(artistId, currentId) { mutableStateOf<String?>(null) }
    LaunchedEffect(artistId, currentId, loading) {
        if (!loading) return@LaunchedEffect
        val tracks = loadLibrary { api.artistMusic(artistId) }
        loading = false
        if (currentId != null && player.currentProgress().item?.id != currentId) return@LaunchedEffect
        error =
            when {
                tracks == null -> "Couldn’t load artist. Try again."
                tracks.isEmpty() -> "No songs for this artist."
                else -> player.shuffleArtist(tracks, currentId)
            }
    }
    TextButton(enabled = !loading, onClick = {
        error = null
        loading = true
    }) {
        Icon(ShuffleIcon, null)
        Text(if (loading) " Loading songs…" else " Shuffle this artist")
    }
    error?.let { Text(it) }
}

private fun PlaybackEngine.shuffleArtist(
    tracks: List<LibraryTrack>,
    currentId: String?,
): String? =
    try {
        val start = tracks.indices.filter { tracks[it].id != currentId }.randomOrNull() ?: 0
        playTracks(tracks, start, PairedOrigin, shuffle = true)
        null
    } catch (_: IllegalArgumentException) {
        "Couldn’t play this artist."
    }

internal suspend fun LibraryApi.artistMusic(artistId: String): List<LibraryTrack> {
    val tracks = linkedMapOf<String, LibraryTrack>()
    var offset = 0
    do {
        val page = listLibraryArtistTracks(artistId, offset = offset)
        page.items.filter { it.bookId == null && it.artistId == artistId }.forEach { tracks[it.id] = it }
        val next = page.nextOffset ?: break
        if (next <= offset) throw IOException("Invalid artist page")
        offset = next
    } while (true)
    return tracks.values.toList()
}
