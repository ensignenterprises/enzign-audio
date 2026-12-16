package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.models.LANConnection
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.io.Closeable
import java.net.InetAddress
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

internal class SyntheticHttpsServer(
    subject: String = "127.0.0.1",
) : Closeable {
    private val leaf = HeldCertificate.Builder().addSubjectAlternativeName(subject).build()
    private val server =
        MockWebServer().apply {
            val keys = HandshakeCertificates.Builder().heldCertificate(leaf).build()
            useHttps(keys.sslSocketFactory(), false)
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
    val address = "https://127.0.0.1:${server.port}"
    val pin = base64(MessageDigest.getInstance("SHA-256").digest(leaf.certificate.publicKey.encoded))
    val credential = base64(ByteArray(32) { 7 })
    val record get() = LANConnection(address = address, pin = pin, credential = credential)
    val requestCount get() = server.requestCount

    fun qr(tlsPin: String = pin): String {
        val encoded = URLEncoder.encode(address, Charsets.UTF_8.name())
        return "enzign-audio://pair?addr=$encoded&code=SYNTHETIC&pin=$tlsPin&id=PAIRINGID&future=ignored"
    }

    fun dispatch(dispatcher: Dispatcher) {
        server.dispatcher = dispatcher
    }

    fun enqueue(response: MockResponse) = server.enqueue(response)

    fun enqueuePairingResponse(
        issuedAddress: String = address,
        issuedCredential: String = credential,
    ) {
        enqueue(
            MockResponse().setHeader("Content-Type", "application/json").setBody(
                """
                {"deviceId":"fixture-device","profileId":"fixture-profile","serverAddress":"$address",
                  "lan":{"address":"$issuedAddress","pin":"$pin","credential":"$issuedCredential"}}
                """.trimIndent(),
            ),
        )
    }

    fun request(): RecordedRequest = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))

    override fun close() = server.close()
}

private fun base64(value: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(value)
