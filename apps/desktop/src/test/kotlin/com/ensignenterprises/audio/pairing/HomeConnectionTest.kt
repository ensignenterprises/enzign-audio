package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.PairingRecord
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
        val store = TestCredentials().apply { locked = true }
        val repository = PairingRepository(store, this, HomeOnlyTunnels, readProfile = { null })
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
            assertEquals(PairingRecord(lan = server.record), store.saved)
        }
    }

    @Test
    fun pastedLinkMustMatchThePinAndRevocationForgetsTheSavedDevice() = runBlocking {
        val store = TestCredentials()
        SyntheticHttpsServer().use { server ->
            val repository = PairingRepository(store, this, HomeOnlyTunnels, readProfile = { null })
            withTimeout(5000) { repository.state.first { it is PairingState.Unpaired } }
            val rejected = runCatching { repository.pair(server.qr(server.credential), "Desktop") }
            assertTrue(rejected.exceptionOrNull() is SSLException)
            assertEquals(0, server.requestCount)
            server.enqueuePairingResponse()
            repository.pair(server.qr(), "Desktop")
            assertEquals(PairingRecord(lan = server.record), store.saved)
            val restored = PairingRepository(store, this, HomeOnlyTunnels, readProfile = { null })
            withTimeout(5000) { restored.state.first { it is PairingState.Connected } }
            server.enqueue(MockResponse().setResponseCode(401))
            val result = runCatching { restored.connection!!.library.listLibraryBooks() }
            assertEquals(401, (result.exceptionOrNull() as HttpException).code())
            withTimeout(5000) { restored.state.first { it is PairingState.Unpaired } }
            assertNull(store.saved)
        }
    }

    @Test
    fun tailcatInviteIsRefusedWithoutSavingAnything() = runBlocking {
        val store = TestCredentials()
        val repository = PairingRepository(store, this, HomeOnlyTunnels, readProfile = { null })
        withTimeout(5000) { repository.state.first { it is PairingState.Unpaired } }
        val refused = runCatching { repository.pair("enzign-audio://pair?addr=tcPAIRING&code=SYNTHETIC", "Desktop") }
        assertTrue(refused.exceptionOrNull() is IllegalArgumentException)
        assertEquals(PairingState.Unpaired(), repository.state.value)
        assertNull(store.saved)
    }
}


private class TestCredentials : CredentialStore {
    var locked = false
    private val records = mutableMapOf<String, PairingRecord>()
    private var index: PairingIndex? = null
    val saved get() = index?.activeId?.let(records::get)

    override fun read(id: String): PairingRecord? {
        check(!locked)
        return records[id]
    }

    override fun write(id: String, record: PairingRecord) { records[id] = record }

    override fun clear(id: String) {
        check(!locked)
        records.remove(id)
    }

    override fun readIndex() = index
    override fun writeIndex(index: PairingIndex) { this.index = index }
}
