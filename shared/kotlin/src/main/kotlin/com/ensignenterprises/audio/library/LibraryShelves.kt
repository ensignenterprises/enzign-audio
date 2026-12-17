package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun AlbumShelf(
    page: ShelfPage,
    open: (ShelfEntry) -> Unit,
) {
    var compact by rememberSaveable { mutableStateOf(false) }
    LazyColumn {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = { compact = !compact }) {
                    if (compact) {
                        Icon(ArchiveIcons.albums, "Record bin")
                    } else {
                        Icon(Icons.AutoMirrored.Filled.List, "Album list")
                    }
                }
            }
        }
        if (!compact && page.entries.isNotEmpty()) {
            item {
                RecordBin(page.entries, open)
                Spacer(Modifier.height(18.dp))
            }
        }
        shelfRows(page.entries, open)
        item { ShelfFooter(page) }
    }
}

@Composable
internal fun ReaderLink(read: () -> Unit) {
    TextButton(onClick = read, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Icon(ArchiveIcons.reader, null, tint = MaterialTheme.colorScheme.onSurface)
        Text("Reader", Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun StoryShelf(
    page: ShelfPage,
    open: (ShelfEntry) -> Unit,
    read: () -> Unit,
    tabs: @Composable () -> Unit,
) {
    LazyColumn {
        item { ReaderLink(read) }
        item { tabs() }
        if (page.entries.isNotEmpty()) {
            item {
                CoverStrip(page.entries, open)
                Spacer(Modifier.height(16.dp))
            }
        }
        shelfRows(page.entries, open)
        item { ShelfFooter(page) }
    }
}

@Composable
internal fun SavedShelf(
    entries: List<ShelfEntry>,
    open: (ShelfEntry) -> Unit,
) {
    LazyColumn {
        if (entries.isEmpty()) item { Text(LibraryText.EMPTY_SHELF, Modifier.padding(20.dp)) }
        shelfRows(entries, open)
    }
}
