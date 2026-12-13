package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.models.LANConnection
import com.ensignenterprises.audio.connection.PinnedServer
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import java.io.File
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import javax.net.ssl.SSLException

class HomeConnectionTest {
    @Test
    fun pinMatchesGoLanCertificate() {
        val dir = File(System.getProperty("enzign.fixture.lan"))
        val cert = dir.resolve("lan.der").inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        assertTrue(cert.subjectAlternativeNames.any { it == listOf(7, "127.0.0.1") })
        fun verify(pin: String) {
            val client = PinnedServer("https://127.0.0.1:8090", pin).client()
            client.x509TrustManager!!.checkServerTrusted(arrayOf(cert), "ECDSA")
        }
        verify(dir.resolve("lan.pin").readText())
        assertThrows(CertificateException::class.java) { verify("A".repeat(43)) }
    }

    @Test
    fun forgetUnreadableRecordCanRetryAndCannotClearANewPairing() = runBlocking {
        val store = object : CredentialStore {
            var locked = true
            var saved: LANConnection? = null
            override fun read(): LANConnection? = error("Corrupt record")
            override fun write(record: LANConnection) { saved = record }
            override fun clear() {
                check(!locked)
                saved = null
            }
        }
        val repository = PairingRepository(store, this)
        val unavailable = PairingState.Unpaired(LostConnection.STORAGE)
        withTimeout(5000) { repository.state.first { it == unavailable } }
        assertTrue(runCatching { repository.forgetUnreadable() }.isFailure)
        assertEquals(unavailable, repository.state.value)
        store.locked = false
        repository.forgetUnreadable()
        assertEquals(PairingState.Unpaired(), repository.state.value)
        SyntheticHttpsServer().use { server ->
            server.enqueuePairingResponse()
            repository.pair(server.qr(), "Desktop")
            repository.forgetUnreadable()
            assertEquals(server.record, store.saved)
        }
    }

    @Test
    fun pastedLinkMustMatchThePinAndRevocationForgetsTheSavedDevice() = runBlocking {
        val store = object : CredentialStore {
            var saved: LANConnection? = null
            override fun read() = saved
            override fun write(record: LANConnection) { saved = record }
            override fun clear() { saved = null }
        }
        SyntheticHttpsServer().use { server ->
            val repository = PairingRepository(store, this)
            withTimeout(5000) { repository.state.first { it is PairingState.Unpaired } }
            val rejected = runCatching { repository.pair(server.qr(server.credential), "Desktop") }
            assertTrue(rejected.exceptionOrNull() is SSLException)
            assertEquals(0, server.requestCount)
            server.enqueuePairingResponse()
            repository.pair(server.qr(), "Desktop")
            assertEquals(server.record, store.saved)
            val restored = PairingRepository(store, this)
            withTimeout(5000) { restored.state.first { it is PairingState.Connected } }
            server.enqueue(MockResponse().setResponseCode(401))
            val result = runCatching { restored.connection!!.library.listLibraryBooks() }
            assertEquals(401, (result.exceptionOrNull() as HttpException).code())
            withTimeout(5000) { restored.state.first { it is PairingState.Unpaired } }
            assertNull(store.saved)
        }
    }
}
