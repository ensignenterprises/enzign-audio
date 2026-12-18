package com.ensignenterprises.audio.playback

internal data class MpvProgress(
    val position: Long = 0,
    val ready: Boolean = false,
    val ended: Boolean = false,
    val seeks: Long = 0,
    val aheadMs: Long = 0,
    val buffering: Boolean = false,
)
