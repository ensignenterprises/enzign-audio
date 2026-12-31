package com.ensignenterprises.audio.playback

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.Loader
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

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

/**
 * Goes on with the server's conversion of the current track, unless that is what
 * failed. One that is still being made can't be opened further in, so it starts
 * from the beginning.
 */
internal fun ExoPlayer.playConverted(
    tracks: ConvertedTracks,
    reason: String,
): Boolean {
    val item = currentMediaItem
    val url =
        item
            ?.localConfiguration
            ?.uri
            ?.toString()
            ?.toHttpUrlOrNull()
            ?.let(tracks::convert)
    if (item == null || url == null) return false
    // Never the track: logs hold no library content.
    Log.w("Playback", "This device can't play a track as it is, so the server converts it: $reason")
    playInstead(item.withMediaUrl(url))
    return true
}

internal fun ExoPlayer.playInstead(item: MediaItem) {
    val index = currentMediaItemIndex
    val position = currentPosition
    replaceMediaItem(index, item)
    seekTo(index, position)
    prepare()
}

/** The audio itself is the problem, so that asking for the same file again can't help. */
@OptIn(UnstableApi::class)
internal fun PlaybackException.unplayable(): Boolean =
    when (errorCode) {
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        // How Media3 reports an output format it can't set up, such as some 24-bit WAV.
        PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        -> true
        // An extractor that trips over a damaged file.
        else -> generateSequence(cause) { it.cause }.any { it is Loader.UnexpectedLoaderException }
    }
