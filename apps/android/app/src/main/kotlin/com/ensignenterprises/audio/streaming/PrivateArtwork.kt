package com.ensignenterprises.audio.streaming

import android.content.Context
import coil3.ImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient

/**
 * Playlist artwork can identify a private library. Streaming pages fetch it with no
 * redirects and keep it off disk; callers allow only the service's own image hosts.
 */
internal fun privateArtworkLoader(context: Context): ImageLoader =
    ImageLoader
        .Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(OkHttpClient.Builder().followRedirects(false).build()))
        }.diskCache(null)
        .memoryCache(null)
        .build()
