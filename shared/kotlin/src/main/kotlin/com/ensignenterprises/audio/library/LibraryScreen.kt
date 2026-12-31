package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.ServerFit
import com.ensignenterprises.audio.favorites.FavoritesShelf
import com.ensignenterprises.audio.folders.LibraryFolders
import com.ensignenterprises.audio.folders.LibraryFoldersScreen
import com.ensignenterprises.audio.folders.LibrarySetupScreen
import com.ensignenterprises.audio.folders.rememberFolderSetup
import com.ensignenterprises.audio.folders.rememberLibraryFolders
import com.ensignenterprises.audio.home.HomePage
import com.ensignenterprises.audio.home.OfflineNotice
import com.ensignenterprises.audio.home.ServerFitNotice
import com.ensignenterprises.audio.home.rememberServerFit
import com.ensignenterprises.audio.licenses.LicenseText
import com.ensignenterprises.audio.licenses.LicensesScreen
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.playback.NowPlayingBar
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.PlaybackSession
import com.ensignenterprises.audio.playback.SleepControl
import com.ensignenterprises.audio.playback.rememberVoiceCleanup
import com.ensignenterprises.audio.playlists.PlaylistsScreen
import com.ensignenterprises.audio.profile.ProfileMenu
import com.ensignenterprises.audio.reader.LocalReader
import com.ensignenterprises.audio.reader.ReaderLibrary
import com.ensignenterprises.audio.reader.ReaderNavigation
import com.ensignenterprises.audio.reader.ReadingMiniPlayer
import com.ensignenterprises.audio.streaming.StreamingPages
import com.ensignenterprises.audio.updates.UpdateNotice
import com.ensignenterprises.audio.updates.Updates
import com.ensignenterprises.audio.updates.UpdatesScreen
import com.ensignenterprises.audio.updates.rememberUpdates
import com.ensignenterprises.audio.uploads.AudioPicker
import com.ensignenterprises.audio.uploads.UploadScreen
import com.ensignenterprises.audio.uploads.rememberUploads

