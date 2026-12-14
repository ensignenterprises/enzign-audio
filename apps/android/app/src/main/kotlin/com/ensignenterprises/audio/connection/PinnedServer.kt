package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.infrastructure.ApiClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

internal class PinnedServer(
    address: String,
    val pin: String,
) {
    val origin: HttpUrl = address.toHttpUrl()
    private val digest = decodeConnectionSecret(pin)

    init {
        val uri = URI.create(address)
        require(uri.scheme == "https" && uri.rawAuthority != null && uri.rawUserInfo == null)
        require(uri.rawPath.isEmpty() || uri.rawPath == "/")
        require(uri.rawQuery == null && uri.rawFragment == null)
        val host = origin.host
        require(':' in host || isIpv4(host))
    }

    fun api(client: OkHttpClient): ApiClient =
        ApiClient(
            baseUrl = origin.resolve(ApiClient.defaultBasePath).toString(),
            callFactory = client,
        )

    fun sameOrigin(url: HttpUrl): Boolean =
        url.isHttps &&
            url.host == origin.host &&
            url.port == origin.port &&
            url.username.isEmpty() &&
            url.password.isEmpty()

    /** Applies this server's TLS pin to [builder] and bypasses any proxy. */
    fun pinned(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val trust = LeafPinTrustManager(digest)
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return builder.sslSocketFactory(ssl.socketFactory, trust).proxy(Proxy.NO_PROXY)
    }

    /** A client for pairing: pinned, same-origin only, and without credentials. */
    fun client(): OkHttpClient =
        pinned(OkHttpClient.Builder())
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                if (!sameOrigin(chain.request().url)) throw IOException("Request outside the paired server")
                chain.proceed(chain.request())
            }.build()

    private class LeafPinTrustManager(
        private val pin: ByteArray,
    ) : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        override fun checkClientTrusted(
            chain: Array<out X509Certificate>,
            authType: String,
        ): Unit = throw CertificateException("Client certificates are unsupported")

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>,
            authType: String,
        ) {
            val leaf = chain.firstOrNull() ?: throw CertificateException("Missing server certificate")
            leaf.checkValidity()
            val actual = MessageDigest.getInstance("SHA-256").digest(leaf.publicKey.encoded)
            if (!MessageDigest.isEqual(pin, actual)) throw CertificateException("Server TLS pin mismatch")
            // OkHttp still verifies the certificate's IP subject alternative name.
        }
    }
}

internal fun decodeConnectionSecret(value: String): ByteArray {
    val bytes = Base64.getUrlDecoder().decode(value)
    require(bytes.size == CONNECTION_SECRET_BYTES)
    require(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) == value)
    return bytes
}

private fun isIpv4(host: String): Boolean {
    val segments = host.split('.')
    return segments.size == Int.SIZE_BYTES &&
        segments.all { segment ->
            segment.toIntOrNull()?.let { it in 0..UByte.MAX_VALUE.toInt() && it.toString() == segment } == true
        }
}

private const val CONNECTION_SECRET_BYTES = 32
