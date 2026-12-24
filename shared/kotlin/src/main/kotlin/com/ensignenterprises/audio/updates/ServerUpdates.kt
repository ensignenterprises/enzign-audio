package com.ensignenterprises.audio.updates

import com.ensignenterprises.audio.api.apis.SystemApi
import com.ensignenterprises.audio.api.models.InstallServerUpdateRequest
import com.ensignenterprises.audio.api.models.ServerUpdate
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException
import java.io.IOException
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What this app last heard about the server's version. */
internal data class UpdateSnapshot(
    val update: ServerUpdate? = null,
    /** False for a server from before updates, or a profile that may not see them. */
    val supported: Boolean = true,
    /** False while the server is away, as during its restart. */
    val answering: Boolean = true,
) {
    val busy get() = update?.state in setOf(ServerUpdate.State.checking, ServerUpdate.State.installing)
    val installing get() = update?.state == ServerUpdate.State.installing

    /** The version that can be installed now. */
    val offer get() = update?.version?.takeIf { update.state == ServerUpdate.State.available }

    /** Whether the offered version was tried and didn't work. */
    val offerFailed: Boolean
        get() {
            val last = update?.last
            return offer != null && last?.version == offer && last?.outcome == "rolled-back"
        }
}

/** Whether to suggest the version on offer. */
internal val UpdateSnapshot.offered get() = offer != null && !offerFailed

/**
 * Asks an admin's server about new versions, and to install them. Belongs to
 * the connection, so that turning the phone doesn't lose an update that runs.
 */
internal class ServerUpdates(
    private val system: SystemApi,
    private val busyWait: Duration = 2.seconds,
) {
    private val mutableSnapshot = MutableStateFlow(UpdateSnapshot())
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** One request at a time, so an older answer can't replace a newer one. */
    private val asking = Mutex()
    val snapshot = mutableSnapshot.asStateFlow()

    private val mutableAppDue = MutableStateFlow(false)

    /** Set once the server runs a new version that this app was to follow. */
    val appDue = mutableAppDue.asStateFlow()

    /** Keeps [snapshot] current until it is cancelled. */
    suspend fun follow() {
        var unclear = 0
        while (true) {
            ask { getServerUpdate() }
            val now = snapshot.value
            // The updater is also off for a moment while it replaces itself.
            val clear = now.answering && now.update?.state != ServerUpdate.State.off
            unclear = if (clear) 0 else unclear + 1
            withTimeoutOrNull(updateWait(now, unclear, busyWait)) { wake.receive() }
        }
    }

    /** Installs the version on offer, and then sets [appDue] if that worked. */
    suspend fun installThenApp() {
        if (install()) mutableAppDue.value = true
    }

    fun appStarted() {
        mutableAppDue.value = false
    }

    suspend fun check() {
        ask { checkServerUpdate() }
        wake.trySend(Unit)
    }

    /** Installs the version on offer. Returns whether the server then runs it. Needs [follow] to be running. */
    suspend fun install(): Boolean {
        val version = snapshot.value.offer ?: return false
        ask { installServerUpdate(InstallServerUpdateRequest(version)) }
        wake.trySend(Unit)
        val end = snapshot.first { !it.busy && it.answering }
        return end.update?.last?.let { it.version == version && it.outcome == "installed" } == true
    }

    private suspend fun ask(request: suspend SystemApi.() -> ServerUpdate) =
        asking.withLock {
            mutableSnapshot.value =
                try {
                    UpdateSnapshot(system.request())
                } catch (_: IOException) {
                    snapshot.value.copy(answering = false)
                } catch (_: JsonDataException) {
                    UpdateSnapshot(supported = false)
                } catch (e: HttpException) {
                    when (e.code()) {
                        HTTP_NOT_FOUND, HTTP_FORBIDDEN -> UpdateSnapshot(supported = false)
                        // Another device was faster, or the server is just starting. The next answer tells.
                        else -> snapshot.value.copy(answering = false)
                    }
                }
        }
}

private const val RESTART_POLLS = 300
private const val MAX_DOUBLINGS = 6

/**
 * How long to wait before asking again. Quick only while the server works on
 * something, or for the ten minutes a restart may take. After [unclear] answers
 * in a row that said nothing, a minute at first and up to an hour.
 */
internal fun updateWait(
    now: UpdateSnapshot,
    unclear: Int,
    busyWait: Duration,
): Duration =
    when {
        now.answering && now.busy -> busyWait
        now.installing && unclear <= RESTART_POLLS -> busyWait
        unclear > 0 -> minOf(1.minutes * (1 shl minOf(unclear - 1, MAX_DOUBLINGS)), 1.hours)
        else -> 1.hours
    }
