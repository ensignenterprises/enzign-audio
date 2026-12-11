package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.models.LANConnection
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import java.io.IOException
import javax.net.ssl.SSLException

class HomePairingTest {
    @Test
    fun redeemSavedPairingBrowseAfterRelaunchAndPairAgainAfterRevocation() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val store = MemoryCredentials()
                val first = readyRepository(store, this)
                server.enqueuePairingResponse()
                first.pair(server.qr(), "Fixture Phone")

                assertRedemption(server)
                assertEquals(server.record, store.record)

                val restored = readyRepository(store, this)
                val connection = requireNotNull(restored.connection)
                server.enqueue(
                    MockResponse().setBody(
                        """
                        {"items":[{"id":"fixture-album","title":"Fixture Album","trackCount":1,"hasCover":false}]}
                        """.trimIndent(),
                    ),
                )
                val album =
                    connection.library
                        .listLibraryAlbums()
                        .items
                        .single()
                assertEquals("Fixture Album", album.title)
                assertEquals("/api/v1/library/albums?limit=50&offset=0", server.request().path)
                server.enqueue(
                    MockResponse().setBody(
                        """
                        {"album":{"id":"fixture-album","title":"Fixture Album","trackCount":1,"hasCover":false},
                         "tracks":[{"id":"fixture-track","title":"Échos de 東京","mediaUrl":"/api/v1/media/fixture-track",
                           "durationMs":2000,"codec":"pcm_s16le","hasCover":false,"chapters":[]}]}
                        """.trimIndent(),
                    ),
                )
                val track =
                    connection.library
                        .getLibraryAlbum(album.id)
                        .tracks
                        .single()
                assertEquals("Échos de 東京", track.title)
                val albumRequest = server.request()
                assertEquals("/api/v1/library/albums/fixture-album", albumRequest.path)
                assertEquals("Bearer ${server.credential}", albumRequest.getHeader("Authorization"))

                server.enqueue(MockResponse().setResponseCode(401))
                assertEquals(401, suspendFailure<HttpException> { connection.library.listLibraryAlbums() }.code())
                withTimeout(5_000) {
                    val state = restored.state.first { it is PairingState.Unpaired }
                    assertEquals(PairingState.Unpaired(LostConnection.REVOKED), state)
                }
                assertNull(store.record)
                server.enqueuePairingResponse()
                restored.pair(server.qr(), "Fixture Phone")
                assertEquals(server.record, store.record)
            }
        }

    @Test
    fun pinAndCertificateIpAreCheckedBeforeTheCodeIsSent() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                SyntheticHttpsServer(subject = "127.0.0.2").use { other ->
                    val store = MemoryCredentials()
                    val repository = readyRepository(store, this)
                    suspendFailure<SSLException> { repository.pair(server.qr(tlsPin = other.pin), "Fixture Phone") }
                    suspendFailure<SSLException> { repository.pair(other.qr(), "Fixture Phone") }
                    assertEquals(0, server.requestCount)
                    assertEquals(0, other.requestCount)
                    assertNull(store.record)
                }
            }
        }

    @Test
    fun rejectsAnAdvertisedOriginChangeAndInvalidHomeQr() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val store = MemoryCredentials()
                val repository = readyRepository(store, this)
                assertThrows(IllegalArgumentException::class.java) {
                    HomePairingCode.parse(server.qr().replace("%3A%2F%2F127.0.0.1", "%3A%2F%2Fexample.invalid"))
                }
                assertThrows(IllegalArgumentException::class.java) {
                    HomePairingCode.parse(server.qr() + "&id=duplicate")
                }

                server.enqueuePairingResponse(issuedAddress = "https://127.0.0.2")
                suspendFailure<IOException> { repository.pair(server.qr(), "Fixture Phone") }
                assertNull(store.record)
            }
        }

    @Test
    fun redemptionCompletesWhenTheCallingScreenCloses() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val store = MemoryCredentials()
                val repository = readyRepository(store, this)
                val actions = PairingActions(repository, this, "Fixture Phone")
                server.enqueuePairingResponse()

                launch(start = CoroutineStart.UNDISPATCHED) {
                    actions.pair(server.qr())
                    awaitCancellation()
                }.cancelAndJoin()

                withTimeout(5_000) { repository.state.first { it is PairingState.Connected } }
                assertEquals(server.record, store.record)
            }
        }

    @Test
    fun failedForgetKeepsTheConnectionUntilTheUserRetries() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val store = MemoryCredentials()
                val repository = readyRepository(store, this)
                val actions = PairingActions(repository, this, "Fixture Phone")
                server.enqueuePairingResponse()
                repository.pair(server.qr(), "Fixture Phone")
                val connection = requireNotNull(repository.connection)

                store.failClear = true
                actions.forget(connection)
                withTimeout(5_000) { actions.progress.first { it.forgetFailed } }
                assertSame(connection, repository.connection)
                assertEquals(server.record, store.record)

                store.failClear = false
                actions.forget(connection)
                withTimeout(5_000) { repository.state.first { it is PairingState.Unpaired } }
                assertNull(store.record)
            }
        }

    private fun assertRedemption(server: SyntheticHttpsServer) {
        val redemption = server.request()
        assertEquals("POST", redemption.method)
        assertEquals("/api/v1/devices/pairings/redeem", redemption.path)
        assertNull(redemption.getHeader("Authorization"))
        val body = redemption.body.readUtf8()
        assertTrue(body.contains("\"pairingId\":\"PAIRINGID\""))
        assertTrue(body.contains("\"deviceName\":\"Fixture Phone\""))
        assertTrue(body.contains("\"code\":\"SYNTHETIC\""))
    }

    private suspend fun readyRepository(
        store: MemoryCredentials,
        scope: CoroutineScope,
    ): PairingRepository =
        PairingRepository(store, scope).also { repository ->
            withTimeout(5_000) { repository.state.first { it != PairingState.Restoring } }
        }

    private class MemoryCredentials : CredentialStore {
        var failClear = false
        var record: LANConnection? = null
            private set

        override fun read() = record

        override fun write(record: LANConnection) {
            this.record = record
        }

        override fun clear() {
            if (failClear) throw IOException("Synthetic storage failure")
            record = null
        }
    }
}

private suspend inline fun <reified T : Exception> suspendFailure(block: () -> Unit): T {
    try {
        block()
    } catch (error: Exception) {
        if (error is T) return error
        throw error
    }
    error("Expected ${T::class.java.simpleName}")
}
