package com.ensignenterprises.audio.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue

/**
 * Looking at another part of the book without losing the place. After a jump
 * the saved place stays at [home] until the reader has read on for a few
 * pages, goes back, or chooses to stay.
 */
internal class ReaderLookAround(
    home: ReaderPosition? = null,
    holds: Boolean = false,
) {
    /** Where one tap leads back to. */
    var home by mutableStateOf(home)
        private set

    /** Whether the saved place is still [home]. A voice takes the saved place along when it jumps. */
    var holds by mutableStateOf(holds)
        private set

    private var landed: Int? = null
    private var since = 0L

    fun jump(
        from: ReaderPosition,
        word: Int,
        speaking: Boolean,
        now: Long,
    ) {
        // After a voice jumped along and stopped there, its place is the saved one.
        if (home == null || !holds && !speaking) home = from
        holds = !speaking
        landed = word
        since = now
    }

    /** Reports the word now at the top of the screen. True once this counts as reading, not looking. */
    fun moved(
        word: Int,
        pageWords: Int,
        now: Long,
    ): Boolean {
        if (home == null) return false
        // Unknown after the screen was rotated. Count from here.
        val start = minOf(landed ?: word.also { since = now }, word)
        landed = start
        val pages = (word - start).toFloat() / pageWords.coerceAtLeast(1)
        val seconds = (now - since) / MILLIS
        val reading = (pages >= FEW_PAGES && seconds >= SKIMMING) || (pages >= ONE_PAGE && seconds >= SETTLED)
        if (reading) clear()
        return reading
    }

    fun clear() {
        home = null
        holds = false
        landed = null
    }

    companion object {
        private const val MILLIS = 1000L

        // A page button leaves a line in view and paragraphs differ, so a page is a little less than one.
        private const val ONE_PAGE = 0.7f
        private const val FEW_PAGES = 2.5f
        private const val SKIMMING = 15
        private const val SETTLED = 60

        val saver =
            listSaver<ReaderLookAround, Int>(
                save = { look ->
                    val holds = if (look.holds) 1 else 0
                    look.home?.let { listOf(it.chapter, it.item, it.offset, it.percent, holds) }.orEmpty()
                },
                restore = {
                    if (it.isEmpty()) {
                        ReaderLookAround()
                    } else {
                        ReaderLookAround(ReaderPosition(it[0], it[1], it[2], it[LAST - 1]), it[LAST] == 1)
                    }
                },
            )
        private const val LAST = 4
    }
}
