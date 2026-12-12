@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private val positionSaver =
    listSaver<ReaderPosition, Int>(
        save = { listOf(it.chapter, it.item, it.offset, it.percent) },
        restore = { ReaderPosition(it[0], it[1], it[2], it[3]) },
    )

@Composable
internal fun ReaderPage(
    document: ReaderDocument,
    settings: ReaderSettings,
    onSettings: (ReaderSettings) -> Unit,
    onPosition: (ReaderPosition) -> Unit,
    onClose: () -> Unit,
) {
    val initial = document.book.position
    var position by rememberSaveable(document.book.id, stateSaver = positionSaver) {
        mutableStateOf(initial.copy(chapter = initial.chapter.coerceIn(document.chapters.indices)))
    }
    var showContents by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val savePosition by rememberUpdatedState(onPosition)
    val chapter = position.chapter
    val goToChapter = { index: Int ->
        if (index in document.chapters.indices) {
            position = document.selectChapter(position, index)
        }
    }

    BackHandler(onBack = onClose)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { savePosition(position) }
    DisposableEffect(document.book.id) {
        onDispose { savePosition(position) }
    }
    LaunchedEffect(document.book.id) {
        snapshotFlow { position }.collectLatest {
            delay(350)
            savePosition(it)
        }
    }

    Column(Modifier.fillMaxSize()) {
        ReaderToolbar(document.book.title, onClose) {
            IconButton(onClick = { showContents = true }) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Chapters")
            }
            IconButton(
                onClick = { showSettings = true },
                modifier = Modifier.semantics { contentDescription = "Reading appearance" },
            ) {
                Text("Aa", fontFamily = FontFamily.Serif, fontSize = 20.sp)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            key(chapter) {
                ChapterBody(document, chapter, position, settings) {
                    if (position.chapter == it.chapter) position = it
                }
            }
        }
        ChapterNavigation(chapter, document.chapters.size, goToChapter)
    }

    if (showContents) {
        ReaderContents(document.chapters, chapter, { showContents = false }) {
            showContents = false
            goToChapter(it)
        }
    }
    if (showSettings) ReaderAppearance(settings, onSettings) { showSettings = false }
}

@Composable
internal fun ReaderToolbar(
    title: String,
    onClose: () -> Unit,
    actions: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to shelf")
        }
        Text(
            title,
            Modifier.weight(1f).padding(horizontal = 4.dp),
            fontFamily = FontFamily.Serif,
            fontSize = 21.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
    HorizontalDivider(color = ReaderColors.Line)
}

@Composable
private fun ChapterBody(
    document: ReaderDocument,
    chapter: Int,
    position: ReaderPosition,
    settings: ReaderSettings,
    onLocation: (ReaderPosition) -> Unit,
) {
    val content = document.chapters[chapter]
    val firstItem = position.item.coerceIn(0, content.blocks.size)
    val list = rememberLazyListState(firstItem, position.offset.coerceAtLeast(0))
    val font = if (settings.font == ReaderFont.SERIF) FontFamily.Serif else FontFamily.SansSerif
    val fontSize = settings.size.points
    val reportLocation by rememberUpdatedState(onLocation)
    LaunchedEffect(list) {
        snapshotFlow {
            val item = list.firstVisibleItemIndex
            val reachedEnd = chapter == document.chapters.lastIndex && !list.canScrollForward
            if (list.layoutInfo.totalItemsCount == 0) {
                null
            } else {
                ReaderPosition(
                    chapter,
                    item,
                    list.firstVisibleItemScrollOffset,
                    if (reachedEnd) 100 else document.percentage(chapter, item),
                )
            }
        }.collect { if (it != null) reportLocation(it) }
    }
    LazyColumn(
        Modifier.widthIn(max = 680.dp).fillMaxSize(),
        state = list,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 24.dp),
    ) {
        item {
            Text(
                content.title,
                Modifier.semantics { heading() }.padding(bottom = 20.dp),
                fontFamily = FontFamily.Serif,
                color = ReaderColors.Ivory,
                fontSize = (fontSize + 8).sp,
                lineHeight = (fontSize + 12).sp,
            )
        }
        items(content.blocks) { block ->
            if (block.isBlank()) {
                Spacer(Modifier.height((fontSize / 2).dp))
            } else {
                Text(
                    block,
                    color = ReaderColors.Ivory,
                    fontFamily = font,
                    fontSize = fontSize.sp,
                    lineHeight = (fontSize * 1.48f).sp,
                )
            }
        }
    }
}

@Composable
private fun ChapterNavigation(
    chapter: Int,
    chapterCount: Int,
    onChapter: (Int) -> Unit,
) {
    HorizontalDivider(color = ReaderColors.Line)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { onChapter(chapter - 1) }, enabled = chapter > 0) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous chapter")
        }
        Text("Chapter ${chapter + 1} of $chapterCount", color = ReaderColors.Muted, fontSize = 13.sp)
        IconButton(onClick = { onChapter(chapter + 1) }, enabled = chapter + 1 < chapterCount) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next chapter")
        }
    }
}
