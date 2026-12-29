@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.EbookBookmark
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.platform.BackHandler
import com.ensignenterprises.audio.platform.LocalPreferences
import com.ensignenterprises.audio.platform.OnFindKey
import com.ensignenterprises.audio.platform.OnPageKeys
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
    onBookmarks: (List<EbookBookmark>) -> Unit = {},
    shared: SharedReading? = null,
    listenOnOpen: Boolean = false,
    sought: Sought? = null,
) {
    val preferencesFor = LocalPreferences.current
    val search =
        rememberSaveable(document.key, saver = ReaderSearching.saver(document)) {
            ReaderSearching(document, sought?.query.orEmpty())
        }
    val tools =
        remember(document, shared) {
            ReadingTools(document, shared, DeviceBookmarks(preferencesFor("reader-bookmarks")), search)
        }
    val narration = LocalReader.current.narration
    var position by rememberSaveable(document.key, stateSaver = positionSaver) {
        val initial = narration.spotFor(document, shared) ?: document.book.position
        mutableStateOf(document.words.position(initial))
    }
    val look = rememberSaveable(document.key, saver = ReaderLookAround.saver) { ReaderLookAround() }
    val screen = remember { ReaderScreen() }
    var stopped by remember { mutableStateOf(position.takeIf { it.percent > 0 && !listenOnOpen && look.home == null }) }
    var full by rememberSaveable { mutableStateOf(false) }
    var scrollPosition by remember { mutableStateOf<ReaderScroll?>(null) }
    LaunchedEffect(document.key) {
        if (listenOnOpen && !(narration.playing && narration.document?.key == document.key)) {
            tools.picked = if (position.percent == 100) document.words.position(0, 0) else position
        }
    }
    val initialSeek = remember { narration.latestSeek }
    var follow by remember { mutableStateOf(true) }
    var showContents by rememberSaveable { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(sought?.query != null && sought.find == null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var textSize by remember(settings.size) { mutableIntStateOf(settings.size) }
    var brightness by remember(settings.brightness) { mutableStateOf(settings.brightness) }
    val pager = remember { ReaderPager() }
    val savePosition by rememberUpdatedState(onPosition)
    val belongs = narration.document?.key == document.key
    val playing = belongs && narration.playing
    val chapter = position.chapter
    val now = { System.currentTimeMillis() }

    /** Shows [target]. While looking around, the saved place and a paused voice stay behind. */
    val show = { target: ReaderPosition ->
        follow = true
        position = target
        scrollPosition = null
        screen.guideTop = 0f
        if (playing) {
            narration.seek(target)
        } else if (!look.holds) {
            narration.updateWhenPaused(document, target)
            narration.persist(target, savePosition)
        }
        tools.jump = ReaderJump(target)
    }
    val jumpTo = { target: ReaderPosition ->
        val scroll = scrollPosition.takeIf { !playing }
        // Without a scroll, the place is the voice's, also after it paused away from the page on screen.
        val from = scroll?.position ?: narration.position?.takeIf { belongs } ?: position
        // A scroll just before this may not be saved yet.
        scroll?.let { narration.persistScroll(document, it, savePosition) }
        look.jump(from, document.words.wordNumber(target), playing, now())
        stopped = null
        tools.search.shown = null
        show(target)
    }
    val goBack = {
        look.home?.let {
            look.clear()
            stopped = it
            tools.search.shown = null
            show(it)
        }
        Unit
    }

    /** Shows a find in the middle, with the text around it. */
    val open = { find: ReaderFind ->
        val at = document.words.positionOf(find.word)
        jumpTo(at)
        tools.jump = ReaderJump(at, centered = true)
        tools.search.shown = find
    }
    var arrived by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val find = sought?.find.takeUnless { arrived }
        arrived = true
        if (find != null && playing) {
            // The voice reads on where it is and keeps the place, as when scrolling away from it.
            follow = false
            position = document.words.positionOf(find.word)
            tools.jump = ReaderJump(position, centered = true)
            tools.search.shown = find
        } else if (find != null) {
            open(find)
        }
    }

    OnPageKeys(pager::turn)
    OnFindKey { showSearch = true }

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
                // Moved from the lock screen, so that is the saved place now.
                if (look.holds) look.clear()
                scrollPosition = null
                position = seek.position
                follow = true
                if (tools.jump?.position != seek.position) tools.jump = ReaderJump(seek.position, centered = true)
            }
        }
    }
    val text = ReaderTextStyle(textSize, settings.font)
    var area by remember { mutableStateOf(IntSize.Zero) }
    val pages = rememberReaderPages(document.chapters[chapter], text, area)
    val pageWords = document.words.chapterWords(chapter) / pages.count
    val scrolled = { at: ReaderPosition ->
        position = at
        if (stopped != null && (stopped?.chapter != at.chapter || stopped!!.item < at.item)) stopped = null
        look.moved(document.words.wordNumber(at), pageWords, now())
        if (!look.holds) {
            scrollPosition = ReaderScroll(at, narration.latestSeek)
            narration.updateWhenPaused(document, at)
        }
    }
    val leaveChapter = { forward: Boolean ->
        val target = document.pastChapter(position.chapter, forward)
        if (target != null && playing) {
            // The voice reads on where it is, as when scrolling away from it.
            follow = false
            position = target
            scrollPosition = null
        } else if (target != null) {
            // Chapters of a page or less are read by turning, without a scroll.
            look.moved(document.words.wordNumber(target), pageWords, now())
            show(target)
        }
        target != null
    }
    LaunchedEffect(playing, look.home) {
        // A voice that has read on for a while isn't just looking around either.
        while (playing && look.home != null) {
            delay(5_000)
            narration.position?.let { look.moved(document.words.wordNumber(it), pageWords, now()) }
        }
    }
    val place = { look.home.takeIf { look.holds } ?: position }
    ReaderProgressEffects(document, narration, place, { scrollPosition }, savePosition)
    BackHandler(onBack = onClose)
    LaunchedEffect(playing) {
        if (!playing && follow && !look.holds) narration.spotFor(document, shared)?.let { position = it }
    }

    val spoken = narration.position?.takeIf { playing && follow }
    val span = screen.span?.takeIf { it.top.chapter == chapter }
    val bookmarked = span != null && tools.bookmarks.any { document.words.position(it) in span }
    val toggleBookmark = {
        if (span != null) {
            val next = tools.bookmarks.toggled(span, spoken ?: span.top, document.words::position)
            if (shared == null) tools.keepBookmarks(next) else onBookmarks(next)
        }
    }

    val layout = settings.layout
    val controls =
        ReaderControls(
            bookmarked,
            canBookmark = bookmarked || tools.bookmarks.size < MAX_BOOKMARKS,
            playing,
            narration.speed,
            settings.lineGuide,
            canTurnBack = chapter > 0 || !pager.atStart,
            canTurnOn = chapter < document.chapters.lastIndex || !pager.atEnd,
            onSearch = { showSearch = true },
            onContents = { showContents = true },
            onAppearance = { showSettings = true },
            onBookmark = toggleBookmark,
            onSpeak = { if (playing) narration.pause() else tools.picked = position },
            onGuide = { onSettings(settings.copy(lineGuide = it)) },
            onSpeed = { tools.choice = "Speed" },
            onSleep = { tools.choice = "Sleep" },
            onTurn = pager::turn,
        )
    val stay = {
        val held = look.holds
        look.clear()
        if (held) {
            narration.updateWhenPaused(document, position)
            narration.persist(position, savePosition)
        }
    }
    val wayBack: (@Composable () -> Unit)? = look.home?.let { { WayBack(it.percent, goBack, stay) } }

    Column(Modifier.fillMaxSize().readerLight(brightness), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!full) ReaderTopBar(document.book.title, onClose, controls.takeIf { layout == ReaderLayout.STANDARD })
        ReadingActions(tools, narration, onMarks, savePosition, shared) { at ->
            look.clear()
            stopped = null
            position = at
            scrollPosition = null
            follow = true
            tools.jump = ReaderJump(at, centered = true)
            narration.persist(at, savePosition)
        }
        if (!full && layout == ReaderLayout.STANDARD) ReaderToolRow(controls, wayBack)
        if (!follow && playing) {
            TextButton(onClick = {
                narration.position?.let {
                    position = it
                    tools.jump = ReaderJump(it, centered = true)
                }
                follow = true
            }) { Text("Back to reading spot", color = ReaderColors.Accent) }
        }
        Row(Modifier.weight(1f)) {
            if (layout == ReaderLayout.LEFT) ReaderRail(controls, layout, hidden = full)
            Box(
                Modifier.weight(1f).fillMaxHeight().onSizeChanged { area = it },
                contentAlignment = Alignment.TopCenter,
            ) {
                val shown = settings.copy(size = textSize)
                key(chapter) {
                    ChapterBody(
                        tools,
                        chapter,
                        position,
                        shown,
                        narration,
                        follow,
                        pager,
                        screen,
                        stopped?.takeIf { it.chapter == chapter && !playing },
                        onTap = { part -> layout.turnAt(part)?.let(pager::turn) ?: run { full = !full } },
                        leaveChapter,
                        onUserScroll = { if (playing) follow = false },
                    ) {
                        val speaking = narration.playing && narration.document?.key == document.key
                        if (!speaking && position.chapter == it.chapter) scrolled(it)
                    }
                }
                if (bookmarked) {
                    BookRibbon(Modifier.align(Alignment.TopEnd).padding(end = 8.dp), ReaderColors.Ivory)
                }
                if (layout.side && !full && wayBack != null) {
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) { wayBack() }
                }
            }
            if (layout == ReaderLayout.RIGHT) ReaderRail(controls, layout, hidden = full)
        }
        val at = spoken ?: span?.top ?: position
        val read = document.words.wordNumber(at) - document.words.chapterStart(chapter)
        ReaderFooter(
            document,
            ReaderProgress(
                // A finished book stays at 100%.
                if (position.percent == 100) at.copy(percent = 100) else document.words.position(at),
                if (pager.atEnd) pages.count else pages.page(at.item, document.words.partOfItem(at)),
                pages.count,
                readingMinutes(document.words.chapterWords(chapter) - read),
            ),
            tools.bookmarks,
            scrubber = !full,
            room = full || layout.side,
            onJump = jumpTo,
        )
        if (!full && layout == ReaderLayout.STANDARD) {
            ReaderPageBar(controls, chapter, document.chapters.size) { jumpTo(document.words.position(it, 0)) }
        }
        if (!full && layout == ReaderLayout.BOTTOM) {
            ReaderToolRow(controls, wayBack)
            ReaderBottomBar(controls)
        }
    }

    if (showSearch) {
        ReaderSearchSheet(tools.search, { showSearch = false }) {
            showSearch = false
            open(it)
        }
    }
    if (showContents) {
        ReaderContents(tools, chapter, { showContents = false }) {
            showContents = false
            jumpTo(it)
        }
    }
    if (showSettings) {
        ReaderAppearance(settings, onSettings, {
            TextSizeSlider(textSize, { textSize = it }) { onSettings(settings.copy(size = textSize)) }
            BrightnessSlider(brightness, { brightness = it }) { onSettings(settings.copy(brightness = brightness)) }
        }, {
            showSettings = false
            tools.choice = "Voice"
        }) { showSettings = false }
    }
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
