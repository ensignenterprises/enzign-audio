package com.ensignenterprises.audio.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.connection.DeviceConnection
import kotlin.math.abs

@Composable
internal fun rememberShelf(
    connection: DeviceConnection,
    books: Boolean,
    reload: Int = 0,
): ShelfPage {
    var entries by remember(connection, books, reload) { mutableStateOf(emptyList<ShelfEntry>()) }
    var offset by remember(connection, books, reload) { mutableStateOf<Int?>(0) }
    var request by remember(connection, books, reload) { mutableIntStateOf(0) }
    var loading by remember(connection, books, reload) { mutableStateOf(true) }
    var failed by remember(connection, books, reload) { mutableStateOf(false) }
    LaunchedEffect(connection, books, reload, request) {
        val start = offset ?: return@LaunchedEffect
        loading = true
        val result =
            loadLibrary {
                if (books) {
                    connection.library.listLibraryBooks(offset = start).let { page ->
                        page.items.map { it.entry() } to page.nextOffset
                    }
                } else {
                    connection.library.listLibraryAlbums(offset = start).let { page ->
                        page.items.map { it.entry() } to page.nextOffset
                    }
                }
            }
        failed = result == null
        if (result != null) {
            entries = (entries + result.first).distinctBy { it.id }
            offset = result.second
        }
        loading = false
    }
    return ShelfPage(entries, loading, failed, offset != null) {
        if (offset == null) offset = 0
        request++
    }
}

internal class ShelfPage(
    val entries: List<ShelfEntry>,
    val loading: Boolean,
    val failed: Boolean,
    val more: Boolean,
    val fetch: () -> Unit,
) {
    /** Loaded, with nothing in it. */
    val empty get() = entries.isEmpty() && !loading && !failed
}

@Composable
internal fun ShelfFooter(page: ShelfPage) {
    when {
        page.loading -> LibraryLoading(Modifier.fillMaxWidth())
        page.failed -> LibraryMessage(LibraryText.LIBRARY_UNAVAILABLE, page.fetch)
        page.entries.isEmpty() -> LibraryMessage(LibraryText.EMPTY_SHELF, page.fetch)
        page.more -> TextButton(onClick = page.fetch, modifier = Modifier.fillMaxWidth()) { Text("More") }
    }
}

@Composable
internal fun CoverStrip(
    entries: List<ShelfEntry>,
    open: (ShelfEntry) -> Unit,
) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(entries, key = { it.key }) { item ->
            Column(Modifier.width(122.dp).clickable { open(item) }) {
                Cover(item, Modifier.fillMaxWidth().aspectRatio(if (item.book) BOOK_RATIO else 1f))
                Caption(item)
            }
        }
    }
}

@Composable
private fun Caption(item: ShelfEntry) {
    Text(item.title, Modifier.padding(top = 7.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    item.artist?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal const val BOOK_RATIO = .72f

@Composable
internal fun RecordBin(
    entries: List<ShelfEntry>,
    open: (ShelfEntry) -> Unit,
) {
    val state = rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = minOf(maxWidth * BIN_FRACTION, 260.dp)
        LazyRow(
            state = state,
            flingBehavior = rememberSnapFlingBehavior(state),
            contentPadding = PaddingValues(horizontal = (maxWidth - width) / 2),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(entries, key = { _, entry -> entry.key }) { index, item ->
                Column(
                    Modifier
                        .width(width)
                        .graphicsLayer {
                            val distance =
                                abs(
                                    index - state.firstVisibleItemIndex -
                                        state.firstVisibleItemScrollOffset.toFloat() / size.width.coerceAtLeast(1f),
                                ).coerceAtMost(1f)
                            scaleX = 1f - distance * SHRINK
                            scaleY = scaleX
                            alpha = 1f - distance * DIM
                        }.clickable { open(item) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Cover(item, Modifier.fillMaxWidth().aspectRatio(1f))
                    Text(
                        item.title,
                        Modifier.padding(top = 12.dp),
                        fontFamily = FontFamily.Serif,
                        fontSize = 26.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    item.artist?.let {
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private const val BIN_FRACTION = .66f
private const val SHRINK = .12f
private const val DIM = .4f

internal fun LazyListScope.shelfRows(
    entries: List<ShelfEntry>,
    open: (ShelfEntry) -> Unit,
) {
    items(entries, key = { it.key }) { item ->
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    open(item)
                }.padding(
                    horizontal = 20.dp,
                    vertical = 9.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Cover(item, Modifier.width(54.dp).aspectRatio(if (item.book) BOOK_RATIO else 1f))
            Column(Modifier.weight(1f)) { Caption(item) }
            if (item.count > 0) Text(item.count.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
