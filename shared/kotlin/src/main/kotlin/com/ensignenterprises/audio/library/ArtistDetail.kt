package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.platform.LocalNotice
import com.ensignenterprises.audio.playback.ArtistShuffle
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.playTracks
import com.ensignenterprises.audio.playback.playbackTime
import kotlinx.coroutines.delay

@Composable
internal fun ArtistDetail(
    connection: DeviceConnection,
    artistId: String,
    player: PlaybackEngine?,
) {
    var query by rememberSaveable(artistId) { mutableStateOf("") }
    val term = query.trim().takeIf { it.isNotEmpty() }
    val notice = LocalNotice.current
    Column {
        if (player != null) ArtistShuffle(connection.library, player, artistId)
        DetailSearch(query, { query = it })
        key(connection, artistId, term) {
            PagedResults(connection, kept = term == null, fetch = { library, offset ->
                if (offset == 0 && term != null) delay(SEARCH_DELAY)
                library.listLibraryArtistTracks(artistId, offset = offset, q = term).let {
                    it.items to it.nextOffset
                }
            }) { track ->
                LibraryRow(track.title, track.collection, playbackTime(track.durationMs), {
                    try {
                        player?.playTracks(listOf(track), 0, PairedOrigin)
                    } catch (_: IllegalArgumentException) {
                        notice(LibraryText.INVALID_MEDIA)
                    }
                }, player != null)
            }
        }
    }
}
