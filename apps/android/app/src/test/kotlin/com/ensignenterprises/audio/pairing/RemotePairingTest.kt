package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.FakeTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.PendingApproval
import com.ensignenterprises.audio.connection.RemoteConnection
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

class RemotePairingTest {
    @Volatile private var clock = 1_000L

    @Test
    fun inviteWaitsForApprovalThenUsesTheTunnelWhenHomeIsOutOfReach() =
        runBlocking {
            FakeTunnels().use { tunnels ->
                // The server's home address exists but this phone is away.
                val home = SyntheticHttpsServer().also { it.close() }
                val store = MemoryCredentials()
                val repository = readyRepository(store, tunnels, this)
                val bridge = FakeBridge(pendingRedemption(home)).also { tunnels.server.dispatcher = it }

                // The eager dispatcher starts the approval poller before pair() returns,
                // as a busy thread pool can; it must still see the pending state.
                repository.pair("enzign-audio://pair?addr=tcPAIRING&code=SYNTHETIC", "Friend Phone")
                assertTrue(repository.state.value is PairingState.AwaitingApproval)

                val redemption = tunnels.server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/secret/api/v1/devices/pairings/redeem", redemption.path)
                val body = redemption.body.readUtf8()
                assertTrue(body.contains("\"code\":\"SYNTHETIC\"") && !body.contains("pairingId"))
                assertEquals(listOf("tcPAIRING"), tunnels.closed)
                val saved = requireNotNull(store.record)
                assertEquals(RemoteConnection("tcMAIN", "privkey:synthetic-1"), saved.remote)
                assertEquals(PendingApproval(FINGERPRINT, clock), saved.pending)

                // Pending answers 403 until the owner approves; then the phone connects.
                withTimeout(5_000) { bridge.firstPoll.await() }
                assertTrue(bridge.healthAnswers.isNotEmpty() && bridge.healthAnswers.all { it == 403 })
                bridge.respond(ME, approvedProfile())
                withTimeout(10_000) { repository.state.first { it is PairingState.Connected } }
                assertNull(requireNotNull(store.record).pending)
                assertEquals(200, bridge.healthAnswers.last())
                repeat(bridge.healthAnswers.size) {
                    val health = tunnels.server.takeRequest(5, TimeUnit.SECONDS)!!
                    assertEquals(ME, health.path)
                    assertNull(health.getHeader("Authorization"))
                }
                assertEquals("tcMAIN" to "privkey:synthetic-1", tunnels.opened.last())

                val connection = requireNotNull(repository.connection)
                val albumsPath = "/secret/api/v1/library/albums?limit=50&offset=0"
                bridge.respond(albumsPath, MockResponse().setBody("""{"items":[]}"""))
                connection.library.listLibraryAlbums()
                val albums = tunnels.server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals(albumsPath, albums.path)
                assertNull(albums.getHeader("Authorization"))

                repository.remove(requireNotNull(repository.saved.value.activeId))
                assertTrue("tcMAIN" in tunnels.closed)
            }
        }

    @Test
    fun homeIsPreferredAndAFailedReadRetriesThroughTheTunnel() =
        runBlocking {
            FakeTunnels().use { tunnels ->
                val home = SyntheticHttpsServer()
                var revoked = false
                val record = PairingRecord(lan = home.record, remote = RemoteConnection("tcMAIN", "privkey:k"))
                DeviceConnection(record, tunnels) { revoked = true }.use { connection ->
                    home.enqueue(MockResponse().setBody("""{"status":"ok"}""")) // reachability probe
                    home.enqueue(MockResponse().setBody("""{"items":[]}"""))
                    connection.library.listLibraryAlbums()
                    assertEquals("/api/v1/system/health", home.request().path)
                    val atHome = home.request()
                    assertEquals("/api/v1/library/albums?limit=50&offset=0", atHome.path)
                    assertEquals("Bearer ${home.credential}", atHome.getHeader("Authorization"))
                    assertTrue(tunnels.opened.isEmpty())

                    home.close() // the phone leaves home mid-session
                    tunnels.server.enqueue(MockResponse().setBody("""{"items":[]}"""))
                    connection.library.listLibraryAlbums()
                    val away = tunnels.server.takeRequest(5, TimeUnit.SECONDS)!!
                    assertEquals("/secret/api/v1/library/albums?limit=50&offset=0", away.path)
                    assertNull(away.getHeader("Authorization"))

                    tunnels.server.enqueue(MockResponse().setResponseCode(401))
                    assertThrows(retrofit2.HttpException::class.java) {
                        runBlocking { connection.library.listLibraryAlbums() }
                    }
                    assertTrue(revoked)
                }
                assertEquals(listOf("tcMAIN"), tunnels.closed)
            }
        }

