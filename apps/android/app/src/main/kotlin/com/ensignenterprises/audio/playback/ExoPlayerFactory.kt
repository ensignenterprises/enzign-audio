package com.ensignenterprises.audio.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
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
                .Factory(LibraryDataSource.Factory(client) { connection?.savedPieces(it) })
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
        .apply { addListener(NextTrackPreload(this)) }
}

/**
 * Opens the next track early, except one that the server converts. Its finished
 * copy may not be there yet, and the server drops a live conversion that nobody
 * reads for 30 seconds. The track would then stop where the early part ends.
 * Such a track loads once the current one is complete, and is read from then on.
 */
@OptIn(UnstableApi::class)
private class NextTrackPreload(
    private val player: ExoPlayer,
) : Player.Listener {
    init {
        update()
    }

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) = update()

    /** Media3 opens the track after the last one it is loading, which can be some short tracks ahead. */
    private fun update() {
        val converted =
            player.following(LOOKAHEAD).any {
                it.localConfiguration?.uri?.getQueryParameter("formats") == AAC_FORMAT
            }
        val wanted = if (converted) ExoPlayer.PreloadConfiguration.DEFAULT else early
        if (player.preloadConfiguration != wanted) player.preloadConfiguration = wanted
    }

    private companion object {
        const val LOOKAHEAD = 10
        val early = ExoPlayer.PreloadConfiguration(NEXT_TRACK_BUFFER_US)
    }
}

// Recovery is driven by the service, which can cancel when playback intent changes.
@OptIn(UnstableApi::class)
private class LibraryLoadErrors : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
}

private const val TARGET_BUFFER_MS = 120_000
private const val BACK_BUFFER_MS = 60_000
private const val START_BUFFER_MS = 1500
private const val REBUFFER_MS = 2500
private const val MAX_BUFFER_BYTES = 96 * 1024 * 1024
private const val NEXT_TRACK_BUFFER_US = 10_000_000L
