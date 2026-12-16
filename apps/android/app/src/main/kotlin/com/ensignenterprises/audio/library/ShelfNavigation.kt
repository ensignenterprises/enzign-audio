package com.ensignenterprises.audio.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.Me
import com.ensignenterprises.audio.profile.PairedProfileRow
import com.ensignenterprises.audio.progress.ServerListening
import com.ensignenterprises.audio.theme.AppearanceSetting

@Composable
internal fun LibraryTabs(
    page: Destination,
    navigate: (Destination) -> Unit,
) {
    val tabs =
        mapOf(
            Destination.HOME to R.drawable.ic_nav_library,
            Destination.ALBUMS to R.drawable.ic_nav_albums,
            Destination.STORIES to R.drawable.ic_nav_stories,
            Destination.RECENT to R.drawable.ic_nav_recent,
            Destination.MORE to R.drawable.ic_nav_more,
        )
    Row(Modifier.fillMaxWidth()) {
        tabs.forEach { (tab, image) ->
            val selected = page == tab || (page !in tabs && tab == Destination.MORE)
            val color = MaterialTheme.colorScheme
            Column(
                Modifier
                    .weight(1f)
                    .selectable(selected, role = Role.Tab) {
                        navigate(tab)
                    }.padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(painterResource(image), null, tint = if (selected) color.primary else color.onSurfaceVariant)
                Text(
                    tab.label,
                    fontSize = 11.sp,
                    color = if (selected) color.onSurface else color.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun HomeShelf(
    albums: ShelfPage,
    books: ShelfPage,
    listening: ServerListening,
    open: (ShelfEntry) -> Unit,
    navigate: (Destination) -> Unit,
) {
    val recents = listening.recent
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        continueRow(listening.continuing, open)
        recents.firstOrNull()?.let { recent ->
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            open(recent)
                        }.padding(
                            horizontal = 20.dp,
                            vertical = 12.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Cover(
                        recent,
                        Modifier.width(106.dp).aspectRatio(if (recent.book) BOOK_RATIO else 1f),
                    )
                    Column {
                        Text(
                            recent.title,
                            fontFamily = FontFamily.Serif,
                            fontSize = 24.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        recent.artist?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            "Recently played",
                            Modifier.padding(top = 12.dp),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
        item { SectionTitle(Destination.ALBUMS, navigate) }
        item { if (albums.entries.isEmpty()) ShelfFooter(albums) else CoverStrip(albums.entries, open) }
        item { SectionTitle(Destination.STORIES, navigate) }
        item { if (books.entries.isEmpty()) ShelfFooter(books) else CoverStrip(books.entries, open) }
        item { ReaderLink { navigate(Destination.READER) } }
        if (recents.size > 1) {
            item { SectionTitle(Destination.RECENT, navigate) }
            shelfRows(recents.drop(1), open)
        }
    }
}

@Composable
private fun SectionTitle(
    tab: Destination,
    navigate: (Destination) -> Unit,
) {
    Row(
        Modifier
            .clickable {
                navigate(tab)
            }.padding(start = 20.dp, top = 16.dp, bottom = 10.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tab.label, fontFamily = FontFamily.Serif, fontSize = 24.sp)
        Text(" ›", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 22.sp)
    }
}

private fun LazyListScope.continueRow(
    entries: List<ShelfEntry>,
    open: (ShelfEntry) -> Unit,
) {
    if (entries.isEmpty()) return
    item { ContinueTitle() }
    item { CoverStrip(entries, open) }
}

@Composable
private fun ContinueTitle() {
    Text(
        stringResource(R.string.continue_listening),
        Modifier.padding(start = 20.dp, top = 16.dp, bottom = 10.dp, end = 20.dp),
        fontFamily = FontFamily.Serif,
        fontSize = 24.sp,
    )
}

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
                        Icon(painterResource(R.drawable.ic_nav_albums), "Record bin")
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
private fun ReaderLink(read: () -> Unit) {
    TextButton(onClick = read, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Icon(painterResource(R.drawable.ic_nav_reader), null, tint = MaterialTheme.colorScheme.onSurface)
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
        if (entries.isEmpty()) item { Text(stringResource(R.string.empty_shelf), Modifier.padding(20.dp)) }
        shelfRows(entries, open)
    }
}

@Composable
@Suppress("LongParameterList")
internal fun MoreScreen(
    navigate: (Destination) -> Unit,
    forget: () -> Unit,
    owner: Boolean,
    canUpload: Boolean,
    me: Me?,
    streaming: List<Destination> = emptyList(),
    handoff: @Composable () -> Unit = {},
) {
    val sections =
        buildMap {
            put(Destination.TRACKS, Icons.AutoMirrored.Filled.List)
            put(Destination.ARTISTS, Icons.Default.Person)
            put(Destination.SEARCH, Icons.Default.Search)
            put(Destination.FAVORITES, Icons.Default.FavoriteBorder)
            put(Destination.PLAYLISTS, Icons.AutoMirrored.Filled.List)
            // Only admins can change what the server indexes.
            if (owner) put(Destination.FOLDERS, Icons.Default.Settings)
            if (canUpload) put(Destination.UPLOAD, Icons.Default.Add)
        }
    LazyColumn {
        item { PairedProfileRow(me) }
        item { handoff() }
        item { AppearanceSetting() }
        sections.forEach { (tab, image) ->
            item {
                Row(
                    Modifier.fillMaxWidth().clickable { navigate(tab) }.padding(20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(image, null)
                    Text(tab.label)
                }
            }
        }
        item { ReaderLink { navigate(Destination.READER) } }
        // Each streaming service gets a generic music icon, never its own logo or colours.
        streaming.forEach { page ->
            item {
                Row(
                    Modifier.fillMaxWidth().clickable { navigate(page) }.padding(20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_welcome_music), null)
                    Text(page.label)
                }
            }
        }
        item {
            TextButton(onClick = forget, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.AutoMirrored.Filled.ExitToApp, null)
                Text(stringResource(R.string.pair_again), Modifier.padding(start = 12.dp))
            }
        }
        item { PrivacyPolicyLink() }
    }
}
