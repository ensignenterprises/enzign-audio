package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.platform.ShelfPreferences
import okhttp3.HttpUrl

/** The stories this device plays cleaned up, remembered for each pairing next to its queues. */
internal class CleanVoices(
    private val preferences: ShelfPreferences,
) {
    operator fun contains(book: String): Boolean = preferences.getBoolean(KEY + book, false)

    fun set(
        book: String,
        clean: Boolean,
    ) = preferences.update(KEY + book to true.takeIf { clean })

    /** The [url] of one of [book]'s parts, asking for its cleaned version if that was chosen. */
    fun url(
        url: HttpUrl,
        book: String?,
    ): HttpUrl {
        val builder = url.newBuilder().removeAllQueryParameters(VOICE)
        if (book != null && book in this) builder.addQueryParameter(VOICE, CLEAN)
        return builder.build()
    }

    private companion object {
        const val KEY = "playback.cleanVoice."
        const val VOICE = "voice"
        const val CLEAN = "clean"
    }
}
