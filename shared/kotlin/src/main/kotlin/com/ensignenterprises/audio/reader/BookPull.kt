@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/** One place on the shelf. A started book stands there twice: face out, and among the others. */
internal data class ShelfPlace(
    val book: Long,
    val faceOut: Boolean,
)

/** The book in the reader's hands, shared by the shelf it leaves and the screen that opens it. */
internal class BookPull {
    /** 0 on the shelf, 1 lying open. */
    var time by mutableFloatStateOf(0f)
        private set

    /** How far the case has stepped back, from 0 to 1. */
    val away by derivedStateOf { (time * 3).coerceAtMost(1f) }
    val blur by derivedStateOf { (away * 8).roundToInt() * 0.75f }

    /** The gap in the shelf. */
    var place by mutableStateOf<ShelfPlace?>(null)
        private set
    var spot by mutableStateOf<ShelfSpot?>(null)
        private set
    private var room: LayoutCoordinates? = null
    private var case: LayoutCoordinates? = null

    /** Finds the place of a book as if the case hadn't stepped back. */
    fun find(
        book: LayoutCoordinates,
        faceOut: Boolean,
        lean: Float,
    ): ShelfSpot? {
        val room = room
        val case = case
        if (room?.isAttached != true || case?.isAttached != true || !book.isAttached) return null
        val at = room.positionInRoot() + case.localPositionOf(book, Offset.Zero)
        return ShelfSpot(at.x, at.y, book.size.width.toFloat(), book.size.height.toFloat(), faceOut, lean)
    }

    private var gap: (() -> ShelfSpot?)? = null

    /** The shelf was laid out, maybe anew in another window size, with the gap of [place] on it. */
    fun laidOut(
        place: ShelfPlace,
        find: () -> ShelfSpot?,
    ) {
        if (place == this.place) gap = find
    }

    /** Where the case stands, outside and inside the layer that scales it. */
    fun room(at: LayoutCoordinates) {
        room = at
    }

    fun case(at: LayoutCoordinates) {
        case = at
    }

    fun take(
        place: ShelfPlace,
        spot: ShelfSpot?,
    ) {
        time = 0f
        this.place = place
        this.spot = spot
    }

    suspend fun open() {
        if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) time = 1f
        move(1f, BookStage.OPEN_MILLIS)
    }

    suspend fun putBack() {
        spot = gap?.invoke() ?: spot
        move(0f, BookStage.CLOSE_MILLIS)
    }

    /** Goes on from wherever the book is, so it can be put back while it is still opening. */
    private suspend fun move(
        to: Float,
        fullMillis: Int,
    ) {
        val millis = (fullMillis * kotlin.math.abs(to - time)).toInt()
        animate(time, to, animationSpec = tween(millis, easing = LinearEasing)) { value, _ -> time = value }
    }

    fun release() {
        time = 0f
        place = null
        spot = null
        gap = null
    }

    companion object {
        /** A book that was out when the screen was made anew lies open again. */
        val saver =
            listSaver<BookPull, Long>(
                save = { pull -> pull.place?.let { listOf(it.book, if (it.faceOut) 1L else 0L) }.orEmpty() },
                restore = { saved ->
                    BookPull().apply {
                        if (saved.size == 2) {
                            place = ShelfPlace(saved[0], saved[1] == 1L)
                            time = 1f
                        }
                    }
                },
            )
    }
}

/** While a book is out, a screen reader reads that instead of the shelf. */
internal fun Modifier.quietWhile(bookIsOut: Boolean) = if (bookIsOut) clearAndSetSemantics { } else this

/**
 * The case steps back, dark and out of focus, while a book is out. Blurring is the costly part, so the blur
 * changes in steps and nothing here changes any more once the case has settled.
 */
internal fun Modifier.behind(pull: BookPull) =
    drawWithContent {
        drawContent()
        if (pull.away > 0) drawRect(shade(0.58f * pull.away))
    }.onGloballyPositioned(pull::room)
        .graphicsLayer {
            scaleX = 1 + 0.07f * pull.away
            scaleY = scaleX
            clip = true
            val blur = pull.blur.dp.toPx()
            renderEffect = if (blur > 0) BlurEffect(blur, blur) else null
        }.onGloballyPositioned(pull::case)
