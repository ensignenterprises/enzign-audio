package com.ensignenterprises.audio.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.ensignenterprises.audio.connection.DeviceConnection
import okhttp3.OkHttpClient
import java.io.IOException

@OptIn(UnstableApi::class)
internal fun playbackEngine(
    context: Context,
    connection: DeviceConnection?,
): ExoPlayer {
    val client =
        connection?.client ?: OkHttpClient
            .Builder()
            .addInterceptor { throw IOException("Pair a server before playing") }
            .build()
    return ExoPlayer
        .Builder(
            context,
            ProgressiveMediaSource
                .Factory(OkHttpDataSource.Factory(client))
                .setLoadErrorHandlingPolicy(LibraryLoadErrors()),
        ).setLoadControl(
            DefaultLoadControl
                .Builder()
                .setBufferDurationsMs(TARGET_BUFFER_MS, TARGET_BUFFER_MS, START_BUFFER_MS, REBUFFER_MS)
                .setTargetBufferBytes(MAX_BUFFER_BYTES)
                // Skipping back plays from memory instead of opening the stream again.
                .setBackBuffer(BACK_BUFFER_MS, true)
                .build(),
        ).setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
        .apply { preloadConfiguration = ExoPlayer.PreloadConfiguration(NEXT_TRACK_BUFFER_US) }
}

/**
 * Media3 stops reading once it is far enough ahead, and the connection can end
 * meanwhile. A file goes on from the same byte once, unnoticed. Anything else
 * goes to the service, which can cancel recovery when playback intent changes.
 */
@OptIn(UnstableApi::class)
internal class LibraryLoadErrors : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val load = loadErrorInfo.loadEventInfo
        val ranges = load.responseHeaders.entries.find { it.key.equals("Accept-Ranges", ignoreCase = true) }
        val file = ranges != null && "bytes" in ranges.value
        val dropped = load.bytesLoaded > 0 && loadErrorInfo.errorCount == 1
        val refused = loadErrorInfo.exception is HttpDataSource.InvalidResponseCodeException
        return if (file && dropped && !refused) 0 else C.TIME_UNSET
    }
}

private const val TARGET_BUFFER_MS = 120_000
private const val BACK_BUFFER_MS = 60_000
private const val START_BUFFER_MS = 1500
private const val REBUFFER_MS = 2500
private const val MAX_BUFFER_BYTES = 96 * 1024 * 1024
private const val NEXT_TRACK_BUFFER_US = 10_000_000L
