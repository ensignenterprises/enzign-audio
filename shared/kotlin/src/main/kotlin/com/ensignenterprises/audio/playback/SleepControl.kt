package com.ensignenterprises.audio.playback

internal interface SleepControl {
    val label: String?

    fun minutes(count: Int)

    fun endOfChapter(book: Boolean)

    fun cancel()
}
