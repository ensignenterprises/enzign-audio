package com.ensignenterprises.audio.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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

internal enum class StoryGroup(
    val label: String,
    val nameOf: (ShelfEntry) -> String?,
) {
    AUTHORS("Authors", { it.artist }),
    NARRATORS("Narrators", { it.narrator }),
    SERIES("Series", { it.series }),
}

internal fun StoryGroup.shelves(entries: List<ShelfEntry>): Map<String, List<ShelfEntry>> {
    val groups = sortedMapOf<String, MutableList<ShelfEntry>>(String.CASE_INSENSITIVE_ORDER)
    for (entry in entries) {
        val credit = nameOf(entry)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val name = if (this == SERIES && !entry.artist.isNullOrBlank()) "$credit · ${entry.artist}" else credit
        groups.getOrPut(name) { mutableListOf() }.add(entry)
    }
    val order =
        compareBy<ShelfEntry> { it.series.orEmpty().lowercase() }
            .thenBy { it.seriesIndex ?: Double.POSITIVE_INFINITY }
            .thenBy { it.title.lowercase() }
            .thenBy { it.id }
    groups.values.forEach { it.sortWith(order) }
    return groups
}

@Composable
internal fun SpokenShelves(
    page: ShelfPage,
    open: (ShelfEntry) -> Unit,
    read: () -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf<StoryGroup?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val tabs = @Composable {
        BrowseChoices(mode) {
            mode = it
            selected = null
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
    LaunchedEffect(page.loading, page.more, page.failed, page.entries.size) {
        if (page.more && !page.loading && !page.failed) page.fetch()
    }
    val groups = remember(group, page.entries) { group.shelves(page.entries) }
    val name = selected
    key(group, name) {
        LazyColumn {
            item { tabs() }
            if (name == null) {
                items(groups.keys.toList(), key = { it }) { credit ->
                    LibraryRow(credit, null, groups.getValue(credit).size.toString(), { selected = credit })
                }
                if (groups.isEmpty() && !page.loading && !page.failed && !page.more) {
                    item { Text("No matching tags in this library.", Modifier.padding(20.dp)) }
                }
            } else {
                item {
                    TextButton(onClick = { selected = null }) { Text("All " + group.label.lowercase()) }
                    Text(name, Modifier.padding(20.dp), style = MaterialTheme.typography.headlineSmall)
                }
                if (groups[name].isNullOrEmpty() && !page.more && !page.loading && !page.failed) {
                    item { Text("No books in this group.", Modifier.padding(20.dp)) }
                }
                items(groups[name].orEmpty(), key = { it.id }) { entry ->
                    val voice = entry.narrator?.let { "Read by $it" }
                    val byline = listOfNotNull(entry.seriesLabel(), entry.artist, voice)
                    LibraryRow(entry.title, byline.joinToString(" · "), "›", { open(entry) })
                }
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
