package com.ensignenterprises.audio.library

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.playback.PlaybackQueue
import com.ensignenterprises.audio.playback.elapsed
import kotlinx.coroutines.CancellationException

private data class CollectionRow(val id: String, val title: String, val artist: String?, val count: Int)

@Composable
internal fun Library(connection: DeviceConnection, queue: PlaybackQueue, modifier: Modifier) {
    var books by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!books, { books = false }, { Text("Albums") })
            FilterChip(books, { books = true }, { Text("Audiobooks") })
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { refresh++ }) { Text("Refresh") }
        }
        key(books, refresh) { Collections(connection, queue, books) }
    }
}

@Composable
private fun Collections(connection: DeviceConnection, queue: PlaybackQueue, books: Boolean) {
    val library = connection.library
    var selected by remember { mutableStateOf<CollectionRow?>(null) }
    var rows by remember { mutableStateOf(emptyList<CollectionRow>()) }
    var offset by remember { mutableStateOf<Int?>(0) }
    var request by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(request) {
        loading = true
        failed = false
        try {
            val (next, items) = if (books) {
                val page = library.listLibraryBooks(offset = offset)
                page.nextOffset to page.items.map { CollectionRow(it.id, it.title, it.artist, it.partCount) }
            } else {
                val page = library.listLibraryAlbums(offset = offset)
                page.nextOffset to page.items.map { CollectionRow(it.id, it.title, it.artist, it.trackCount) }
            }
            rows = (rows + items).distinctBy { it.id }
            offset = next
            if (selected == null) selected = rows.firstOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
        loading = false
    }
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        ScrollList(Modifier.weight(0.4f)) {
            items(rows, key = { it.id }) { item ->
                Entry(item.title, item.artist, item.count.toString(), selected == item) { selected = item }
            }
            item {
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    failed -> TextButton(onClick = { request++ }) { Text("Can’t load library · Retry") }
                    rows.isEmpty() -> Text(if (books) "No audiobooks found." else "No albums found.")
                    offset != null -> TextButton(onClick = { request++ }) { Text("Load more") }
                }
            }
        }
        VerticalDivider()
        selected?.let { item ->
            key(item.id) {
                Column(Modifier.weight(0.6f)) {
                    Text(item.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    item.artist?.let { Text(it, color = MaterialTheme.colorScheme.primary, maxLines = 1) }
                    Spacer(Modifier.height(14.dp))
                    Tracks(queue) {
                        if (books) library.getLibraryBook(item.id).parts else library.getLibraryAlbum(item.id).tracks
                    }
                }
            }
        }
    }
}

@Composable
private fun Tracks(queue: PlaybackQueue, fetch: suspend () -> List<LibraryTrack>) {
    var tracks by remember { mutableStateOf<List<LibraryTrack>?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(retry) {
        failed = false
        try {
            tracks = fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val items = tracks
    val playing by queue.state.collectAsState()
    when {
        failed -> TextButton(onClick = { retry++ }) { Text("Can’t load tracks · Retry") }
        items == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        items.isEmpty() -> Text("No tracks found.")
        else -> ScrollList(Modifier.fillMaxWidth()) {
            itemsIndexed(items) { index, track ->
                Entry("${index + 1}   ${track.title}", track.artist, elapsed(track.durationMs), playing.track?.id == track.id) {
                    queue.play(items, index)
                }
            }
        }
    }
}

@Composable
private fun ScrollList(modifier: Modifier, content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    Box(modifier.fillMaxHeight()) {
        LazyColumn(Modifier.fillMaxSize().padding(end = 12.dp), state = state, content = content)
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

@Composable
private fun Entry(title: String, artist: String?, detail: String, selected: Boolean, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        shape = MaterialTheme.shapes.medium,
        color = if (selected) colors.secondaryContainer else colors.surface,
    ) {
        Row(Modifier.clickable(onClick = click).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                artist?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Text(detail, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}
