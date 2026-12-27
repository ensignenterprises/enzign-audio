package com.ensignenterprises.audio.reader

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlin.coroutines.coroutineContext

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

    /** The gap in the shelf. */
    var place by mutableStateOf<ShelfPlace?>(null)
        private set
    var spot: ShelfSpot? = null
        private set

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

    suspend fun putBack() = move(0f, BookStage.CLOSE_MILLIS)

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
    }
}

/** While a book is out, a screen reader reads that instead of the shelf. */
internal fun Modifier.quietWhile(bookIsOut: Boolean) = if (bookIsOut) clearAndSetSemantics { } else this

/** The case steps back, dark and out of focus, while a book is out. */
@Suppress("MagicNumber")
internal fun Modifier.behind(pull: BookPull) =
    graphicsLayer {
        val away = (pull.time * 3).coerceAtMost(1f)
        scaleX = 1 + 0.07f * away
        scaleY = scaleX
        clip = true
        val blur = 6.dp.toPx() * away
        renderEffect = if (blur > 0.5f) BlurEffect(blur, blur) else null
    }.drawWithContent {
        drawContent()
        val away = (pull.time * 3).coerceAtMost(1f)
        if (away > 0) drawRect(shade(0.58f * away))
    }