    @Test
    fun aPhoneTheServerNeverAnswersStopsWaitingWhenTheInviteWindowEnds() =
        runBlocking {
            FakeTunnels().use { tunnels ->
                val store = MemoryCredentials()
                val repository = readyRepository(store, tunnels, this)
                val home = SyntheticHttpsServer().also { it.close() }
                // Dismissed or expired: the server drops the key, so the bridge answers 502.
                val bridge = FakeBridge(pendingRedemption(home)).also { tunnels.server.dispatcher = it }
                bridge.respond(ME, MockResponse().setResponseCode(502))
                repository.pair("enzign-audio://pair?addr=tcPAIRING&code=SYNTHETIC", "Friend Phone")
                assertTrue(repository.state.value is PairingState.AwaitingApproval)
                withTimeout(5_000) { bridge.firstPoll.await() }
                assertEquals(listOf(502), bridge.healthAnswers.distinct())

                clock += 24 * 60 * 60 * 1000L
                val state = withTimeout(10_000) { repository.state.first { it is PairingState.Unpaired } }
                assertEquals(PairingState.Unpaired(LostConnection.NOT_APPROVED), state)
                assertNull(store.record)
                assertTrue("tcMAIN" in tunnels.closed)
            }
        }

    @Test
    fun aPendingPairingRestoredAtLaunchKeepsWaitingForApproval() =
        runBlocking {
            FakeTunnels().use { tunnels ->
                val bridge = FakeBridge().also { tunnels.server.dispatcher = it }
                val store = MemoryCredentials()
                val pending = PendingApproval(FINGERPRINT, clock)
                val legacy = PairingRecord(remote = RemoteConnection("tcMAIN", "privkey:k"), pending = pending)
                store.write(LEGACY_PAIRING_ID, legacy)

                // The poller starts as the restored state is published and finds it pending.
                val repository = readyRepository(store, tunnels, this)
                assertTrue(repository.state.value is PairingState.AwaitingApproval)
                withTimeout(5_000) { bridge.firstPoll.await() }
                assertEquals(listOf(403), bridge.healthAnswers.distinct())

                bridge.respond(ME, approvedProfile())
                withTimeout(10_000) { repository.state.first { it is PairingState.Connected } }
                assertNull(requireNotNull(store.record).pending)
            }
        }

    @Test
    fun invalidInvitesAreRejectedBeforeAnyTunnel() =
        runBlocking {
            FakeTunnels().use { tunnels ->
                val store = MemoryCredentials()
                val repository = readyRepository(store, tunnels, this)
                for (link in listOf(
                    "enzign-audio://pair?addr=notTailcat&code=C",
                    "enzign-audio://pair?addr=tc%3A%2F%2Fhost&code=C",
                    "enzign-audio://pair?addr=tcADDR",
                    "https://example.com/pair?addr=tcADDR&code=C",
                )) {
                    suspendFailure<IllegalArgumentException> { repository.pair(link, "Phone") }
                }
                assertTrue(tunnels.opened.isEmpty())
                assertNull(store.record)
                assertFalse(repository.state.value is PairingState.Connected)
            }
        }

    private suspend fun readyRepository(
        store: MemoryCredentials,
        tunnels: FakeTunnels,
        scope: CoroutineScope,
    ) = PairingRepository(store, scope, tunnels, approvalPollMillis = 50, now = { clock }, io = Eager)
        .also { repository -> withTimeout(5_000) { repository.state.first { it != PairingState.Restoring } } }

    private fun pendingRedemption(home: SyntheticHttpsServer) =
        MockResponse().setHeader("Content-Type", "application/json").setBody(
            """
            {"deviceId":"d","profileId":"p","serverAddress":"tcMAIN","status":"pending","fingerprint":"$FINGERPRINT",
             "lan":{"address":"${home.address}","pin":"${home.pin}","credential":"${home.credential}"}}
            """.trimIndent(),
        )

    private companion object {
        const val FINGERPRINT = "ABCD-EFGH-IJKL-MNOP"
        const val ME = "/secret/api/v1/me"

        fun approvedProfile() =
            MockResponse().setBody(
                """{"deviceId":"fixture-device","profile":{"id":"fixture-profile","displayName":"Test Friend",
                "role":"member","createdAt":"2026-01-02T03:04:05Z"}}""",
            )
    }
}

/**
 * Answers like the Go bridge, by path and without ever blocking, so no request
 * waits on the order the test sets up answers. Health is 403 (pending) until changed.
 */
private class FakeBridge(
    redemption: MockResponse = MockResponse().setResponseCode(404),
) : Dispatcher() {
    private val answers =
        ConcurrentHashMap(
            mapOf(
                "/secret/api/v1/devices/pairings/redeem" to redemption,
                "/secret/api/v1/me" to MockResponse().setResponseCode(403),
            ),
        )
    val healthAnswers = CopyOnWriteArrayList<Int>()
    val firstPoll = CompletableDeferred<Unit>()

    fun respond(
        path: String,
        response: MockResponse,
    ) {
        answers[path] = response
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val response = answers[request.path] ?: MockResponse().setResponseCode(404)
        if (request.path == "/secret/api/v1/me") {
            healthAnswers += response.status.split(' ')[1].toInt()
            firstPoll.complete(Unit)
        }
        return response
    }
}

/**
 * Runs each dispatched coroutine at once on the dispatching thread: the
 * worst case of a thread pool, where a launched coroutine runs before its
 * launcher's next line.
 */
private object Eager : CoroutineDispatcher() {
    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) = block.run()
}
