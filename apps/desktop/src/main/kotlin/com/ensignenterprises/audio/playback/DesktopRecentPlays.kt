package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.platform.ShelfPreferences
import com.ensignenterprises.audio.progress.PlayLog

/** Records each item once as it becomes audible, and again when it goes on after a pause. */
internal class DesktopRecentPlays(preferences: ShelfPreferences) {
    val log = PlayLog(preferences)
    private var heard: PlaybackItem? = null

    fun heard(timeline: PlaybackTimeline, index: Int) {
        val item = timeline.items.getOrNull(index)
        if (item == null || item === heard) return
        heard = item
        timeline.playedEntry(index)?.let(log::record)
    }

    fun paused() {
        heard = null
    }
}
