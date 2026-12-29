@file:Suppress("MagicNumber", "LongParameterList")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.api.models.EbookMark
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlin.math.abs

private class ReaderScrollInteraction(
    val seek: ReaderSeek?,
)

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod")
internal fun ChapterBody(
    tools: ReadingTools,
    chapter: Int,
    position: ReaderPosition,
    settings: ReaderSettings,
    narration: ReaderNarration,
    follow: Boolean,
    pager: ReaderPager,
    screen: ReaderScreen,
    stopped: ReaderPosition?,
    onTap: () -> Unit,
    onLeave: (Boolean) -> Boolean,
    onUserScroll: () -> Unit,
    onLocation: (ReaderPosition) -> Unit,
) {
    val document = tools.document
    val content = document.chapters[chapter]
    val initial = remember { document.words.position(position) }
    val list = rememberLazyListState(initial.item)
    val layouts = remember { mutableStateMapOf<Int, PositionedText>() }
    val report by rememberUpdatedState(onLocation)
    val userScroll by rememberUpdatedState(onUserScroll)
    val interacted = remember { androidx.compose.runtime.mutableStateOf<ReaderScrollInteraction?>(null) }
    var restored by remember { mutableStateOf(false) }
    // While the voice reads elsewhere, the saved place is the voice's and this is the reader's.
    var seen by remember { mutableStateOf<ReaderPosition?>(null) }
    val leave by rememberUpdatedState(onLeave)
    val tap by rememberUpdatedState(onTap)
    val place by rememberUpdatedState(position)
    val lineHeight by rememberUpdatedState(with(LocalDensity.current) { lineHeight(settings.size).toPx() })
    // The spoken word shows the line by itself.
    val guided by rememberUpdatedState(
        settings.lineGuide && !(follow && narration.playing && narration.document?.key == document.key),
    )
    val userScrolled = {
        interacted.value = ReaderScrollInteraction(narration.latestSeek)
        userScroll()
    }
    val connection =
        remember {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (source == NestedScrollSource.UserInput && available.y != 0f) {
                        userScrolled()
                    }
                    return Offset.Zero
                }
            }
        }

    suspend fun scroll(
        to: ReaderPosition,
        center: Boolean,
    ) {
        if (list.layoutInfo.visibleItemsInfo.none { it.index == to.item }) list.scrollToItem(to.item)
        if (to.offset > 0) snapshotFlow { layouts[to.item] }.first { it != null }
        val y = layouts[to.item]?.lineTop(to.offset) ?: 0
        val viewport = list.layoutInfo.viewportSize.height
        val rowY =
            list.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index == to.item }
                ?.offset
        if (!center || rowY == null || abs(rowY + y - viewport / 2) > viewport / 5) {
            list.scrollToItem(to.item, y - if (center) viewport / 2 else 0)
        }
    }

    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 }
        if (initial.offset > 0) snapshotFlow { layouts[initial.item] }.first { it != null }
        scroll(initial, center = false)
        restored = true
        // Layout can clamp the scroll near the chapter end. Only a user scroll can supersede the restored word.
        snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collect { (item, y) ->
            if (interacted.value?.let { it.seek === narration.latestSeek } == true) {
                val top = document.words.position(chapter, item, layouts[item]?.wordAtHeight(y) ?: 0)
                seen = top
                report(top)
            }
        }
    }
    LaunchedEffect(tools.jump) {
        tools.jump?.takeIf { it.position.chapter == chapter }?.let {
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { count -> count > 0 }
            interacted.value = null
            scroll(it.position, center = it.centered)
            tools.jump = null
        }
    }
    val nextGuide = { forward: Boolean ->
        if (guided) list.wholeLines(layouts).nextGuideTop(screen.guideTop, forward) else null
    }
    LaunchedEffect(list) { pager.watchEdges(list) { nextGuide(it) != null } }
    LaunchedEffect(list) {
        snapshotFlow { restored && tools.jump == null }.first { it }
        pager.turnPages(list, { lineHeight }, { forward ->
            userScrolled()
            screen.guideTop = if (forward) 0f else Float.MAX_VALUE
        }, {
            val left = leave(it)
            // At the edge of the book the guide stays where it is.
            if (left) screen.guideTop = if (it) 0f else Float.MAX_VALUE
            left
        }) { forward ->
            val next = nextGuide(forward)
            if (next != null) screen.guideTop = next
            next != null
        }
    }
    LaunchedEffect(list) { snapshotFlow { list.span(chapter, layouts, lineHeight) }.collect { screen.span = it } }
    val shownSize = remember { mutableStateOf(settings.size) }
    LaunchedEffect(settings.size) {
        if (shownSize.value == settings.size) return@LaunchedEffect
        shownSize.value = settings.size
        // Larger text moves every line. Keep the same word at the top, and don't report the move as reading.
        val speaking = narration.playing && narration.document?.key == document.key
        if (!speaking || !follow) {
            interacted.value = null
            val anchor = seen?.takeIf { speaking } ?: place
            val item = anchor.item
            if (list.layoutInfo.visibleItemsInfo.none { it.index == item }) list.requestScrollToItem(item)
            val fontSize = passageSize(settings, item).sp
            val text =
                snapshotFlow { layouts[item] }.first {
                    it
                        ?.layout
                        ?.layoutInput
                        ?.style
                        ?.fontSize == fontSize
                }
            // The text reports from inside the layout, which would overwrite a request made before it ends.
            withFrameNanos {}
            list.requestScrollToItem(item, text?.lineTop(anchor.offset) ?: 0)
        }
    }
    LaunchedEffect(narration, follow) {
        if (follow) {
            snapshotFlow {
                narration.position?.takeIf {
                    narration.playing && narration.document?.key == document.key && it.chapter == chapter
                }
            }.conflate().collect { at ->
                if (at != null) {
                    interacted.value = null
                    scroll(at, center = true)
                    delay(140)
                }
            }
        }
    }
    LazyColumn(
        Modifier
            .widthIn(max = 680.dp)
            .fillMaxSize()
            .nestedScroll(connection)
            .pointerInput(Unit) { detectTapGestures { tap() } }
            .drawWithContent {
                drawContent()
                if (guided) drawGuide(list.wholeLines(layouts), screen.guideTop)
            },
        state = list,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 24.dp),
    ) {
        item {
            Passage(tools, chapter, 0, content.title, settings, narration, layouts, stopped?.item == 0) { tap() }
        }
        itemsIndexed(content.blocks) { index, block ->
            if (block.isBlank()) {
                Spacer(Modifier.height((settings.size / 2).dp))
            } else {
                val here = stopped?.item == index + 1
                Passage(tools, chapter, index + 1, block, settings, narration, layouts, here) { tap() }
            }
        }
    }
}

