@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.roundToInt

internal data class PositionedText(
    val layout: TextLayoutResult,
    val words: List<IntRange>,
) {
    /** Zero on the first line. Some fonts start it a little lower, and a chapter would open scrolled down by that. */
    fun lineTop(word: Int): Int =
        words.getOrNull(word)?.let {
            val line = layout.getLineForOffset(it.first)
            if (line == 0) 0 else layout.getLineTop(line).roundToInt()
        } ?: 0

    fun wordAtHeight(y: Int): Int = words.wordAt(layout.getLineStart(line(y)))

    fun lastWordAtHeight(y: Int): Int = words.wordAt((layout.getLineEnd(line(y)) - 1).coerceAtLeast(0))

    private fun line(y: Int) = layout.getLineForVerticalPosition(y.toFloat())
}

/** What the chapter on screen shows, for the controls around it. */
internal class ReaderScreen {
    var span by mutableStateOf<ReaderSpan?>(null)

    /** Top of the line guide, from the top of the page. It stays there while the text scrolls. */
    var guideTop by mutableFloatStateOf(0f)
}

/** The words on screen in [chapter], without a line that is cut off at the bottom. */
internal fun LazyListState.span(
    chapter: Int,
    layouts: Map<Int, PositionedText>,
    lineHeight: Float,
): ReaderSpan? {
    val end = layoutInfo.viewportEndOffset - lineHeight
    val last = layoutInfo.visibleItemsInfo.lastOrNull { it.offset < end } ?: return null
    val top = layouts[firstVisibleItemIndex]?.wordAtHeight(firstVisibleItemScrollOffset) ?: 0
    val bottom = layouts[last.index]?.lastWordAtHeight((end - last.offset).toInt()) ?: 0
    return ReaderSpan(
        ReaderPosition(chapter, firstVisibleItemIndex, top),
        ReaderPosition(chapter, maxOf(last.index, firstVisibleItemIndex), bottom),
    )
}

/** Top and bottom of every line that is entirely on screen, from the top of the page. */
internal fun LazyListState.wholeLines(layouts: Map<Int, PositionedText>): List<ClosedFloatingPointRange<Float>> {
    val start = layoutInfo.viewportStartOffset
    val height = layoutInfo.viewportSize.height
    return layoutInfo.visibleItemsInfo.flatMap { item ->
        val layout = layouts[item.index]?.layout ?: return@flatMap emptyList()
        (0 until layout.lineCount).mapNotNull { line ->
            val top = item.offset - start + layout.getLineTop(line)
            val bottom = item.offset - start + layout.getLineBottom(line)
            (top..bottom).takeIf { top >= 0 && bottom <= height }
        }
    }
}

/** The first of the lines the guide is on. */
internal fun List<ClosedFloatingPointRange<Float>>.guideLine(top: Float): Int =
    indexOfFirst { it.start >= top - 1 }.let { if (it < 0) lastIndex else it }

/** Moves the guide past the lines it is on. Null when they are the last on this page. */
internal fun List<ClosedFloatingPointRange<Float>>.nextGuideTop(
    top: Float,
    forward: Boolean,
): Float? {
    val at = guideLine(top)
    return when {
        forward -> getOrNull(at + GUIDE_LINES)?.start
        at > 0 -> get((at - GUIDE_LINES).coerceAtLeast(0)).start
        else -> null
    }
}

/** Dims everything but the lines being read. */
internal fun DrawScope.drawGuide(
    lines: List<ClosedFloatingPointRange<Float>>,
    guideTop: Float,
) {
    if (lines.isEmpty()) return
    val at = lines.guideLine(guideTop)
    val top = lines[at].start
    val bottom = lines[minOf(at + GUIDE_LINES - 1, lines.lastIndex)].endInclusive
    val shade = ReaderColors.Background.copy(alpha = 0.78f)
    drawRect(shade, size = Size(size.width, top))
    drawRect(shade, Offset(0f, bottom), Size(size.width, (size.height - bottom).coerceAtLeast(0f)))
}

private const val GUIDE_LINES = 2
