@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.downloads.fileSize

/** Searches every book on the shelves, for when the reader forgot which one it was in. */
@Composable
internal fun LibrarySearchSheet(
    search: LibrarySearching,
    onOpen: (ShelfBook, Sought) -> Unit,
) {
    LaunchedEffect(search.round) { search.prepare() }
    LaunchedEffect(search.query) { search.search() }
    SearchSheet(search::close) {
        SearchField(search.query, "Search all books") { search.query = it }
        Status(search)
        val finds = search.finds
        when {
            finds == null || finds.shown.isEmpty() && search.busy -> if (search.query.isNotBlank()) Searching()
            finds.shown.isEmpty() -> NothingFound()
            else ->
                BookList(search, finds) { find, passage ->
                    // A title alone leads to the book, not to an empty list of finds.
                    val query = if (find.hits.isEmpty()) null else finds.query
                    if (search.current) onOpen(find.book, Sought(query, passage))
                }
        }
    }
}

/** Which books the search can't reach yet, and what to do about it. */
@Composable
private fun Status(search: LibrarySearching) {
    search.progress?.let { (done, of) ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).clearAndSetSemantics {
                contentDescription = "Reading new books, $done of $of done"
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LinearProgressIndicator(
                { done.toFloat() / of },
                Modifier.weight(1f),
                color = ReaderColors.Accent,
                trackColor = ReaderColors.Line,
            )
            Text("$done / $of", color = ReaderColors.Muted, fontSize = 13.sp)
        }
    }
    val waiting = search.waiting
    if (waiting.isNotEmpty()) {
        val size = fileSize(waiting.sumOf(ShelfBook::sizeBytes))
        val label = "Use mobile data to search ${books(waiting.size)} more, $size"
        StatusButton(ReaderIcons.Download, "${books(waiting.size)} · $size", label, search::useMobileData)
    }
    if (search.unreachable) {
        val label = "Couldn’t reach the shared books. Try again"
        StatusButton(ReaderIcons.Refresh, "Shared books", label, search::tryAgain)
    }
}

@Composable
private fun StatusButton(
    icon: ImageVector,
    text: String,
    label: String,
    onClick: () -> Unit,
) {
    TextButton(onClick, Modifier.padding(horizontal = 12.dp).semantics { contentDescription = label }) {
        Icon(icon, contentDescription = null, Modifier.size(20.dp), tint = ReaderColors.Accent)
        Text(text, Modifier.padding(start = 8.dp).clearAndSetSemantics { }, color = ReaderColors.Accent)
    }
}

@Composable
private fun BookList(
    search: LibrarySearching,
    finds: LibraryFinds,
    onOpen: (BookFind, ReaderFind?) -> Unit,
) {
    val count = finds.shown.size
    Text(
        if (finds.exact) books(count) else "≈ ${books(count)}",
        Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics {
            contentDescription = if (finds.exact) "Found in ${books(count)}" else "Close matches in ${books(count)}"
            liveRegion = LiveRegionMode.Polite
        },
        color = ReaderColors.Muted,
        fontSize = 14.sp,
    )
    LazyColumn(state = search.list) {
        items(finds.shown, key = { it.book.key }) { find ->
            LaunchedEffect(find) { search.load(find) }
            BookRow(find) { onOpen(find, null) }
            val passages = find.passages
            if (passages == null) Spacer(Modifier.height(72.dp * minOf(find.hits.size, 3)))
            passages?.forEach { passage -> PassageRow(passage) { onOpen(find, passage.find) } }
            HorizontalDivider(color = ReaderColors.Line)
        }
        if (search.unreadable > 0) {
            item {
                Text(
                    "${books(search.unreadable)} without text to search",
                    Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                    color = ReaderColors.Muted,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun BookRow(
    find: BookFind,
    onClick: () -> Unit,
) {
    val count = find.hits.size
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(start = 24.dp, end = 24.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val shared = find.book.shared != null
        Icon(
            if (shared) ReaderIcons.People else ReaderIcons.Book,
            if (shared) "Shared book" else "Book on this device",
            Modifier.size(20.dp),
            tint = ReaderColors.Accent,
        )
        Text(
            find.book.title,
            Modifier.weight(1f),
            color = ReaderColors.Ivory,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (count > 0) {
            Text(
                "# $count",
                Modifier.semantics { contentDescription = "$count found" },
                color = ReaderColors.Muted,
                fontSize = 14.sp,
            )
        }
    }
}

private fun books(count: Int) = if (count == 1) "1 book" else "$count books"
