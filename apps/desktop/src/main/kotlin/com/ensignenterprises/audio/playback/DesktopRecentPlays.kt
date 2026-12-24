package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.platform.ShelfPreferences
import com.ensignenterprises.audio.progress.PlayLog

/** Records each item once as it becomes audible, and again when it starts again or goes on after a pause. */
internal class DesktopRecentPlays(preferences: ShelfPreferences) {
    val log = PlayLog(preferences)
    private var heard = false

    fun heard(timeline: PlaybackTimeline, index: Int) {
        if (heard) return
        heard = true
        timeline.playedEntry(index)?.let(log::record)
    }

    fun interrupted() {
        heard = false
    }
}
