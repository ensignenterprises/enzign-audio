@file:Suppress("MagicNumber", "LongParameterList")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.api.models.EbookMark

private enum class ContentsTab(
    val label: String,
    val icon: ImageVector,
) {
    BOOKMARKS("Bookmarks", ReaderIcons.Bookmark),
    CHAPTERS("Chapters", ReaderIcons.Chapters),
    HIGHLIGHTS("Highlights", ReaderIcons.Highlight),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderContents(
    tools: ReadingTools,
    current: Int,
    onClose: () -> Unit,
    onJump: (ReaderPosition) -> Unit,
) {
    val document = tools.document
    var tab by rememberSaveable {
        mutableStateOf(if (tools.bookmarks.isEmpty()) ContentsTab.CHAPTERS else ContentsTab.BOOKMARKS)
    }
    ModalBottomSheet(
        onDismissRequest = onClose,
        containerColor = ReaderColors.Surface,
        contentColor = ReaderColors.Ivory,
    ) {
        PrimaryTabRow(
            tab.ordinal,
            containerColor = ReaderColors.Surface,
            contentColor = ReaderColors.Ivory,
            indicator = {},
            divider = {},
        ) {
            ContentsTab.entries.forEach {
                val count =
                    when (it) {
                        ContentsTab.BOOKMARKS -> tools.bookmarks.size
                        ContentsTab.CHAPTERS -> document.chapters.size
                        ContentsTab.HIGHLIGHTS -> tools.marks.size
                    }
                Tab(
                    selected = tab == it,
                    onClick = { tab = it },
                    modifier = Modifier.semantics { contentDescription = "${it.label}: $count" },
                    selectedContentColor = ReaderColors.Ivory,
                    unselectedContentColor = ReaderColors.Muted.copy(alpha = 0.6f),
                ) {
                    Row(
                        Modifier.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(it.icon, contentDescription = null)
                        Text("$count")
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 460.dp).padding(bottom = 16.dp)) {
            when (tab) {
                ContentsTab.BOOKMARKS -> BookmarkList(tools, onJump)
                ContentsTab.CHAPTERS -> ChapterList(document, current, onJump)
                ContentsTab.HIGHLIGHTS -> HighlightList(tools, onJump)
            }
        }
    }
}

@Composable
private fun BookmarkList(
    tools: ReadingTools,
    onJump: (ReaderPosition) -> Unit,
) {
    if (tools.bookmarks.isEmpty()) return Empty(ReaderIcons.Bookmark)
    val words = tools.document.words
    LazyColumn {
        items(tools.bookmarks) {
            // A bookmark from another copy of the book can be past the end of this one.
            val at = words.position(it.chapter, it.item, it.offset)
            ContentsRow(
                words.textFrom(at),
                "${at.percent}%",
                tools.document.chapters[at.chapter].title,
                ReaderIcons.BookmarkOn,
            ) { onJump(at) }
        }
    }
}

@Composable
private fun ChapterList(
    document: ReaderDocument,
    current: Int,
    onJump: (ReaderPosition) -> Unit,
) {
    LazyColumn(state = rememberLazyListState(current)) {
        itemsIndexed(document.chapters) { index, chapter ->
            val minutes = "${readingMinutes(document.words.chapterWords(index))} min"
            ContentsRow(chapter.title, minutes, chosen = index == current) {
                onJump(document.words.position(index, 0))
            }
        }
    }
}

@Composable
private fun HighlightList(
    tools: ReadingTools,
    onJump: (ReaderPosition) -> Unit,
) {
    if (tools.marks.isEmpty()) return Empty(ReaderIcons.Highlight)
    LazyColumn {
        items(tools.marks) { mark ->
            val place = tools.placeOf(mark)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (place == null) {
                        Text("Passage unavailable", Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                    } else {
                        val text = tools.document.words.textFrom(place)
                        ContentsRow(text, "${place.percent}%", mark.note) { onJump(place) }
                    }
                }
                TextButton(onClick = { tools.editing = mark }) { Text("Edit", color = ReaderColors.Ivory) }
            }
        }
    }
}

private fun ReadingTools.placeOf(mark: EbookMark): ReaderPosition? =
    document.chapters
        .getOrNull(mark.chapter)
        ?.takeIf { mark.item <= it.blocks.size }
        ?.let { document.words.position(mark.chapter, mark.item) }

/** The text at [at], for a line in a list. */
private fun ReaderWordIndex.textFrom(at: ReaderPosition): String {
    val text = text(at.chapter, at.item)
    val start = readerWords(text).getOrNull(at.offset)?.first ?: 0
    return text.substring(start).take(PREVIEW)
}

@Composable
private fun ContentsRow(
    title: String,
    figure: String,
    detail: String = "",
    icon: ImageVector? = null,
    chosen: Boolean = false,
    onClick: () -> Unit,
) = Row(
    Modifier
        .fillMaxWidth()
        .semantics { selected = chosen }
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 56.dp)
        .padding(horizontal = 24.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    if (icon != null) Icon(icon, contentDescription = null, Modifier.size(20.dp))
    Column(Modifier.weight(1f)) {
        Text(
            title,
            color = if (chosen) ReaderColors.Accent else ReaderColors.Ivory,
            fontFamily = FontFamily.Serif,
            fontSize = 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (detail.isNotEmpty()) {
            Text(detail, color = ReaderColors.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Text(figure, color = ReaderColors.Muted, fontSize = 14.sp)
}

@Composable
private fun Empty(icon: ImageVector) {
    Box(Modifier.fillMaxWidth().heightIn(min = 200.dp), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = "None yet", Modifier.size(48.dp), tint = ReaderColors.Line)
    }
}

private const val PREVIEW = 120
