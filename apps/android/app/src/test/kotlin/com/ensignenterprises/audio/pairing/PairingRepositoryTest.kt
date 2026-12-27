package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.models.Profile
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.FakeTunnels
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.PendingApproval
import com.ensignenterprises.audio.connection.RemoteConnection
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.HttpException
import retrofit2.Response
import java.time.OffsetDateTime
import java.util.Base64

class PairingRepositoryTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun pairsTwoProfilesOnOneServerAndRevocationKeepsTheOtherRecord() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val store = MemoryCredentials()
                val stopped = mutableListOf<DeviceConnection>()
                val repository = readyRepository(store, stop = { stopped.add(it) })
                server.enqueuePairingResponse()
                repository.pair(server.qr(), "Test desktop")
                val first = requireNotNull(repository.connection)
                val firstId = requireNotNull(repository.saved.value.activeId)

                server.enqueue(MockResponse().setResponseCode(400))
                suspendFailure<HttpException> { repository.pair(server.qr(), "Test desktop") }
                assertSame(first, repository.connection)
                assertEquals(emptyList<DeviceConnection>(), stopped)

                val secondCredential = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 21 })
                server.enqueuePairingResponse(issuedCredential = secondCredential)
                repository.pair(server.qr(), "Test desktop")
                val second = requireNotNull(repository.connection)
                val secondId = requireNotNull(repository.saved.value.activeId)
                assertEquals(listOf(first), stopped)
                assertNotEquals(first.libraryKey, second.libraryKey)
                assertFalse(repository.saved.value.spansServers)

                repository.switchTo(firstId)
                assertEquals(listOf(first, second), stopped)
                assertEquals(first.libraryKey, repository.connection?.libraryKey)
                assertEquals(
                    server.credential,
                    repository.connection
                        ?.record
                        ?.lan
                        ?.credential,
                )

                server.enqueue(MockResponse().setResponseCode(401))
                suspendFailure<HttpException> { requireNotNull(repository.connection).library.listLibraryAlbums() }
                await(repository) { it == PairingState.Unpaired(LostConnection.REVOKED) }
                assertEquals(
                    listOf(secondId),
                    repository.saved.value.records
                        .map(SavedPairing::id),
                )
                assertNull(repository.saved.value.activeId)
                assertNull(store.read(firstId))

                repository.switchTo(secondId)
                assertEquals(second.libraryKey, repository.connection?.libraryKey)
                repository.remove(secondId)
                assertEquals(PairingIndex(), repository.saved.value)
                assertNull(store.read(secondId))
            }
        }

    @Test
    fun migrationKeepsCredentialsAndTheExistingProgressScope() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val record = PairingRecord(lan = server.record)
                val store = MemoryCredentials().also { it.write(LEGACY_PAIRING_ID, record) }
                val legacyKey = DeviceConnection(record, NoTunnels) {}.use { it.libraryKey }

                val migrated = readyRepository(store)
                val id = requireNotNull(migrated.saved.value.activeId)
                assertEquals(record, store.read(id))
                assertEquals(legacyKey, migrated.connection?.libraryKey)
                assertNull(store.read(LEGACY_PAIRING_ID))

                val restored = readyRepository(store)
                assertEquals(id, restored.saved.value.activeId)
                assertEquals(legacyKey, restored.connection?.libraryKey)
            }
        }

    @Test
    fun refusesNinthPairingBeforeRedeeming() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val store = MemoryCredentials()
                val repository = readyRepository(store)
                repeat(MAX_SAVED_PAIRINGS) {
                    server.enqueuePairingResponse()
                    repository.pair(server.qr(), "Test phone")
                }
                val active = repository.connection
                suspendFailure<PairingLimitReached> { repository.pair(server.qr(), "Test phone") }
                assertEquals(MAX_SAVED_PAIRINGS, server.requestCount)
                assertSame(active, repository.connection)
            }
        }

    @Test
    fun approvalWhileClosedSurvivesAnOldLocalTimestampOnRestore() = checkLateApproval(active = true)

    @Test
    fun switchingToAnOldPendingProfileStillRequiresUnlockAndApproval() = checkLateApproval(active = false)

    private fun checkLateApproval(active: Boolean) =
        runBlocking {
            FakeTunnels().use { tunnels ->
                val store = MemoryCredentials()
                val record =
                    PairingRecord(
                        remote = RemoteConnection("tcMAIN", "privkey:fixture"),
                        pending = PendingApproval("ABCD-EFGH-IJKL-MNOP", 0L),
                    )
                val entry = record.savedPairing()
                store.write(entry.id, record)
                store.writeIndex(PairingIndex(listOf(entry), entry.id.takeIf { active }))
                var polls = 0
                val repository =
                    PairingRepository(
                        store,
                        this,
                        tunnels,
                        now = { 3 * 24 * 60 * 60 * 1000L },
                        readProfile = {
                            polls++
                            val createdAt = OffsetDateTime.parse("2026-01-01T00:00:00Z")
                            Profile("test", "Test Admin", ProfileRole.admin, createdAt)
                        },
                    )
                if (!active) {
                    await(repository) { it is PairingState.Unpaired }
                    repository.switchTo(entry.id) { false }
                    assertEquals(0, polls)
                    assertEquals(record, store.read(entry.id))
                    assertNull(repository.connection)
                    repository.switchTo(entry.id) { true }
                }
                await(repository) {
                    it is PairingState.Connected || it == PairingState.Unpaired(LostConnection.NOT_APPROVED)
                }
                assertEquals(1, polls)
                assertEquals(record.copy(pending = null), store.read(entry.id))
                assertEquals(true, repository.connection?.record?.approved)
                val activeProfile = repository.saved.value.active
                assertEquals(ProfileRole.admin, activeProfile?.role)
                repository.remove(entry.id)
            }
        }

    @Test
    fun aLateApprovalSurvivesAnUnreachableServerOnRestore() = checkLateApprovalAfterFailures(active = true)

    @Test
    fun aLateApprovalSurvivesAnUnreachableServerWhenSwitching() = checkLateApprovalAfterFailures(active = false)

    /** Offline first, then a failing server, then the approval that was there all along. */
    private fun checkLateApprovalAfterFailures(active: Boolean) =
        runBlocking {
            FakeTunnels().use { tunnels ->
                val store = MemoryCredentials()
                val pending =
                    PairingRecord(
                        remote = RemoteConnection("tcMAIN", "privkey:fixture"),
                        pending = PendingApproval("ABCD-EFGH-IJKL-MNOP", 0L),
                    )
                val entry = pending.savedPairing()
                store.write(entry.id, pending)
                store.writeIndex(PairingIndex(listOf(entry), entry.id.takeIf { active }))
                var polls = 0
                val repository =
                    PairingRepository(
                        store,
                        this,
                        tunnels,
                        approvalPollMillis = 10,
                        now = { 3 * 24 * 60 * 60 * 1000L },
                        readProfile = {
                            assertEquals(pending, store.read(entry.id))
                            val joined = OffsetDateTime.parse("2026-01-01T00:00:00Z")
                            when (++polls) {
                                1, 2 -> throw java.io.IOException("offline")
                                3 -> throw httpError(503)
                                else -> Profile("test", "Test", ProfileRole.member, joined)
                            }
                        },
                    )
                if (!active) {
                    await(repository) { it is PairingState.Unpaired }
                    repository.switchTo(entry.id) { true }
                    assertNull(repository.connection)
                }
                await(repository) { it is PairingState.Connected }
                assertEquals(4, polls)
                assertEquals(pending.copy(pending = null), store.read(entry.id))
                repository.remove(entry.id)
            }
        }

    @Test
    fun aRefusalEndsAnOldRequestAtOnce() =
        runBlocking {
            FakeTunnels().use { tunnels ->
                val store = MemoryCredentials()
                val pending =
                    PairingRecord(
                        remote = RemoteConnection("tcMAIN", "privkey:fixture"),
                        pending = PendingApproval("ABCD-EFGH-IJKL-MNOP", 0L),
                    )
                val entry = pending.savedPairing()
                store.write(entry.id, pending)
                store.writeIndex(PairingIndex(listOf(entry), entry.id))
                var polls = 0
                val repository =
                    PairingRepository(store, this, tunnels, now = { 3 * 24 * 60 * 60 * 1000L }, readProfile = {
                        polls++
                        throw httpError(403)
                    })
                await(repository) { it == PairingState.Unpaired(LostConnection.NOT_APPROVED) }
                assertEquals(1, polls)
                assertNull(store.read(entry.id))
            }
        }

    private fun httpError(code: Int) = HttpException(Response.error<Profile>(code, "{}".toResponseBody()))

    @Test
    fun onlyTheActivePendingRecordCanPollOrExpire() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                FakeTunnels().use { tunnels ->
                    val store = MemoryCredentials()
                    val pending =
                        PairingRecord(
                            remote = RemoteConnection("tcMAIN", "privkey:fixture"),
                            pending = PendingApproval("ABCD-EFGH-IJKL-MNOP", 0L),
                        )
                    val entry = pending.savedPairing()
                    val home = PairingRecord(lan = server.record)
                    val other = home.savedPairing()
                    store.write(entry.id, pending)
                    store.write(other.id, home)
                    store.writeIndex(PairingIndex(listOf(entry, other), other.id))
                    var clock = 1L
                    var polls = 0
                    val polled = kotlinx.coroutines.CompletableDeferred<Unit>()
                    val repository =
                        PairingRepository(
                            store,
                            this,
                            tunnels,
                            approvalPollMillis = 5_000,
                            now = { clock },
                            readProfile = {
                                if (it.record.pending != null) {
                                    polls++
                                    polled.complete(Unit)
                                }
                                null
                            },
                        )
                    await(repository) { it is PairingState.Connected }
                    assertEquals(0, polls)
                    repository.switchTo(entry.id)
                    withTimeout(5_000) { polled.await() }
                    repository.switchTo(other.id)
                    clock += 24 * 60 * 60 * 1000L
                    assertEquals(pending, store.read(entry.id))
                    repository.switchTo(entry.id)
                    assertEquals(2, polls)
                    assertNull(store.read(entry.id))
                    assertEquals(other.id, repository.saved.value.activeId)
                }
            }
        }

    @Test
    fun promotedMemberCannotSwitchThroughStaleCacheWithoutScreenLock() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val store = MemoryCredentials()
                val record = PairingRecord(lan = server.record)
                val entry = record.savedPairing().copy(role = ProfileRole.member)
                store.write(entry.id, record)
                store.writeIndex(PairingIndex(listOf(entry)))
                val repository =
                    PairingRepository(store, this, NoTunnels, readProfile = {
                        val createdAt = OffsetDateTime.parse("2026-01-01T00:00:00Z")
                        Profile("fixture-profile", "Test Admin", ProfileRole.admin, createdAt)
                    })
                await(repository) { it is PairingState.Unpaired }
                var prompts = 0
                repository.switchTo(entry.id) {
                    prompts++
                    false
                }
                assertNull(repository.connection)
                assertEquals(1, prompts)
                repository.switchTo(entry.id) {
                    prompts++
                    true
                }
                assertEquals(entry.id, repository.saved.value.activeId)
                assertEquals(
                    ProfileRole.admin,
                    repository.saved.value.active
                        ?.role,
                )
                assertEquals(2, prompts)
            }
        }

    @Test
    fun unreachableMemberAsksForScreenLockInsteadOfFailing() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                val store = MemoryCredentials()
                val record = PairingRecord(lan = server.record)
                val entry = record.savedPairing().copy(role = ProfileRole.member)
                store.write(entry.id, record)
                store.writeIndex(PairingIndex(listOf(entry)))
                val repository =
                    PairingRepository(store, this, NoTunnels, readProfile = { throw java.io.IOException("offline") })
                await(repository) { it is PairingState.Unpaired }
                var prompts = 0
                repository.switchTo(entry.id) {
                    prompts++
                    true
                }
                assertEquals(1, prompts)
                assertEquals(entry.id, repository.saved.value.activeId)
            }
        }

    @Test
    fun removingAProfileDeletesOnlyItsSavedCovers() =
        runBlocking {
            SyntheticHttpsServer().use { server ->
                temporary.newFolder("left-behind", "covers")
                val repository =
                    PairingRepository(
                        MemoryCredentials(),
                        this,
                        NoTunnels,
                        readProfile = { null },
                        cacheFolder = temporary.root,
                    )
                await(repository) { it is PairingState.Unpaired }
                val ids =
                    List(2) {
                        server.enqueuePairingResponse()
                        repository.pair(server.qr(), "Test phone")
                        server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setBody("cover"))
                        requireNotNull(repository.connection).library.getLibraryCover("album", "synthetic").close()
                        requireNotNull(repository.saved.value.activeId)
                    }
                assertEquals(ids.toSet(), temporary.root.list()?.toSet())
                repository.remove(ids.last())
                assertEquals(listOf(ids.first()), temporary.root.list()?.toList())
            }
        }

    private suspend fun CoroutineScope.readyRepository(
        store: MemoryCredentials,
        stop: suspend (DeviceConnection) -> Unit = {},
    ): PairingRepository =
        PairingRepository(store, this, NoTunnels, stopPlayback = stop, readProfile = { null }).also {
            await(it) { state -> state != PairingState.Restoring }
        }

    private suspend fun await(
        repository: PairingRepository,
        ready: (PairingState) -> Boolean,
    ) = withTimeout(5_000) { repository.state.first(ready) }
}
