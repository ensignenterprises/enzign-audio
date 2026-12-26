package com.ensignenterprises.audio.applemusic

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.streaming.privateArtworkLoader
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val ArtworkShape = RoundedCornerShape(4.dp)
private const val ROW_ARTWORK = 56

/** One tab's rows, loaded a page at a time. */
internal class AppleMusicShelfState(
    private val shelf: AppleMusicShelf,
    private val library: AppleMusicLibrary,
) {
    val items = mutableStateListOf<AppleMusicItem>()

    /** Kept here, so that closing a playlist finds the list where it was. */
    val place = LazyListState()
    var problem by mutableStateOf<AppleMusicLoadProblem?>(null)
        private set
    var hasMore by mutableStateOf(true)
        private set
    private var next: String? = null
    private val loading = Mutex()

    // Returning to a tab while a cancelled blocking call finishes must still load the shelf.
    suspend fun loadMore() {
        loading.withLock {
            if (!hasMore) return
            problem = null
            when (val page = library.load(shelf, next)) {
                is AppleMusicLoad.Loaded -> {
                    val seen = items.mapTo(mutableSetOf()) { it.id }
                    items += page.items.filter { row -> seen.add(row.id) }
                    hasMore = page.next != null && page.next != next
                    next = page.next
                }
                is AppleMusicLoad.Failed -> problem = page.problem
            }
        }
    }
}

/** The signed-in user's Apple Music library playlists and albums, each opening its songs. */
@Composable
internal fun AppleMusicLibraryView(
    library: AppleMusicLibrary,
    playback: AppleMusicPlayback,
    signOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val artworkLoader = remember(context) { privateArtworkLoader(context.applicationContext) }
    DisposableEffect(artworkLoader) { onDispose(artworkLoader::shutdown) }
    var opened by rememberSaveable(stateSaver = OpenedSaver) { mutableStateOf<AppleMusicItem?>(null) }
    var selected by rememberSaveable { mutableStateOf<AppleMusicShelf?>(AppleMusicShelf.PLAYLISTS) }
    var notice by remember { mutableStateOf<Int?>(null) }
    val nowPlaying by playback.nowPlaying.collectAsState()
    val shelves = remember(library) { AppleMusicShelf.entries.associateWith { AppleMusicShelfState(it, library) } }
    val played = { playable: Boolean -> notice = if (playable) null else R.string.apple_music_cannot_play }
    Column(modifier.fillMaxSize()) {
        val collection = opened
        if (collection == null) {
            ShelvesHeader(signOut)
            PrimaryTabRow(selectedTabIndex = selected?.ordinal ?: AppleMusicShelf.entries.size) {
                AppleMusicShelf.entries.forEach { tab ->
                    Tab(tab == selected, onClick = { selected = tab }, text = { Text(stringResource(tab.label)) })
                }
                Tab(
                    selected == null,
                    onClick = { selected = null },
                    text = { Text(stringResource(R.string.apple_music_catalog)) },
                )
            }
            val shelf = selected?.let(shelves::getValue)
            if (shelf == null) {
                AppleMusicCatalog(library, artworkLoader, { played(playback.play(it)) }, Modifier.weight(1f))
            } else {
                LazyColumn(Modifier.weight(1f), state = shelf.place) {
                    items(shelf.items, key = { it.id }) { item -> AppleMusicRow(item, artworkLoader) { opened = item } }
                    item { ShelfFooter(shelf) }
                }
            }
        } else {
            val songs = remember(library, collection.id) { AppleMusicSongs { library.songs(collection, it) } }
            val actions =
                AppleMusicSongsActions(
                    // A playlist the user never shared has no catalogue ID, but its songs do.
                    playAll =
                        {
                            val all = songs.songs.orEmpty()
                            played(playback.play(collection) || playback.play(all, all.firstPlayable()))
                        }.takeIf { collection.catalogId != null || songs.songs != null },
                    play = { list, index -> played(playback.play(list, index)) },
                    shuffle =
                        songs.songs?.takeIf { collection.kind == AppleMusicKind.PLAYLIST }?.let { all ->
                            { played(playback.shuffle(all)) }
                        },
                    close = {
                        opened = null
                        notice = null
                    },
                )
            AppleMusicSongsView(collection.title, songs, artworkLoader, actions, Modifier.weight(1f))
        }
        notice?.let { Text(stringResource(it), Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
        nowPlaying?.let { AppleMusicPlayerBar(it, artworkLoader, playback::togglePause) }
    }
}

private val OpenedSaver =
    mapSaver<AppleMusicItem?>(
        save = { item ->
            item
                ?.run {
                    mapOf(
                        "id" to id,
                        "kind" to kind.name,
                        "title" to title,
                        "subtitle" to subtitle,
                        "artwork" to artwork,
                        "catalogId" to catalogId,
                    )
                }.orEmpty()
        },
        restore = {
            AppleMusicItem(
                id = it["id"] as String,
                kind = AppleMusicKind.valueOf(it["kind"] as String),
                title = it["title"] as String,
                subtitle = it["subtitle"] as String,
                artwork = it["artwork"] as String?,
                catalogId = it["catalogId"] as String?,
            )
        },
    )

@Composable
private fun ShelvesHeader(signOut: () -> Unit) {
    var confirmSignOut by remember { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.apple_music),
                Modifier.weight(1f),
                fontFamily = FontFamily.Serif,
                fontSize = 32.sp,
            )
            TextButton(onClick = { confirmSignOut = true }) { Text(stringResource(R.string.apple_music_sign_out)) }
        }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(stringResource(R.string.apple_music_sign_out_title)) },
            text = { Text(stringResource(R.string.apple_music_sign_out_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    signOut()
                }) { Text(stringResource(R.string.apple_music_sign_out)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ShelfFooter(shelf: AppleMusicShelfState) {
    val scope = rememberCoroutineScope()
    val problem = shelf.problem
    Column(
        Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            problem != null -> {
                Text(stringResource(problem.message), color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { scope.launch { shelf.loadMore() } }) { Text(stringResource(R.string.retry)) }
            }
            shelf.hasMore -> {
                CircularProgressIndicator()
                LaunchedEffect(shelf, shelf.items.size) { shelf.loadMore() }
            }
            shelf.items.isEmpty() ->
                Text(stringResource(R.string.apple_music_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun AppleMusicRow(
    item: AppleMusicItem,
    artworkLoader: ImageLoader,
    tap: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = tap)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppleMusicArtwork(item.artwork, artworkLoader, ROW_ARTWORK)
        Column(Modifier.weight(1f)) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotEmpty()) {
                Text(
                    item.subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun AppleMusicArtwork(
    url: String?,
    artworkLoader: ImageLoader,
    size: Int,
) {
    Box(Modifier.size(size.dp).clip(ArtworkShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (url != null) AsyncImage(url, null, artworkLoader, Modifier.size(size.dp), contentScale = ContentScale.Fit)
    }
}
