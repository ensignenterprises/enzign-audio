@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Counts the pages of a chapter from the length of its text. The page draws
 * only the paragraphs near the screen, so the real height isn't known. The
 * same screen and text size always give the same numbers.
 */
internal class ReaderPages(
    chapter: ReaderChapter,
    textSize: Int,
    charactersPerLine: Float,
    private val linesPerPage: Float,
) {
    /** Lines above each item, and the whole height last. */
    private val lines: FloatArray

    init {
        val perLine = charactersPerLine.coerceAtLeast(1f)
        val title = (textSize + TITLE_EXTRA).toFloat() / textSize
        val heights =
            listOf(ceil(chapter.title.length * title / perLine) * title + 1) +
                chapter.blocks.map { if (it.isBlank()) BLANK else ceil(it.length / perLine) }
        lines = heights.runningFold(0f, Float::plus).toFloatArray()
    }

    val count = ceil(lines.last() / linesPerPage.coerceAtLeast(1f)).toInt().coerceAtLeast(1)

    /** The page, from 1, whose top is [part] of the way through [item]. */
    fun page(
        item: Int,
        part: Float,
    ): Int {
        val at = item.coerceIn(0, lines.size - 2)
        val above = lines[at] + (lines[at + 1] - lines[at]) * part
        return ((above / linesPerPage.coerceAtLeast(1f)).roundToInt() + 1).coerceIn(1, count)
    }

    private companion object {
        const val TITLE_EXTRA = 8
        const val BLANK = 0.34f
    }
}

private const val WORDS_PER_MINUTE = 230f

/** Minutes a usual reader takes for [words], at least one. */
internal fun readingMinutes(words: Int): Int = ceil(words / WORDS_PER_MINUTE).toInt().coerceAtLeast(1)

/** The text size sample that line lengths are counted with. */
private const val SAMPLE = "It was the first of many quiet evenings, and nobody in the house said a word. "

internal data class ReaderTextStyle(
    val size: Int,
    val font: ReaderFont,
)

/** The pages of a chapter in an [area] of this size. */
@Composable
internal fun rememberReaderPages(
    chapter: ReaderChapter,
    text: ReaderTextStyle,
    area: IntSize,
): ReaderPages {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(chapter, text, area, density) {
        val family = if (text.font == ReaderFont.SERIF) FontFamily.Serif else FontFamily.SansSerif
        val style = TextStyle(fontFamily = family, fontSize = text.size.sp)
        val character =
            measurer
                .measure(SAMPLE, style, softWrap = false)
                .size.width
                .toFloat() / SAMPLE.length
        with(density) {
            val width = minOf(area.width.toFloat(), 680.dp.toPx()) - 48.dp.toPx()
            val line = lineHeight(text.size).toPx()
            // Lines break before a word that doesn't fit, which leaves about half a word empty.
            ReaderPages(chapter, text.size, width / character - 3, pageDistance(area.height, line) / line)
        }
    }
}
