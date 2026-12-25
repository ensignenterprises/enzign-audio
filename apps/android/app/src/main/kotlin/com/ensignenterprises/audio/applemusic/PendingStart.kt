package com.ensignenterprises.audio.applemusic

/**
 * What to play once MusicKit's player exists, which takes seconds the first time. A pause
 * in the meantime is kept, so the player never starts over something else later.
 */
internal class PendingStart<T : Any> {
    private var item: T? = null
    private var playing = false

    fun play(item: T) {
        this.item = item
        playing = true
    }

    fun pause() {
        playing = false
    }

    fun resume() {
        playing = true
    }

    /** Hands over the latest item and whether it should start at once; null when nothing waits. */
    fun take(): Pair<T, Boolean>? = item?.let { it to playing }.also { item = null }
}
