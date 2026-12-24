package com.ensignenterprises.audio.updates

import com.ensignenterprises.audio.api.apis.SystemApi
import com.ensignenterprises.audio.api.models.Health
import com.ensignenterprises.audio.api.models.InstallServerUpdateRequest
import com.ensignenterprises.audio.api.models.ServerUpdate
import com.ensignenterprises.audio.api.models.ServerUpdate.State
import com.ensignenterprises.audio.api.models.ServerUpdateResult
import com.ensignenterprises.audio.api.models.SystemInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.time.OffsetDateTime
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val NEW = "0.2.0-dev.2"

private fun update(
    state: State,
    step: String? = null,
    outcome: String? = null,
    problem: String? = null,
) = ServerUpdate(
    state,
    "0.2.0-dev.1",
    version = NEW.takeIf { state == State.available || state == State.installing },
    step = step,
    problem = problem,
    last = outcome?.let { ServerUpdateResult(NEW, it, OffsetDateTime.MIN) },
)

/** Offers [NEW]. Once asked to install it, plays [script], and then repeats its last answer. */
private class ScriptedServer(
    vararg script: () -> ServerUpdate,
) : SystemApi {
    private val script = ArrayDeque(script.toList())
    val installs = mutableListOf<String>()

    override suspend fun getServerUpdate(): ServerUpdate =
        when {
            installs.isEmpty() -> update(State.available)
            script.size > 1 -> script.removeFirst()()
            else -> script.first()()
        }

    override suspend fun installServerUpdate(installServerUpdateRequest: InstallServerUpdateRequest): ServerUpdate {
        installs += installServerUpdateRequest.version
        return update(State.installing, "downloading")
    }

    override suspend fun checkServerUpdate() = getServerUpdate()

    override suspend fun getHealth(): Health = error("not asked")

    override suspend fun getSystemInfo(): SystemInfo = error("not asked")
}

private class FakeApp : AppUpdates {
    override val version = "1"
    override val state = MutableStateFlow(AppUpdate.AVAILABLE)
    var starts = 0

    override fun check() = Unit

    override fun start() {
        starts++
    }
}

class ServerUpdatesTest {
    private fun follow(
        api: SystemApi,
        test: suspend CoroutineScope.(ServerUpdates) -> Unit,
    ) = runBlocking {
        withTimeout(10.seconds) {
            val updates = ServerUpdates(api, busyWait = 1.milliseconds)
            launch { updates.follow() }
            updates.snapshot.first { it.update != null || !it.supported }
            test(updates)
            coroutineContext.cancelChildren()
        }
    }

    @Test
    fun followsAnInstallThroughTheRestart() {
        val api =
            ScriptedServer(
                { update(State.installing, "backing-up") },
                { throw IOException("restarting") },
                { throw IOException("restarting") },
                { update(State.current, outcome = "installed") },
            )
        follow(api) { updates ->
            assertEquals(NEW, updates.snapshot.value.offer)
            assertTrue(updates.install())
            assertEquals(listOf(NEW), api.installs)
            assertNull(updates.snapshot.value.setback())
        }
    }

    @Test
    fun updatesTheAppOnlyOnceTheServerRunsTheNewVersion() {
        for ((outcome, starts) in listOf("installed" to 1, "rolled-back" to 0)) {
            val app = FakeApp()
            val api =
                ScriptedServer(
                    { update(State.installing) },
                    { update(State.current, outcome = outcome) },
                )
            follow(api) { server ->
                Updates(server, app, this).start()
                server.snapshot.first { it.update?.last != null }
                // The install returns in this scope after the snapshot it waited for.
                withTimeout(1.seconds) { while (app.starts < starts) kotlinx.coroutines.yield() }
            }
            assertEquals(outcome, starts, app.starts)
        }
    }

    @Test
    fun updatesTheAppAloneWhenTheServerIsCurrent() =
        runBlocking {
            val app = FakeApp()
            Updates(null, app, this).start()
            kotlinx.coroutines.yield()
            assertEquals(1, app.starts)
        }

    @Test
    fun knowsAServerWithoutUpdates() {
        val old =
            object : SystemApi by ScriptedServer({ update(State.off) }) {
                override suspend fun getServerUpdate(): ServerUpdate =
                    throw HttpException(Response.error<ServerUpdate>(404, "".toResponseBody()))
            }
        follow(old) {
            assertFalse(it.snapshot.value.supported)
            assertEquals("This server can’t update itself yet.", it.snapshot.value.headline())
        }
    }

    @Test
    fun doesNotPushAVersionThatFailed() {
        val snapshot = UpdateSnapshot(update(State.available, outcome = "rolled-back"))
        assertTrue(snapshot.offerFailed)
        assertTrue(snapshot.setback()!!.contains("went back"))
        assertFalse(UpdateSnapshot(update(State.available)).offerFailed)
    }

    @Test
    fun saysWhatTheServerIsDoing() {
        val installing = UpdateSnapshot(update(State.installing, "testing"))
        assertEquals("Trying the new version…", installing.headline())
        assertEquals("Updating the server…", UpdateSnapshot(update(State.installing, "something new")).headline())
        assertTrue(installing.copy(answering = false).headline().contains("restarting"))
        assertEquals("Your server isn’t answering.", UpdateSnapshot(answering = false).headline())
        val refused = UpdateSnapshot(update(State.unknown, problem = "not-verified"))
        assertTrue(refused.headline().contains("refused"))
    }
}
