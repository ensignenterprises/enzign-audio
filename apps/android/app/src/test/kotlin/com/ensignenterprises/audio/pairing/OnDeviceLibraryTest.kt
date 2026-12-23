package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.models.LANConnection
import com.ensignenterprises.audio.api.models.Profile
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.LocalEngine
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import java.io.IOException
import java.time.OffsetDateTime
import java.util.Base64

class OnDeviceLibraryTest {
    @Test
    fun opensWithoutAServerAndAgainAfterARestart() =
        withEngine { engine ->
            val store = MemoryCredentials()
            val first = repository(store, engine)
            assertEquals(PairingState.Unpaired(), first.state.value)
            first.openOnDevice()
            val connection = requireNotNull(first.connection)
            assertTrue(connection.onDevice)
            val entry =
                first.saved.value.records
                    .single()
            // The credential changes at every start, so nothing secret is saved.
            assertNull(store.read(entry.id))

            val restarted = repository(store, engine)
            assertEquals(entry.id, restarted.saved.value.activeId)
            assertEquals(connection.libraryKey, restarted.connection?.libraryKey)
            restarted.openOnDevice()
            assertEquals(1, restarted.saved.value.records.size)
        }

    @Test
    fun switchesToAServerAndBackWithoutAScreenLock() =
        withEngine { engine ->
            SyntheticHttpsServer().use { server ->
                val repository = repository(MemoryCredentials(), engine)
                repository.openOnDevice()
                server.enqueuePairingResponse()
                repository.pair(server.qr(), "Test phone")
                assertEquals(false, repository.connection?.onDevice)
                assertTrue("the engine stops when another library opens", !engine.running)

                val local =
                    repository.saved.value.records
                        .single(SavedPairing::onDevice)
                repository.switchTo(local.id) { error("The phone's own library asked for a screen lock") }
                assertEquals(true, repository.connection?.onDevice)
                assertTrue(engine.running)
            }
        }

    @Test
    fun aFailedStartKeepsTheLibraryAndCanBeRetried() =
        withEngine { engine ->
            val store = MemoryCredentials()
            repository(store, engine).openOnDevice()
            engine.close()
            engine.broken = true
            val restarted = repository(store, engine)
            assertEquals(PairingState.Unpaired(LostConnection.ON_DEVICE), restarted.state.value)
            assertEquals(1, restarted.saved.value.records.size)
            assertEquals(0, engine.deletions)
            engine.broken = false
            restarted.openOnDevice()
            assertEquals(true, restarted.connection?.onDevice)
        }

    @Test
    fun aFailedFirstStartLeavesNothingBehind() =
        withEngine { engine ->
            engine.broken = true
            val repository = repository(MemoryCredentials(), engine)
            assertThrows(IOException::class.java) { runBlocking { repository.openOnDevice() } }
            assertEquals(PairingIndex(), repository.saved.value)
            assertEquals(PairingState.Unpaired(), repository.state.value)
            assertEquals(0, engine.deletions)
        }

    @Test
    fun removingItDeletesItsFiles() =
        withEngine { engine ->
            val repository = repository(MemoryCredentials(), engine)
            repository.openOnDevice()
            repository.remove(requireNotNull(repository.saved.value.activeId))
            assertEquals(PairingState.Unpaired(), repository.state.value)
            assertEquals(1, engine.deletions)
        }

    @Test
    fun aNewLibraryStartsWithoutTheDeletedOnesQueueAndRecents() =
        withEngine { engine ->
            val repository = repository(MemoryCredentials(), engine)
            repository.openOnDevice()
            val old = repository.connection?.libraryKey
            repository.remove(requireNotNull(repository.saved.value.activeId))
            repository.openOnDevice()
            assertNotEquals(old, repository.connection?.libraryKey)
        }

    @Test
    fun aFailedDeletionKeepsItListedAndOpen() =
        withEngine { engine ->
            val repository = repository(MemoryCredentials(), engine)
            repository.openOnDevice()
            engine.stuck = true
            val id = requireNotNull(repository.saved.value.activeId)
            assertThrows(IOException::class.java) { runBlocking { repository.remove(id) } }
            assertEquals(id, repository.saved.value.activeId)
            assertEquals(true, repository.connection?.onDevice)
            assertTrue(engine.running)
        }

    @Test
    fun removingItNeedsNoCredentialStore() =
        withEngine { engine ->
            val store = MemoryCredentials()
            val repository = repository(store, engine)
            repository.openOnDevice()
            store.failClear = true
            repository.remove(requireNotNull(repository.saved.value.activeId))
            assertEquals(PairingState.Unpaired(), repository.state.value)
            assertEquals(PairingIndex(), repository.saved.value)
        }

    @Test
    fun aRefusedRequestNeverRemovesIt() =
        withEngine { engine ->
            val repository = repository(MemoryCredentials(), engine)
            repository.openOnDevice()
            engine.server.enqueue(MockResponse().setResponseCode(401))
            val connection = requireNotNull(repository.connection)
            assertThrows(HttpException::class.java) { runBlocking { connection.library.listLibraryAlbums() } }
            repository.refreshActiveProfile()
            assertEquals(1, repository.saved.value.records.size)
            assertNull(
                repository.saved.value.active
                    ?.role,
            )
            assertEquals(0, engine.deletions)
        }

    private fun withEngine(test: suspend CoroutineScope.(FakeEngine) -> Unit) =
        runBlocking { SyntheticHttpsServer().use { test(FakeEngine(it)) } }

    private suspend fun CoroutineScope.repository(
        store: MemoryCredentials,
        engine: LocalEngine,
    ) = PairingRepository(store, this, NoTunnels, readProfile = { owner }, engine = engine).also { repository ->
        withTimeout(5_000) { repository.state.first { it != PairingState.Restoring } }
    }

    private val owner = Profile("owner", "Owner", ProfileRole.admin, OffsetDateTime.MIN)
}

/** Hands out a new credential at every start, as the Go engine does. */
private class FakeEngine(
    val server: SyntheticHttpsServer,
) : LocalEngine {
    var running = false
    var broken = false
    var stuck = false
    var deletions = 0
    private var starts = 0

    override fun open(): LANConnection {
        if (broken) throw IOException("Synthetic failure")
        if (!running) starts++
        running = true
        val credential = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { starts.toByte() })
        return server.record.copy(credential = credential)
    }

    override fun close() {
        running = false
    }

    override fun deleteLibrary() {
        close()
        if (stuck) throw IOException("Synthetic failure")
        deletions++
    }

    override fun sweep() = Unit
}
