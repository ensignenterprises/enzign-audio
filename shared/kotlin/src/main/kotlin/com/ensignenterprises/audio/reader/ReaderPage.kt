@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.platform.OnStop
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private val positionSaver =
    listSaver<ReaderPosition, Int>(
        save = { listOf(it.chapter, it.item, it.offset, it.percent) },
        restore = { ReaderPosition(it[0], it[1], it[2], it[3]) },
    )

@Composable
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
internal fun ReaderPage(
    document: ReaderDocument,
    settings: ReaderSettings,
    onSettings: (ReaderSettings) -> Unit,
    onPosition: suspend (ReaderPosition) -> Unit,
    onMarks: (List<EbookMark>) -> Unit,
    onClose: () -> Unit,
    shared: SharedReading? = null,
    listenOnOpen: Boolean = false,
) {
    val tools = remember(document, shared) { ReadingTools(document, shared) }
    val narration = LocalReader.current.narration
    var position by rememberSaveable(document.key, stateSaver = positionSaver) {
        val initial = narration.spotFor(document, shared) ?: document.book.position
        mutableStateOf(document.words.position(initial))
    }
    var scrollPosition by remember { mutableStateOf<ReaderScroll?>(null) }
    LaunchedEffect(document.key) {
        if (listenOnOpen && !(narration.playing && narration.document?.key == document.key)) {
            tools.picked = if (position.percent == 100) document.words.position(0, 0) else position
        }
    }
    val initialSeek = remember { narration.latestSeek }
    var follow by remember { mutableStateOf(true) }
    var showContents by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val savePosition by rememberUpdatedState(onPosition)
    val belongs = narration.document?.key == document.key
    val playing = belongs && narration.playing
    val chapter = position.chapter
    val goTo = { target: ReaderPosition ->
        follow = true
        position = target
        scrollPosition = null
        if (belongs) {
            narration.seek(target)
        } else {
            narration.updateWhenPaused(document, target)
            narration.persist(target, savePosition)
        }
        tools.jump = target
    }

    LaunchedEffect(playing, follow) {
        if (playing && follow) {
            snapshotFlow { narration.position?.chapter }.collect { index ->
                if (index != null && index != position.chapter) position = document.words.position(index, 0)
            }
        }
    }
    LaunchedEffect(document.key) {
        snapshotFlow { narration.latestSeek }.collect { seek ->
            if (seek != null && seek !== initialSeek && seek.bookKey == document.key) {
                scrollPosition = null
                position = seek.position
                follow = true
                tools.jump = seek.position
            }
        }
    }
    ReaderProgressEffects(document, narration, { position }, { scrollPosition }, savePosition)
    BackHandler(onBack = onClose)
    LaunchedEffect(playing) {
        if (!playing && follow) narration.spotFor(document, shared)?.let { position = it }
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
        ReadingActions(
            tools,
            narration,
            position,
            onMarks,
            savePosition,
            shared,
            onNavigate = goTo,
            onStarted = { at ->
                position = at
                scrollPosition = null
                follow = true
                tools.jump = at
                narration.persist(at, savePosition)
            },
        )
        if (!follow && playing) {
            TextButton(onClick = {
                narration.position?.let {
                    position = it
                    tools.jump = it
                }
                follow = true
            }) { Text("Back to reading spot", color = ReaderColors.Accent) }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            key(chapter) {
                ChapterBody(tools, chapter, position, settings, narration, follow, onUserScroll = {
                    if (playing) follow = false
                }) {
                    val speaking = narration.playing && narration.document?.key == document.key
                    if (!speaking && position.chapter == it.chapter) {
                        position = it
                        scrollPosition = ReaderScroll(it, narration.latestSeek)
                        narration.updateWhenPaused(document, it)
                    }
                }
            }
        }
        ChapterNavigation(chapter, document.chapters.size) { goTo(document.selectChapter(position, it)) }
    }

    if (showContents) {
        ReaderContents(document.chapters, chapter, { showContents = false }) {
            showContents = false
            goTo(document.selectChapter(position, it))
        }
    }
    if (showSettings) ReaderAppearance(settings, onSettings) { showSettings = false }
}

@Composable
private fun ReaderProgressEffects(
    document: ReaderDocument,
    narration: ReaderNarration,
    position: () -> ReaderPosition,
    scrolled: () -> ReaderScroll?,
    onPosition: suspend (ReaderPosition) -> Unit,
) {
    val savePosition by rememberUpdatedState(onPosition)
    val flush by rememberUpdatedState<() -> Unit> {
        if (narration.document?.key == document.key && narration.playing) {
            narration.persist()
        } else {
            scrolled()?.let { narration.persistScroll(document, it, savePosition) }
        }
    }
    LaunchedEffect(document.key) {
        narration.updateSave(document, savePosition)
        if (narration.document?.key != document.key) narration.persist(position(), savePosition)
    }
    OnStop { flush() }
    DisposableEffect(document.key) { onDispose { flush() } }
    LaunchedEffect(document.key) {
        snapshotFlow(scrolled).collectLatest { scroll ->
            if (scroll == null) return@collectLatest
            delay(350)
            if (scrolled() == scroll) narration.persistScroll(document, scroll, savePosition)
        }
    }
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
