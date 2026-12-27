@file:Suppress("MagicNumber", "MatchingDeclarationName")

package com.ensignenterprises.audio.reader

import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Carries page turns from the buttons and keys to the chapter on screen. */
internal class ReaderPager {
    // Quick taps wait for the page before them. A held key must not pile up pages.
    private val turns = Channel<Boolean>(3)
    var atStart by mutableStateOf(false)
        private set
    var atEnd by mutableStateOf(false)
        private set

    fun turn(forward: Boolean) {
        turns.trySend(forward)
    }

    suspend fun watchEdges(list: LazyListState) {
        snapshotFlow { list.layoutInfo.totalItemsCount > 0 }.collect { ready ->
            if (ready) {
                snapshotFlow { list.canScrollBackward to list.canScrollForward }.collect { (back, forward) ->
                    atStart = !back
                    atEnd = !forward
                }
            }
        }
    }

    /**
     * Moves one screen at a time and keeps a line of the page before in view. At the edge of the chapter
     * [leave] opens the next one, or returns false at the edge of the book.
     */
    suspend fun turnPages(
        list: LazyListState,
        lineHeight: () -> Float,
        onScroll: () -> Unit,
        leave: (Boolean) -> Boolean,
    ) {
        for (forward in turns) {
            if (if (forward) list.canScrollForward else list.canScrollBackward) {
                onScroll()
                val viewport = list.layoutInfo.viewportSize.height
                val distance = pageDistance(viewport, lineHeight())
                try {
                    list.animateScrollBy(if (forward) distance else -distance, tween(220))
                } catch (_: CancellationException) {
                    // A drag took over the scroll. Only stop when the chapter itself is gone.
                    currentCoroutineContext().ensureActive()
                }
            } else if (leave(forward)) {
                // The new chapter takes the remaining turns.
                awaitCancellation()
            }
        }
    }
}

internal fun pageDistance(
    viewport: Int,
    lineHeight: Float,
): Float = maxOf(viewport - lineHeight, viewport / 2f)

@Composable
internal fun ReaderPageBar(
    chapter: Int,
    chapterCount: Int,
    pager: ReaderPager,
    onChapter: (Int) -> Unit,
) {
    HorizontalDivider(color = ReaderColors.Line)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { onChapter(chapter - 1) }, enabled = chapter > 0) {
            Icon(previousChapter, contentDescription = "Previous chapter")
        }
        PageButton(Icons.Default.KeyboardArrowUp, "Page up", enabled = chapter > 0 || !pager.atStart) {
            pager.turn(forward = false)
        }
        Text(
            "${chapter + 1} / $chapterCount",
            Modifier.semantics { contentDescription = "Chapter ${chapter + 1} of $chapterCount" },
            color = ReaderColors.Muted,
            fontSize = 14.sp,
        )
        PageButton(Icons.Default.KeyboardArrowDown, "Page down", enabled = chapter + 1 < chapterCount || !pager.atEnd) {
            pager.turn(forward = true)
        }
        IconButton(onClick = { onChapter(chapter + 1) }, enabled = chapter + 1 < chapterCount) {
            Icon(nextChapter, contentDescription = "Next chapter")
        }
    }
}

@Composable
private fun PageButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedIconButton(
        onClick = onClick,
        modifier = Modifier.size(width = 64.dp, height = 48.dp),
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, ReaderColors.Muted.copy(alpha = if (enabled) 0.6f else 0.25f)),
    ) {
        Icon(icon, contentDescription = label, Modifier.size(28.dp))
    }
}

private val previousChapter = chapterIcon("PreviousChapter", bar = 6f, tail = 18f, tip = 10f)
private val nextChapter = chapterIcon("NextChapter", bar = 18f, tail = 6f, tip = 14f)

private fun chapterIcon(
    name: String,
    bar: Float,
    tail: Float,
    tip: Float,
): ImageVector =
    ImageVector
        .Builder(name, 24.dp, 24.dp, 24f, 24f)
        .path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(bar, 5f)
            verticalLineTo(19f)
            moveTo(tail, 6f)
            lineTo(tip, 12f)
            lineTo(tail, 18f)
        }.build()
