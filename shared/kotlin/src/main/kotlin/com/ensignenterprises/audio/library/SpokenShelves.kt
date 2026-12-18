package com.ensignenterprises.audio.library

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.platform.BackHandler

@Composable
internal fun SpokenShelves(
    page: ShelfPage,
    open: (ShelfEntry) -> Unit,
    browseFolders: () -> Unit,
    seriesButton: @Composable (List<ShelfEntry>) -> Unit = {},
    read: () -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf<StoryGroup?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val tabs = @Composable {
        Row {
            TextButton(onClick = browseFolders) { Text("Folders") }
            BrowseChoices(mode) {
                mode = it
                selected = null
            }
        }
    }
    val group = mode
    if (group == null) {
        StoryShelf(page, open, read, tabs)
        return
    }
    BackHandler {
        if (selected != null) selected = null else mode = null
    }
    LoadSpokenGroups(page)
    val groups = remember(group, page.entries) { group.shelves(page.entries) }
    val name = selected
    key(group, name) {
        var query by rememberSaveable { mutableStateOf("") }
        LazyColumn {
            item { tabs() }
            if (name == null) {
                groupRows(groups, page) { selected = it }
            } else {
                item {
                    TextButton(onClick = { selected = null }) { Text("All " + group.label.lowercase()) }
                    Text(name, Modifier.padding(20.dp), style = MaterialTheme.typography.headlineSmall)
                    DetailSearch(query, { query = it }, "Search stories")
                }
                if (group == StoryGroup.SERIES && page.complete && !groups[name].isNullOrEmpty()) {
                    item { seriesButton(groups.getValue(name)) }
                }
                if (groups[name].isNullOrEmpty() && page.complete) {
                    item { Text("No books in this group.", Modifier.padding(20.dp)) }
                }
                storyGroupRows(groups[name].orEmpty(), query, open)
            }
            if (page.loading || page.failed) item { ShelfFooter(page) }
        }
    }
}

private fun ShelfEntry.seriesLabel(): String? {
    val name = series ?: return null
    val number = seriesIndex?.toString()?.removeSuffix(".0")
    return if (number == null) name else "$name · $number"
}

@Composable
private fun BrowseChoices(
    selected: StoryGroup?,
    choose: (StoryGroup?) -> Unit,
) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        FilterChip(selected == null, onClick = { choose(null) }, label = { Text("All") })
        StoryGroup.entries.forEach { group ->
            FilterChip(
                selected == group,
                onClick = { choose(group) },
                label = { Text(group.label) },
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

private val ShelfPage.complete get() = !loading && !failed && !more
private val ShelfPage.canFetch get() = more && !loading && !failed

@Composable
internal fun StoryAuthorDetail(
    connection: DeviceConnection,
    bookId: String,
    page: ShelfPage,
    open: (ShelfEntry) -> Unit,
) {
    var query by rememberSaveable(bookId) { mutableStateOf("") }
    var book by remember(connection, bookId) { mutableStateOf<ShelfEntry?>(null) }
    var loading by remember(connection, bookId) { mutableStateOf(true) }
    var attempt by remember(connection, bookId) { mutableStateOf(0) }
    LaunchedEffect(connection, bookId, attempt) {
        loading = true
        book = loadLibrary { connection.library.getLibraryBook(bookId) }?.book?.entry()
        loading = false
    }
    LoadSpokenGroups(page)
    val entry = book
    val groups = remember(page.entries) { StoryGroup.AUTHORS.shelves(page.entries) }
    val stories =
        entry
            ?.let {
                it.artist
                    ?.trim()
                    ?.let(groups::get)
                    .orEmpty()
                    .ifEmpty { listOf(it) }
            }.orEmpty()
    Column {
        if (entry != null) {
            entry.artist?.let { Text(it, Modifier.padding(20.dp), style = MaterialTheme.typography.headlineSmall) }
            DetailSearch(query, { query = it }, "Search stories")
        }
        LazyColumn {
            storyGroupRows(stories, query, open)
            val shelfUnavailable = page.loading || page.failed
            if (loading || entry == null || shelfUnavailable) {
                item {
                    when {
                        loading -> LibraryLoading()
                        entry == null -> LibraryMessage(LibraryText.LIBRARY_UNAVAILABLE, { attempt++ })
                        else -> ShelfFooter(page)
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadSpokenGroups(page: ShelfPage) {
    LaunchedEffect(page.loading, page.more, page.failed, page.entries.size) {
        if (page.canFetch) page.fetch()
    }
}

private fun LazyListScope.storyGroupRows(
    stories: List<ShelfEntry>,
    query: String,
    open: (ShelfEntry) -> Unit,
) {
    items(stories.filter { it.matchesGroup(query) }.storyCards(), key = { it.key }) { GroupStoryRow(it, open) }
}

private fun ShelfEntry.matchesGroup(query: String): Boolean =
    listOfNotNull(title, artist, narrator, series, folder?.name).any { it.contains(query.trim(), ignoreCase = true) }

@Composable
private fun GroupStoryRow(
    entry: ShelfEntry,
    open: (ShelfEntry) -> Unit,
) {
    val voice = entry.narrator?.let { "Read by $it" }
    val byline = listOfNotNull(entry.seriesLabel(), entry.artist, voice)
    LibraryRow(entry.title, byline.joinToString(" · "), "›", { open(entry) })
}

private fun LazyListScope.groupRows(
    groups: Map<String, List<ShelfEntry>>,
    page: ShelfPage,
    choose: (String) -> Unit,
) {
    items(groups.keys.toList(), key = { it }) { credit ->
        val count = groups.getValue(credit).storyCards().size
        LibraryRow(credit, null, count.toString(), { choose(credit) })
    }
    if (groups.isEmpty() && page.complete) {
        item { Text("No matching tags in this library.", Modifier.padding(20.dp)) }
    }
}
