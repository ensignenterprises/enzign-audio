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
import kotlinx.coroutines.yield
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
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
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
        for ((outcome, due) in listOf("installed" to true, "rolled-back" to false)) {
            val app = FakeApp()
            val api = ScriptedServer({ update(State.installing) }, { update(State.current, outcome = outcome) })
            follow(api) { server ->
                val updates = Updates(server, app, this)
                updates.start()
                server.snapshot.first { it.update?.last != null }
                if (due) server.appDue.first { it } else repeat(100) { yield() }
                assertEquals(outcome, due, server.appDue.value)
            }
            assertEquals(outcome, 0, app.starts)
        }
    }

    @Test
    fun aVersionThatFailedDoesNotHoldUpTheApp() {
        val app = FakeApp()
        val api = ScriptedServer({ update(State.available, outcome = "rolled-back") })
        follow(api) { server ->
            val updates = Updates(server, app, this)
            assertTrue(server.snapshot.value.offered)
            server.install()
            server.snapshot.first { it.offerFailed }
            assertFalse(server.snapshot.value.offered)
            updates.start()
            assertEquals(1, app.starts)
            assertEquals(1, api.installs.size)
            updates.retryServer()
            while (api.installs.size < 2) yield()
        }
    }

    @Test
    fun updatesTheAppAloneWhenTheServerIsCurrent() =
        runBlocking {
            val app = FakeApp()
            Updates(null, app, this).start()
            assertEquals(1, app.starts)
        }

    @Test
    fun asksOftenOnlyWhileAnUpdateRuns() {
        val quick = 2.seconds
        val away = UpdateSnapshot(answering = false)
        assertEquals(1.minutes, updateWait(away, unclear = 1, quick))
        assertEquals(4.minutes, updateWait(away, unclear = 3, quick))
        assertEquals(1.hours, updateWait(away, unclear = 50, quick))
        val installing = UpdateSnapshot(update(State.installing))
        assertEquals(quick, updateWait(installing, unclear = 0, quick))
        assertEquals(quick, updateWait(installing.copy(answering = false), unclear = 300, quick))
        assertEquals(1.hours, updateWait(installing.copy(answering = false), unclear = 301, quick))
        // A check that was running when the server went away is no reason to hurry.
        assertEquals(1.minutes, updateWait(UpdateSnapshot(update(State.checking), answering = false), 1, quick))
        assertEquals(1.minutes, updateWait(UpdateSnapshot(update(State.off)), unclear = 1, quick))
        assertEquals(1.hours, updateWait(UpdateSnapshot(update(State.current)), unclear = 0, quick))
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
