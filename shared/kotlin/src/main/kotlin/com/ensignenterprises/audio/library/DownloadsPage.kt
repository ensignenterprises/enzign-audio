package com.ensignenterprises.audio.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.downloads.DownloadsScreen
import com.ensignenterprises.audio.downloads.SavedKind
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playlists.PlaylistDetailScreen

/** The downloads, whose albums and stories open in the library's own pages. */
@Composable
internal fun DownloadsPage(
    connection: DeviceConnection,
    player: PlaybackEngine?,
    nav: LibraryNavigation,
) {
    val downloads = connection.downloads ?: return
    var playlist by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(playlist != null) { playlist = null }
    val open = playlist
    if (open != null) {
        PlaylistDetailScreen(connection, open, player) { playlist = null }
    } else {
        DownloadsScreen(downloads) {
            if (it.kind == SavedKind.PLAYLIST) playlist = it.id else nav.open(it.key, it.title)
        }
    }
}
