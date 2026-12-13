package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.infrastructure.ApiClient
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * The paired server as one stable origin, whichever route reaches it. Library
 * calls and media URLs use this origin; the connection's client rewrites each
 * request to the home server or the tunnel (ADR 0014). The name is reserved
 * (RFC 6761), so a request that escapes the client can't resolve.
 */
internal object PairedOrigin {
    val origin: HttpUrl = "https://paired-server.invalid".toHttpUrl()

    fun api(client: Call.Factory): ApiClient =
        ApiClient(
            baseUrl = origin.resolve(ApiClient.defaultBasePath).toString(),
            callFactory = client,
        )

    fun mediaUrl(relative: String): HttpUrl {
        require(relative.startsWith('/') && !relative.startsWith("//") && '\\' !in relative)
        val url = requireNotNull(origin.resolve(relative))
        require(sameOrigin(url) && url.fragment == null)
        return url
    }

    fun sameOrigin(url: HttpUrl): Boolean =
        url.scheme == origin.scheme &&
            url.host == origin.host &&
            url.port == origin.port &&
            url.username.isEmpty() &&
            url.password.isEmpty()
}
