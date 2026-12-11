package com.ensignenterprises.audio.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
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
            ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(client)),
        ).setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
}
