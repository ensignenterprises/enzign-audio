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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.favorites.FavoritesShelf
import com.ensignenterprises.audio.favorites.ServerFavorites
import com.ensignenterprises.audio.folders.LibraryFolders
import com.ensignenterprises.audio.folders.LibraryFoldersScreen
import com.ensignenterprises.audio.folders.LibrarySetupScreen
import com.ensignenterprises.audio.folders.rememberFolderSetup
import com.ensignenterprises.audio.folders.rememberLibraryFolders
import com.ensignenterprises.audio.playback.NowPlayingBar
import com.ensignenterprises.audio.playback.rememberPlaybackController
import com.ensignenterprises.audio.playlists.PlaylistsScreen
import com.ensignenterprises.audio.profile.rememberPairedProfile
import com.ensignenterprises.audio.progress.ServerListening
import com.ensignenterprises.audio.reader.ReaderLibrary

@Composable
internal fun LibraryScreen(
    connection: DeviceConnection,
    onForget: () -> Unit,
    forgetFailed: Boolean,
) {
    val context = LocalContext.current.applicationContext
    val history =
        remember(connection) {
            ListeningHistory(context.getSharedPreferences("shelf-" + connection.libraryKey, 0))
        }
    val favorites =
        remember(connection) {
            ServerFavorites(connection.favorites, { history.deviceFavorites }, history::forgetDeviceFavorites)
        }
    LaunchedEffect(favorites) { favorites.refresh() }
    val listening =
        remember(connection) {
            val preferences = context.getSharedPreferences("shelf-" + connection.libraryKey, 0)
            ServerListening(connection.progress, history, preferences)
        }
    LaunchedEffect(listening) { listening.refresh() }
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
    val albums = rememberShelf(connection, false, folders.changes)
    val books = rememberShelf(connection, true, folders.changes)
    val setup = rememberFolderSetup(connection, folders)
    // A failed admin check hides folder settings; try again when More opens.
    LaunchedEffect(folders, page) { if (page == Destination.MORE) folders.refreshIfUnavailable() }
    // A device demoted to member while setup is open falls back to the library.
    if (setup.open && folders.isOwner) {
        LibrarySetupScreen(connection.library, folders, setup::finish)
        return
    }
    if (page == Destination.READER) {
        ReaderLibrary(Modifier.safeDrawingPadding())
        return
    }
    Scaffold(topBar = {
        LibraryHeader(
            if (detail == null) page.label else nav.title,
            if (nav.showBack) nav::back else null,
            if (page == Destination.SEARCH) null else ({ nav.search() }),
        )
    }, bottomBar = {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            if (playback.failed) LibraryMessage(R.string.playback_unavailable, { attempt++ })
            if (forgetFailed) Text(stringResource(R.string.pairing_removal_failed), Modifier.padding(16.dp))
            if (player != null) NowPlayingBar(player)
            LibraryTabs(page, nav::navigate)
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (detail != null) {
                CollectionDetail(detail, connection, player, Listening(history, listening, favorites))
            } else {
                holder.SaveableStateProvider(page.name) {
                    LibraryPage(nav, albums, books, connection, listening, folders, favorites, player) { confirm = true }
                }
            }
        }
    }
    if (confirm) ForgetDialog(onForget) { confirm = false }
}

@Composable
@Suppress("LongParameterList")
private fun LibraryPage(
    nav: LibraryNavigation,
    albums: ShelfPage,
    books: ShelfPage,
    connection: DeviceConnection,
    listening: ServerListening,
    folders: LibraryFolders,
    favorites: ServerFavorites,
    player: Player?,
    forget: () -> Unit,
) {
    when (nav.page) {
        Destination.HOME -> HomeShelf(albums, books, listening, nav::open, nav::navigate)
        Destination.ALBUMS -> AlbumShelf(albums, nav::open)
        Destination.STORIES -> StoryShelf(books, nav::open) { nav.navigate(Destination.READER) }
        Destination.RECENT -> SavedShelf(listening.recent, nav::open)
        Destination.FAVORITES -> FavoritesShelf(favorites, nav::open)
        Destination.PLAYLISTS -> PlaylistsScreen(connection, player)
        Destination.MORE -> MoreScreen(nav::navigate, forget, folders.isOwner, rememberPairedProfile(connection).value)
        Destination.FOLDERS -> LibraryFoldersScreen(connection.library, folders)
        Destination.ARTISTS -> Artists(connection, nav::search)
        Destination.SEARCH -> Search(connection, nav.query, { nav.query = it }, nav::open)
        Destination.READER -> Unit
    }
}

@Composable
private fun LibraryHeader(
    title: String,
    back: (() -> Unit)?,
    search: (() -> Unit)?,
) {
    Row(
        Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(
            title,
            Modifier.weight(1f).padding(6.dp),
            fontFamily = FontFamily.Serif,
            fontSize = if (back == null) 36.sp else 26.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (search != null) IconButton(onClick = search) { Icon(Icons.Default.Search, "Search") }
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
