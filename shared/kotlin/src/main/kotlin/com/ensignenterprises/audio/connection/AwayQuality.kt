package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.platform.ShelfPreferences
import okhttp3.HttpUrl

/**
 * Whether lossless music may arrive away from home as a smaller copy that
 * sounds the same to nearly everyone. Each device has its own choice.
 */
internal class AwayQuality(
    private val preferences: ShelfPreferences,
) {
    val savesData get() = !preferences.getBoolean(ORIGINAL, false)

    fun choose(savesData: Boolean) = preferences.update(ORIGINAL to !savesData)

    companion object {
        /** The name of the preferences that hold it. */
        const val STORE = "playback-choices"
        private const val ORIGINAL = "original-away"
    }
}

/**
 * Asks for the smaller copy of a track, or to prepare one. The server sends the
 * original while it has no copy, and a server that doesn't know this always does.
 */
internal fun HttpUrl.savingData(): HttpUrl =
    if (SAVING.any(encodedPath::startsWith)) newBuilder().setQueryParameter("quality", "high").build() else this

/** Marks a request for the original on every route. A download stays on the device, so it is worth its size. */
internal object OriginalOnly

private val SAVING = listOf("/api/v1/media/tracks/", "/api/v1/library/prewarm/")
