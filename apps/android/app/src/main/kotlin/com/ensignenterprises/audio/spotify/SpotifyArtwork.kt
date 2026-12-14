package com.ensignenterprises.audio.spotify

import android.content.Context
import coil3.ImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Playlist artwork can identify a private library. Fetch it only from Spotify and keep it off disk. */
internal fun spotifyArtworkLoader(context: Context): ImageLoader =
    ImageLoader
        .Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(OkHttpClient.Builder().followRedirects(false).build()))
        }.diskCache(null)
        .memoryCache(null)
        .build()

internal fun String.spotifyArtworkUrl(): String? {
    val url = toHttpUrlOrNull() ?: return null
    val cdn =
        url.host.endsWith(".scdn.co") ||
            url.host.endsWith(".spotifycdn.com") ||
            url.host.endsWith(".spotifycdn.net")
    return url.toString().takeIf {
        cdn && url.isHttps && url.port == HTTPS_PORT && url.username.isEmpty() && url.password.isEmpty()
    }
}

private const val HTTPS_PORT = 443
