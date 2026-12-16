package com.ensignenterprises.audio.spotify

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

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