@Composable
@Suppress("LongMethod")
private fun Passage(
    tools: ReadingTools,
    chapter: Int,
    item: Int,
    block: String,
    settings: ReaderSettings,
    narration: ReaderNarration,
    layouts: MutableMap<Int, PositionedText>,
    stoppedHere: Boolean,
    onTap: () -> Unit,
) {
    val words = remember(block) { readerWords(block) }
    val mark = tools.marks.find { it.chapter == chapter && it.item == item }
    val highlight by remember(tools, narration, chapter, item) {
        derivedStateOf {
            val at = narration.position?.takeIf { narration.document?.key == tools.document.key }
            spokenWord(at, chapter, item, words.size)
        }
    }
    val found =
        tools.search.shown?.let {
            tools.document.words.wordsOf(it.words, chapter, item)
        }
    val text =
        remember(block, highlight, settings.dimRead, found) {
            styledPassage(block, words, highlight, settings.dimRead, found)
        }
    DisposableEffect(item) { onDispose { layouts.remove(item) } }
    val read = { word: Int -> tools.picked = tools.document.words.position(chapter, item, word) }
    val edit = { tools.editing = mark ?: EbookMark(chapter, item, "") }
    val heading = item == 0
    val fontSize = passageSize(settings, item)
    var held by remember { mutableStateOf<HeldText?>(null) }
    Box {
        Text(
            text,
            Modifier
                .background(ReaderColors.Accent.copy(alpha = if (mark != null) 0.22f else 0f))
                .drawBehind {
                    if (stoppedHere) {
                        val x = -12.dp.toPx()
                        drawLine(ReaderColors.Ivory, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                    }
                }.semantics {
                    if (heading) heading()
                    if (stoppedHere) stateDescription = "You stopped here"
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Read from here") {
                                read(0)
                                true
                            },
                            CustomAccessibilityAction("Highlight") {
                                edit()
                                true
                            },
                        )
                }.pointerInput(block) {
                    detectTapGestures(
                        onTap = { onTap() },
                        onLongPress = { point ->
                            val character = layouts[item]?.layout?.getOffsetForPosition(point) ?: 0
                            held = HeldText(DpOffset(point.x.toDp(), point.y.toDp()), words.wordAt(character))
                        },
                    )
                }.padding(bottom = if (heading) 20.dp else 0.dp),
            color = ReaderColors.Ivory,
            fontFamily = if (heading || settings.font == ReaderFont.SERIF) FontFamily.Serif else FontFamily.SansSerif,
            fontSize = fontSize.sp,
            lineHeight = lineHeight(fontSize),
            onTextLayout = { layouts[item] = PositionedText(it, words) },
        )
        held?.let { at ->
            val close = { held = null }
            // From the top left corner of the paragraph, where a zero-sized anchor stays put as the menu opens.
            Box {
                DropdownMenu(expanded = true, onDismissRequest = close, offset = at.point) {
                    HeldAction("Read from here", ReaderIcons.Speak) {
                        close()
                        read(at.word)
                    }
                    HeldAction("Highlight", ReaderIcons.Highlight) {
                        close()
                        edit()
                    }
                }
            }
        }
    }
}

/** What a finger is held on. */
private class HeldText(
    val point: DpOffset,
    val word: Int,
)

@Composable
private fun HeldAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) = DropdownMenuItem(
    text = { Text(label) },
    onClick = onClick,
    leadingIcon = { Icon(icon, contentDescription = null) },
)

private fun passageSize(
    settings: ReaderSettings,
    item: Int,
) = settings.size + if (item == 0) 8 else 0

internal fun lineHeight(fontSize: Int) = (fontSize * 1.48f).sp

private fun styledPassage(
    block: String,
    words: List<IntRange>,
    highlight: Int,
    dimRead: Boolean,
    found: IntRange?,
) = buildAnnotatedString {
    append(block)
    if (dimRead && highlight > 0) {
        val end = words.getOrNull(highlight)?.first ?: block.length
        addStyle(SpanStyle(color = ReaderColors.Muted), 0, end)
    }
    found?.let {
        val style = SpanStyle(background = ReaderColors.Ivory, color = ReaderColors.Background)
        addStyle(style, words[it.first].first, words[it.last].last + 1)
    }
    words.getOrNull(highlight)?.let {
        val style = SpanStyle(background = ReaderColors.Accent, color = ReaderColors.Ink)
        addStyle(style, it.first, it.last + 1)
    }
}

private fun spokenWord(
    at: ReaderPosition?,
    chapter: Int,
    item: Int,
    wordCount: Int,
): Int =
    when {
        at == null -> -1
        at.chapter > chapter || (at.chapter == chapter && at.item > item) -> wordCount
        at.chapter == chapter && at.item == item -> at.offset
        else -> -1
    }