@Composable
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
internal fun LibraryScreen(
    connection: DeviceConnection,
    profileMenu: ProfileMenu,
    playback: PlaybackSession,
    timer: SleepControl,
    retryPlayback: () -> Unit = {},
    streaming: StreamingPages = StreamingPages(),
    wideNavigation: Boolean = false,
    audioPicker: AudioPicker,
) {
    val listening = rememberListening(connection)
    val player = playback.engine
    val cleanup = player?.let { rememberVoiceCleanup(it, connection) }
    val nav = rememberNavigation()
    val holder = rememberSaveableStateHolder()
    val narration = LocalReader.current.narration
    ReaderNavigation(narration, player) { nav.navigate(Destination.READER) }
    val page = nav.page
    val detail = nav.selected
    BackHandler(detail != null || page != Destination.HOME, onBack = nav::back)
    // Another device may have played something since this page was last open.
    LaunchedEffect(listening, page, detail == null) {
        if (detail != null) return@LaunchedEffect
        when (page) {
            Destination.HOME, Destination.RECENT -> listening.server.refresh()
            Destination.FAVORITES -> listening.favorites.refresh()
            else -> Unit
        }
    }
    val folders = rememberLibraryFolders(connection)
    val fit = rememberServerFit(connection)
    val updates = rememberUpdates(connection, folders.isOwner)
    LaunchedEffect(connection) { connection.downloads?.start() }
    val uploads = rememberUploads(connection)
    val savedImports = audioPicker.rememberSaved()
    LaunchedEffect(uploads, page) {
        // Only the first time counts, unless the library didn't answer then.
        if (connection.onDevice) uploads.resume(savedImports)
        if (page == Destination.MORE || page == Destination.UPLOADS) uploads.refresh()
    }
    val moves = remember(connection) { LibraryMoves(connection.library, connection.scope) }
    val reload = folders.changes + uploads.changes + moves.changes
    // Invalidate saved pages before launching the list loads for this change.
    LaunchedEffect(connection, reload) { if (reload > 0) connection.libraryChanged() }
    // Recents and favorites drop what was deleted, and follow what was moved.
    LaunchedEffect(uploads.changes, moves.changes) { if (uploads.changes + moves.changes > 0) listening.refresh() }
    val songs = remember(connection) { SongLists(connection) }
    val albums = rememberShelf(connection, false, reload)
    val books = rememberShelf(connection, true, reload)
    val setup = rememberFolderSetup(connection, folders)
    // A failed admin check hides folder settings; try again when More opens.
    LaunchedEffect(folders, page) { if (page == Destination.MORE) folders.refreshIfUnavailable() }
    // A device demoted to member while setup is open falls back to the library.
    if (setup.open && folders.isOwner) {
        LibrarySetupScreen(connection.library, folders, setup::finish)
        return
    }
    if (profileMenu.ShowHousehold()) return
    val fullscreen: (@Composable (Modifier) -> Unit)? =
        when (page) {
            Destination.READER -> { modifier ->
                ReaderLibrary(
                    modifier,
                    onBack = (nav::back).takeIf { wideNavigation },
                    // Books read on the device have their own shelf, with or without a server.
                    api = connection.ebooks.takeUnless { connection.onDevice },
                    libraryKey = connection.libraryKey.takeUnless { connection.onDevice },
                    sharedBooks = connection.sharedBooks,
                    owner = folders.isOwner && !connection.onDevice,
                )
            }
            Destination.SPOTIFY -> streaming.spotify
            Destination.APPLE_MUSIC -> streaming.appleMusic
            else -> null
        }
    if (fullscreen != null) {
        fullscreen(Modifier.safeDrawingPadding())
    } else {
        LibraryLayout(
            nav,
            wideNavigation,
            header = { LibraryHeader(nav, connection.onDevice) },
            player = {
                if (playback.failed) LibraryMessage(LibraryText.PLAYBACK_UNAVAILABLE, retryPlayback)
                Column {
                    if (narration.document != null) ReadingMiniPlayer(narration)
                    if (player != null) {
                        NowPlayingBar(
                            player,
                            connection,
                            timer,
                            cleanup,
                            moves.takeIf { folders.isOwner },
                            nav::open,
                        )
                    }
                }
            },
        ) {
            if (detail != null) {
                LibraryDetail(detail, connection, player, listening, books, moves.takeIf { folders.isOwner }, nav)
            } else {
                holder.SaveableStateProvider(page.name) {
                    if (page == Destination.UPLOADS) {
                        UploadScreen(uploads, audioPicker) {
                            if (connection.onDevice) uploads.resume(savedImports)
                            uploads.retry()
                        }
                    } else if (page == Destination.LICENSES) {
                        LicensesScreen(nav::open)
                    } else if (page == Destination.UPDATES) {
                        UpdatesScreen(updates)
                    } else if (page == Destination.DOWNLOADS) {
                        DownloadsPage(connection, player, nav)
                    } else {
                        LibraryPage(
                            nav,
                            albums,
                            books,
                            connection,
                            listening,
                            folders,
                            player,
                            streaming,
                            profileMenu,
                            uploads.allowed,
                            songs,
                            reload,
                            fit,
                            updates,
                            audioPicker.steps,
                        )
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun LibraryDetail(
    detail: String,
    connection: DeviceConnection,
    player: PlaybackEngine?,
    listening: Listening,
    books: ShelfPage,
    moves: LibraryMoves?,
    nav: LibraryNavigation,
) {
    val id = detail.substringAfter('/')
    when (detail.substringBefore('/')) {
        "artist" -> ArtistDetail(connection, id, player)
        "author-for" -> StoryAuthorDetail(connection, id, books, nav::open)
        "license" -> LicenseText(id)
        "story-folder" ->
            StoryFolderDetail(connection, id.substringBefore('/'), id.substringAfter('/'), player, listening)
        else ->
            CollectionDetail(detail, connection, player, listening, moves, nav::replace) {
                // They may have moved on while it was being deleted.
                if (nav.selected == detail) nav.back()
            }
    }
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
    player: PlaybackEngine?,
    streaming: StreamingPages,
    profileMenu: ProfileMenu,
    canUpload: Boolean,
    songs: SongLists,
    changes: Int,
    fit: ServerFit,
    updates: Updates,
    importSteps: List<String>,
) {
    when (nav.page) {
        Destination.HOME ->
            HomePage(albums, books, listening.server, nav, connection.onDevice, importSteps) {
                UpdateNotice(updates) { nav.navigate(Destination.UPDATES) }
                ServerFitNotice(fit, folders.isOwner) { nav.navigate(Destination.UPDATES) }
                OfflineNotice(connection.downloads, fit, listOf(albums, books)) { nav.navigate(Destination.DOWNLOADS) }
            }
        Destination.ALBUMS -> AlbumShelf(albums, nav::open)
        Destination.STORIES ->
            SpokenShelves(
                books,
                nav::open,
                browseFolders = { nav.navigate(Destination.STORY_FOLDERS) },
                read = { nav.navigate(Destination.READER) },
                seriesButton = { SeriesPlayButton(it, connection, listening, player) },
            )
        Destination.RECENT -> SavedShelf(listening.server.recent, nav::open)
        Destination.FAVORITES -> FavoritesShelf(listening.favorites, player, nav::open)
        Destination.PLAYLISTS -> PlaylistsScreen(connection, player)
        Destination.MORE ->
            MoreScreen(
                nav::navigate,
                folders.isOwner,
                canUpload,
                profile = { profileMenu.Picker() },
                household = { profileMenu.HouseholdLink() },
                streaming =
                    listOfNotNull(
                        Destination.SPOTIFY.takeIf { streaming.spotify != null },
                        Destination.APPLE_MUSIC.takeIf { streaming.appleMusic != null },
                    ),
                handoff = { if (player != null) QueueHandoff(connection.progress, player) },
                onDevice = connection.onDevice,
                connectsAway = connection.record.remote != null,
                updatable = updates.possible,
            )
        Destination.FOLDERS -> LibraryFoldersScreen(connection.library, folders)
        Destination.SONGS, Destination.TRACKS, Destination.STORY_FOLDERS ->
            key(changes) { FolderAudioBrowser(songs, player, nav.page, changes) }
        Destination.ARTISTS -> Artists(connection) { nav.open("artist/${it.id}", it.name) }
        Destination.SEARCH -> Search(connection, nav.query, { nav.query = it }, nav::open)
        Destination.READER,
        Destination.SPOTIFY,
        Destination.APPLE_MUSIC,
        Destination.UPLOADS,
        Destination.LICENSES,
        Destination.DOWNLOADS,
        Destination.UPDATES,
        -> Unit
    }
}

@Composable
private fun LibraryHeader(
    nav: LibraryNavigation,
    onDevice: Boolean,
) {
    Row(
        Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (nav.showBack) IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(
            if (nav.selected == null) nav.page.label(onDevice) else nav.title,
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
