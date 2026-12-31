package com.ensignenterprises.audio.playback

import okhttp3.HttpUrl

/**
 * The tracks this device could not play as they are, which the server converts
 * instead. Remembered until the service ends, so that they start converted
 * the next time.
 */
internal class ConvertedTracks {
    private val paths = mutableSetOf<String>()

    /** The [url] of a track, asking for its conversion if the original failed before. */
    fun url(url: HttpUrl): HttpUrl = if (url.encodedPath in paths && !url.isCleaned) url.converted() else url

    /** What to play after the audio at [url] failed, or null if that was the server's conversion already. */
    fun convert(url: HttpUrl): HttpUrl? {
        if (url.isCleaned || url.queryParameter(FORMATS) == AAC_FORMAT) return null
        paths += url.encodedPath
        return url.converted()
    }

    /** The server makes a cleaned voice in a format that every device plays. */
    private val HttpUrl.isCleaned get() = queryParameter("voice") != null

    private fun HttpUrl.converted() = newBuilder().setQueryParameter(FORMATS, AAC_FORMAT).build()

    private companion object {
        const val FORMATS = "formats"
    }
}
