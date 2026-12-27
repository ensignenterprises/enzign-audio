@file:Suppress("MagicNumber", "MatchingDeclarationName")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.api.models.EbookBookmark

/** Where the reader is, below the page. */
internal data class ReaderProgress(
    val at: ReaderPosition,
    val page: Int,
    val pages: Int,
    val minutesLeft: Int,
)

/** The book from end to end with its chapters and bookmarks. [onJump] runs when the finger lifts. */
@Composable
internal fun ReaderFooter(
    document: ReaderDocument,
    progress: ReaderProgress,
    bookmarks: List<EbookBookmark>,
    scrubber: Boolean,
    onJump: (ReaderPosition) -> Unit,
) {
    var dragged by remember(document.key) { mutableStateOf<Float?>(null) }
    val words = document.words
    val target = dragged?.let { words.positionOf(it.toInt()) }
    Column(Modifier.widthIn(max = 680.dp).fillMaxWidth()) {
        if (scrubber) {
            HorizontalDivider(color = ReaderColors.Line)
            val word = dragged ?: words.wordNumber(progress.at).toFloat()
            BookScrubber(document, word, bookmarks, { dragged = it }) {
                // The finger can lift before the last move is drawn.
                dragged?.let { onJump(words.positionOf(it.toInt())) }
                dragged = null
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = if (scrubber) 0.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (target != null) {
                Figure(document.chapters[target.chapter].title, "Chapter", Modifier.weight(1f))
                Figure("${target.percent}%", "Place in book")
            } else {
                Figure("${progress.page} / ${progress.pages}", "Page in chapter", Modifier.weight(1f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(ReaderIcons.Clock, contentDescription = null, Modifier.size(16.dp), tint = ReaderColors.Muted)
                    Figure("${progress.minutesLeft} min", "Left in chapter")
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    Figure("${progress.at.percent}%", "Book read")
                }
            }
        }
    }
}

@Composable
private fun Figure(
    text: String,
    label: String,
    modifier: Modifier = Modifier,
) = Text(
    text,
    modifier.semantics { contentDescription = "$label: $text" },
    color = ReaderColors.Muted,
    fontSize = 14.sp,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookScrubber(
    document: ReaderDocument,
    word: Float,
    bookmarks: List<EbookBookmark>,
    onDrag: (Float) -> Unit,
    onChosen: () -> Unit,
) {
    val words = document.words
    val last = (words.total - 1).coerceAtLeast(1).toFloat()
    val state = remember(document.key) { SliderState(word.coerceIn(0f, last), 0, 0f..last) }
    SideEffect { state.value = word.coerceIn(0f, last) }
    Box(Modifier.padding(horizontal = 18.dp).height(36.dp)) {
        Slider(
            state = state,
            onValueChange = onDrag,
            onValueChangeFinished = onChosen,
            thumb = { Box(Modifier.size(THUMB.dp).background(ReaderColors.Ivory, CircleShape)) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                    drawRect(ReaderColors.Line)
                    drawRect(ReaderColors.Ivory, size = Size(size.width * (word / last).coerceIn(0f, 1f), size.height))
                }
            },
            modifier =
                Modifier.align(Alignment.Center).semantics {
                    contentDescription = "Place in book"
                    stateDescription = "${words.positionOf(word.toInt()).percent}%"
                },
        )
        Canvas(Modifier.matchParentSize().padding(horizontal = (THUMB / 2).dp).clearAndSetSemantics {}) {
            for (chapter in 1..document.chapters.lastIndex) {
                val x = size.width * words.chapterStart(chapter) / last
                drawLine(ReaderColors.Muted, Offset(x, size.height * 0.62f), Offset(x, size.height * 0.8f), 1.dp.toPx())
            }
            bookmarks.forEach {
                // A bookmark from another copy of the book can be past the end of this one.
                val at = words.position(it.chapter, it.item, it.offset)
                drawRibbon(size.width * words.wordNumber(at) / last)
            }
        }
    }
}

private fun DrawScope.drawRibbon(x: Float) {
    val half = 3.5.dp.toPx()
    val height = 11.dp.toPx()
    val ribbon =
        Path().apply {
            moveTo(x - half, 0f)
            lineTo(x + half, 0f)
            lineTo(x + half, height)
            lineTo(x, height * 0.72f)
            lineTo(x - half, height)
            close()
        }
    drawPath(ribbon, ReaderColors.Ivory)
}

private const val THUMB = 14
