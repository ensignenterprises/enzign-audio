package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.infrastructure.ApiClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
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

    fun mediaUrl(relative: String): HttpUrl {
        require(relative.startsWith('/') && !relative.startsWith("//") && '\\' !in relative)
        val url = requireNotNull(origin.resolve(relative))
        require(sameOrigin(url) && url.fragment == null)
        return url
    }

    fun sameOrigin(url: HttpUrl): Boolean =
        url.isHttps &&
            url.host == origin.host &&
            url.port == origin.port &&
            url.username.isEmpty() &&
            url.password.isEmpty()

    fun client(
        credential: String? = null,
        unauthorized: () -> Unit = {},
    ): OkHttpClient {
        val trust = LeafPinTrustManager(digest)
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return OkHttpClient
            .Builder()
            .sslSocketFactory(ssl.socketFactory, trust)
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(credential != null)
            .addInterceptor { chain ->
                val original = chain.request()
                if (!sameOrigin(original.url)) throw IOException("Request outside the paired server")
                val request =
                    if (credential == null) {
                        original
                    } else {
                        original.newBuilder().header("Authorization", "Bearer $credential").build()
                    }
                chain.proceed(request).also {
                    if (credential != null && it.code == HTTP_UNAUTHORIZED) unauthorized()
                }
            }.build()
    }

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
