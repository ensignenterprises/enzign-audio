package com.ensignenterprises.audio.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.TimeUnit

internal class DesktopSleepTimer(private val engine: DesktopPlaybackEngine) : SleepControl {
    private var deadline: Long? = null
    private var boundary = false
    private var book = false
    private var chapterEnd: Long? = null
    override var label: String? by mutableStateOf(null)
        private set

    override fun minutes(count: Int) = engine.submit {
        reset()
        deadline = now() + TimeUnit.MINUTES.toMillis(count.toLong())
        tick(engine.timerState())
    }

    override fun endOfChapter(book: Boolean) = engine.submit {
        reset()
        boundary = true
        this.book = book
        label = if (book) "Chapter end" else "Track end"
        retarget(engine.timerState())
    }

    override fun cancel() = engine.submit(::reset)

    fun tick(state: NowPlaying) {
        val remaining = deadline?.minus(now())
        if ((remaining != null && remaining <= 0) || chapterEnd?.let { state.progress.ready && state.progress.position >= it } == true) {
            engine.pauseForSleep()
            reset()
        } else if (remaining != null) {
            label = playbackTime(remaining)
        }
    }

    fun atTrackEnd(): Boolean {
        if (!boundary) return false
        reset()
        return true
    }

    fun clearBoundary() {
        if (boundary) reset()
    }

    fun retarget(state: NowPlaying) {
        if (boundary && book) {
            chapterEnd = state.entry?.item?.chapters?.firstOrNull { it.startMs > state.progress.position }?.startMs
        }
    }

    private fun reset() {
        deadline = null
        boundary = false
        chapterEnd = null
        label = null
    }

    private fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
}
