package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.ProgressUploader
import com.ensignenterprises.audio.progress.savePosition
import java.util.concurrent.TimeUnit

internal class DesktopBookProgress(api: ProgressApi, private val preferences: ShelfPreferences) {
    val uploader = ProgressUploader(api, preferences)
    private var lastSave = System.nanoTime()

    fun periodic(state: NowPlaying) {
        if (state.active && !state.paused && System.nanoTime() - lastSave >= TimeUnit.SECONDS.toNanos(5)) save(state)
    }

    fun save(state: NowPlaying, finished: Boolean = false) {
        val item = state.entry?.item ?: return
        val book = item.bookId ?: return
        if (state.progress.ended || state.failed) return
        lastSave = System.nanoTime()
        preferences.savePosition(BookPosition(book, item.id, state.progress.position, System.currentTimeMillis(), state.speed, finished))
    }
}
