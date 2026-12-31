package com.ensignenterprises.audio.reader

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/** The words of a paragraph: read ones dimmed, a search result marked and the spoken one highlighted. */
internal fun styledPassage(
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

internal fun spokenWord(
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
