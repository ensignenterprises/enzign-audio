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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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

private val ArtworkShape = RoundedCornerShape(4.dp)
private const val ROW_ARTWORK = 56
private const val BAR_ARTWORK = 44

/** One tab's rows, loaded a page at a time. */
internal class AppleMusicShelfState(
    private val shelf: AppleMusicShelf,
    private val library: AppleMusicLibrary,
) {
    val items = mutableStateListOf<AppleMusicItem>()
    var problem by mutableStateOf<AppleMusicLoadProblem?>(null)
        private set
    var hasMore by mutableStateOf(true)
        private set
    private var next: String? = null
    private var loading = false

    suspend fun loadMore() {
        if (loading || !hasMore) return
        loading = true
        problem = null
        when (val page = library.load(shelf, next)) {
            is AppleMusicLoad.Loaded -> {
                items += page.items.filter { row -> items.none { it.id == row.id } }
                next = page.next
                hasMore = page.next != null
            }
            is AppleMusicLoad.Failed -> problem = page.problem
        }
        loading = false
    }
}

/** The signed-in user's Apple Music library playlists and albums, on their own page. */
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
    var selected by rememberSaveable { mutableStateOf(AppleMusicShelf.PLAYLISTS) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<Int?>(null) }
    val shelves = remember(library) { AppleMusicShelf.entries.associateWith { AppleMusicShelfState(it, library) } }
    val shelf = shelves.getValue(selected)
    val nowPlaying by playback.nowPlaying.collectAsState()
    Column(modifier.fillMaxSize()) {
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
        PrimaryTabRow(selectedTabIndex = selected.ordinal) {
            AppleMusicShelf.entries.forEach { tab ->
                Tab(tab == selected, onClick = { selected = tab }, text = { Text(stringResource(tab.label)) })
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(shelf.items, key = { it.id }) { item ->
                AppleMusicRow(item, artworkLoader) {
                    notice = if (playback.play(item)) null else R.string.apple_music_cannot_play
                }
            }
            item { ShelfFooter(shelf) }
        }
        notice?.let { Text(stringResource(it), Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
        nowPlaying?.let { NowPlayingBar(it, artworkLoader, playback::togglePause) }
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
private fun AppleMusicRow(
    item: AppleMusicItem,
    artworkLoader: ImageLoader,
    play: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = play)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(item.artwork, artworkLoader, ROW_ARTWORK)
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
private fun Artwork(
    url: String?,
    artworkLoader: ImageLoader,
    size: Int,
) {
    Box(Modifier.size(size.dp).clip(ArtworkShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (url != null) AsyncImage(url, null, artworkLoader, Modifier.size(size.dp), contentScale = ContentScale.Fit)
    }
}

/** What MusicKit is playing, with Apple Music's name and play and pause. */
@Composable
private fun NowPlayingBar(
    playing: AppleMusicNowPlaying,
    artworkLoader: ImageLoader,
    togglePause: () -> Unit,
) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Artwork(playing.artwork, artworkLoader, BAR_ARTWORK)
            Column(Modifier.weight(1f)) {
                Text(playing.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(stringResource(R.string.apple_music), playing.subtitle)
                        .filter { it.isNotEmpty() }
                        .joinToString(" · "),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = togglePause) {
                if (playing.paused) {
                    Icon(Icons.Default.PlayArrow, stringResource(R.string.play))
                } else {
                    Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause))
                }
            }
        }
    }
}
