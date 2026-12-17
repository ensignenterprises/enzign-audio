package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.FINISHED_PREFIX
import com.ensignenterprises.audio.progress.PART_PREFIX
import com.ensignenterprises.audio.progress.POSITION_PREFIX
import com.ensignenterprises.audio.progress.RATE_PREFIX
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
        val position = BookPosition(book, item.id, state.progress.position, System.currentTimeMillis(), state.speed, finished)
        // A fresh timestamp on an unchanged position would beat newer progress from another device.
        if (!preferences.holdsPosition(position)) preferences.savePosition(position)
    }
}

internal fun ShelfPreferences.holdsPosition(position: BookPosition): Boolean =
    read {
        val book = position.bookId
        getString(PART_PREFIX + book, null) == position.partId &&
            getLong(POSITION_PREFIX + book, -1) == position.positionMs &&
            getFloat(RATE_PREFIX + book, -1f) == position.rate &&
            getBoolean(FINISHED_PREFIX + book, false) == position.finished
    }
