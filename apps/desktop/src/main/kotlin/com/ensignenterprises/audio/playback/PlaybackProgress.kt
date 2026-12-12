package com.ensignenterprises.audio.playback

internal data class PlaybackProgress(
    val position: Long = 0,
    val ready: Boolean = false,
    val ended: Boolean = false,
    val seeks: Long = 0,
)

internal fun elapsed(ms: Long): String {
    val seconds = ms / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
