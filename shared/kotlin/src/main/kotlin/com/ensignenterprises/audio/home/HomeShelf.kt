package com.ensignenterprises.audio.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.library.BOOK_RATIO
import com.ensignenterprises.audio.library.Cover
import com.ensignenterprises.audio.library.CoverStrip
import com.ensignenterprises.audio.library.Destination
import com.ensignenterprises.audio.library.LibraryText
import com.ensignenterprises.audio.library.ReaderLink
import com.ensignenterprises.audio.library.ShelfEntry
import com.ensignenterprises.audio.library.ShelfFooter
import com.ensignenterprises.audio.library.ShelfPage
import com.ensignenterprises.audio.library.shelfRows
import com.ensignenterprises.audio.library.storyCards
import com.ensignenterprises.audio.progress.ServerListening

@Composable
@Suppress("LongParameterList")
internal fun HomeShelf(
    albums: ShelfPage,
    books: ShelfPage,
    listening: ServerListening,
    open: (ShelfEntry) -> Unit,
    navigate: (Destination) -> Unit,
    notice: @Composable () -> Unit = {},
) {
    val recents = listening.recent
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { notice() }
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
        item { if (books.entries.isEmpty()) ShelfFooter(books) else CoverStrip(books.entries.storyCards(), open) }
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
        LibraryText.CONTINUE_LISTENING,
        Modifier.padding(start = 20.dp, top = 16.dp, bottom = 10.dp, end = 20.dp),
        fontFamily = FontFamily.Serif,
        fontSize = 24.sp,
    )
}
