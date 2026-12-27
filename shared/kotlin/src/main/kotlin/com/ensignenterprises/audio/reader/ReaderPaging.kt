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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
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

    /** [guideMoves] tells whether the line guide has more lines on this page to go to. */
    suspend fun watchEdges(
        list: LazyListState,
        guideMoves: (Boolean) -> Boolean,
    ) {
        snapshotFlow { list.layoutInfo.totalItemsCount > 0 }.collect { ready ->
            if (ready) {
                snapshotFlow {
                    (list.canScrollBackward || guideMoves(false)) to (list.canScrollForward || guideMoves(true))
                }.collect { (back, forward) ->
                    atStart = !back
                    atEnd = !forward
                }
            }
        }
    }

    /**
     * Moves one screen at a time and keeps a line of the page before in view. At the edge of the chapter
     * [leave] opens the next one, or returns false at the edge of the book. [moveGuide] returns true when the line
     * guide had more lines on this page to go to instead.
     */
    suspend fun turnPages(
        list: LazyListState,
        lineHeight: () -> Float,
        onScroll: (Boolean) -> Unit,
        leave: (Boolean) -> Boolean,
        moveGuide: (Boolean) -> Boolean,
    ) {
        for (forward in turns) {
            if (moveGuide(forward)) continue
            if (if (forward) list.canScrollForward else list.canScrollBackward) {
                onScroll(forward)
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
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { onChapter(chapter - 1) }, enabled = chapter > 0) {
            Icon(ReaderIcons.PreviousChapter, contentDescription = "Previous chapter")
        }
        PageButton(Icons.Default.KeyboardArrowUp, "Page up", enabled = chapter > 0 || !pager.atStart) {
            pager.turn(forward = false)
        }
        PageButton(Icons.Default.KeyboardArrowDown, "Page down", enabled = chapter + 1 < chapterCount || !pager.atEnd) {
            pager.turn(forward = true)
        }
        IconButton(onClick = { onChapter(chapter + 1) }, enabled = chapter + 1 < chapterCount) {
            Icon(ReaderIcons.NextChapter, contentDescription = "Next chapter")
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
