package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.models.LANConnection
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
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
