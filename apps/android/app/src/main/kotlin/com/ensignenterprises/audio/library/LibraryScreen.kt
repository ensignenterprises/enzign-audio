package com.ensignenterprises.audio.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.favorites.FavoritesShelf
import com.ensignenterprises.audio.folders.LibraryFolders
import com.ensignenterprises.audio.folders.LibraryFoldersScreen
import com.ensignenterprises.audio.folders.LibrarySetupScreen
import com.ensignenterprises.audio.folders.rememberFolderSetup
import com.ensignenterprises.audio.folders.rememberLibraryFolders
import com.ensignenterprises.audio.playback.NowPlayingBar
import com.ensignenterprises.audio.playback.rememberPlaybackController
import com.ensignenterprises.audio.playlists.PlaylistsScreen
import com.ensignenterprises.audio.profile.rememberPairedProfile
import com.ensignenterprises.audio.reader.ReaderLibrary
import com.ensignenterprises.audio.streaming.StreamingPages
import com.ensignenterprises.audio.uploads.UploadScreen
import com.ensignenterprises.audio.uploads.Uploads
import com.ensignenterprises.audio.uploads.rememberUploads

@Composable
internal fun LibraryScreen(
    connection: DeviceConnection,
    onForget: () -> Unit,
    forgetFailed: Boolean,
    streaming: StreamingPages = StreamingPages(),
) {
    val listening = rememberListening(connection)
    var attempt by remember { mutableIntStateOf(0) }
    val playback by rememberPlaybackController(attempt)
    val player = playback.controller
    var confirm by remember { mutableStateOf(false) }
    val nav = rememberNavigation()
    val holder = rememberSaveableStateHolder()
    val page = nav.page
    val detail = nav.selected
    BackHandler(detail != null || page != Destination.HOME, onBack = nav::back)
    val folders = rememberLibraryFolders(connection)
    val uploads = rememberUploads(connection)
    val albums = rememberShelf(connection, false, folders.changes + uploads.changes)
    val books = rememberShelf(connection, true, folders.changes + uploads.changes)
    val setup = rememberFolderSetup(connection, folders)
    RefreshOnMore(page, folders, uploads)
    // A device demoted to member while setup is open falls back to the library.
    if (setup.open && folders.isOwner) {
        LibrarySetupScreen(connection.library, folders, setup::finish)
        return
    }
    val fullscreen = fullScreenContent(page, streaming)
    if (fullscreen != null) {
        fullscreen(Modifier.safeDrawingPadding())
        return
    }
    Scaffold(topBar = { LibraryHeader(nav) }, bottomBar = {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            if (playback.failed) LibraryMessage(R.string.playback_unavailable, { attempt++ })
            if (forgetFailed) Text(stringResource(R.string.pairing_removal_failed), Modifier.padding(16.dp))
            if (player != null) NowPlayingBar(player, connection.progress)
            LibraryTabs(page, nav::navigate)
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (detail != null) {
                CollectionDetail(detail, connection, player, listening)
            } else {
                holder.SaveableStateProvider(page.name) {
                    LibraryPage(
                        nav,
                        albums,
                        books,
                        connection,
                        listening,
                        folders,
                        uploads,
                        player,
                        streaming,
                    ) {
                        confirm = true
                    }
                }
            }
        }
    }
    if (confirm) ForgetDialog(onForget) { confirm = false }
}

private fun fullScreenContent(
    page: Destination,
    streaming: StreamingPages,
): (@Composable (Modifier) -> Unit)? =
    when (page) {
        Destination.READER -> ({ ReaderLibrary(it) })
        Destination.SPOTIFY -> streaming.spotify
        Destination.APPLE_MUSIC -> streaming.appleMusic
        else -> null
    }

@Composable
@Suppress("LongParameterList")
private fun LibraryPage(
    nav: LibraryNavigation,
    albums: ShelfPage,
    books: ShelfPage,
    connection: DeviceConnection,
    listening: Listening,
    folders: LibraryFolders,
    uploads: Uploads,
    player: Player?,
    streaming: StreamingPages,
    forget: () -> Unit,
) {
    when (nav.page) {
        Destination.HOME -> HomeShelf(albums, books, listening.server, nav::open, nav::navigate)
        Destination.ALBUMS -> AlbumShelf(albums, nav::open)
        Destination.STORIES -> SpokenShelves(books, nav::open) { nav.navigate(Destination.READER) }
        Destination.RECENT -> SavedShelf(listening.server.recent, nav::open)
        Destination.FAVORITES -> FavoritesShelf(listening.favorites, nav::open)
        Destination.PLAYLISTS -> PlaylistsScreen(connection, player)
        Destination.MORE -> MorePage(nav, connection, folders, uploads, player, streaming, forget)
        Destination.FOLDERS -> LibraryFoldersScreen(connection.library, folders)
        Destination.TRACKS -> MusicBrowser(connection, player)
        Destination.UPLOAD -> UploadScreen(uploads)
        Destination.ARTISTS -> Artists(connection, nav::search)
        Destination.SEARCH -> Search(connection, nav.query, { nav.query = it }, nav::open)
        Destination.READER, Destination.SPOTIFY, Destination.APPLE_MUSIC -> Unit
    }
}

// A failed admin check hides folder settings; try again when More opens.
@Composable
private fun RefreshOnMore(
    page: Destination,
    folders: LibraryFolders,
    uploads: Uploads,
) {
    LaunchedEffect(folders, page) {
        if (page == Destination.MORE) {
            folders.refreshIfUnavailable()
            uploads.refresh()
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun MorePage(
    nav: LibraryNavigation,
    connection: DeviceConnection,
    folders: LibraryFolders,
    uploads: Uploads,
    player: Player?,
    streaming: StreamingPages,
    forget: () -> Unit,
) {
    MoreScreen(
        nav::navigate,
        forget,
        folders.isOwner,
        uploads.allowed,
        rememberPairedProfile(connection).value,
        listOfNotNull(
            Destination.SPOTIFY.takeIf { streaming.spotify != null },
            Destination.APPLE_MUSIC.takeIf { streaming.appleMusic != null },
        ),
        handoff = { if (player != null) QueueHandoff(connection.progress, player) },
    )
}

@Composable
private fun LibraryHeader(nav: LibraryNavigation) {
    Row(
        Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (nav.showBack) IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(
            if (nav.selected == null) nav.page.label else nav.title,
            Modifier.weight(1f).padding(6.dp),
            fontFamily = FontFamily.Serif,
            fontSize = if (nav.showBack) 26.sp else 36.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (nav.page != Destination.SEARCH) {
            IconButton(onClick = { nav.search() }) { Icon(Icons.Default.Search, "Search") }
        }
    }
}

@Composable
private fun ForgetDialog(
    onForget: () -> Unit,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.pair_again)) },
        text = { Text(stringResource(R.string.pair_again_confirmation)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                onForget()
            }) { Text(stringResource(R.string.pair_again)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
