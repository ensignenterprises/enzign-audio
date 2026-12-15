package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.connection.Tunnels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException

internal sealed interface PairingState {
    data object Restoring : PairingState

    data class Unpaired(
        val reason: LostConnection? = null,
    ) : PairingState

    /** Paired over tailcat; the server's admin has not approved this device yet (ADR 0015). */
    data class AwaitingApproval(
        val connection: DeviceConnection,
        val fingerprint: String,
    ) : PairingState

    data class Connected(
        val connection: DeviceConnection,
    ) : PairingState
}

internal enum class LostConnection { REVOKED, STORAGE, NOT_APPROVED }

internal class PairingRepository(
    private val store: CredentialStore,
    private val scope: CoroutineScope,
    private val tunnels: Tunnels,
    private val approvalPollMillis: Long = APPROVAL_POLL_MILLIS,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<PairingState>(PairingState.Restoring)
    val state = mutableState.asStateFlow()

    /** The approved connection, if any. */
    val connection: DeviceConnection?
        get() = (state.value as? PairingState.Connected)?.connection

    /** The saved connection, approved or not. */
    private val current: DeviceConnection?
        get() =
            when (val s = state.value) {
                is PairingState.Connected -> s.connection
                is PairingState.AwaitingApproval -> s.connection
                else -> null
            }

    init {
        scope.launch {
            changeState {
                val stored = storageResult { store.read()?.let { DeviceConnection(it, tunnels, ::revoked) } }
                stored.fold(
                    onSuccess = { it?.let(::stateFor) ?: PairingState.Unpaired() },
                    onFailure = { PairingState.Unpaired(LostConnection.STORAGE) },
                )
            }
        }
    }

    suspend fun pair(
        text: String,
        deviceName: String,
    ) {
        val qr = PairingCode.parse(text)
        if (qr is RemotePairingCode) tunnels.checkAddress(qr.address)
        changeState {
            if (current != null) return@changeState state.value
            val record =
                when (qr) {
                    is HomePairingCode -> redeemHome(qr, deviceName)
                    is RemotePairingCode -> redeemRemote(qr, deviceName, tunnels, now())
                }
            val paired = DeviceConnection(record, tunnels, ::revoked)
            storageResult { store.write(record) }.onFailure {
                paired.close()
                throw IOException("Pairing storage failed", it)
            }
            stateFor(paired)
        }
    }

    suspend fun forget(connection: DeviceConnection) {
        disconnect(connection, null)
    }

    /** Clears a saved pairing that could not be read, so the user can pair again. */
    suspend fun forgetUnreadable() {
        changeState {
            if (state.value != PairingState.Unpaired(LostConnection.STORAGE)) return@changeState state.value
            store.clear()
            PairingState.Unpaired()
        }
    }

    /** The device changed networks, so the next request tries home first. */
    fun networkChanged() {
        current?.networkChanged()
    }

    private fun stateFor(connection: DeviceConnection): PairingState {
        val pending = connection.record.pending ?: return PairingState.Connected(connection)
        return PairingState.AwaitingApproval(connection, pending.fingerprint)
    }

    /**
     * Polls, backing off, until the server answers as for an approved device.
     * A 401 revokes through the client. A dismissed or expired device gets no
     * answer through the tunnel, so give up when the server's pending window ends.
     */
    private suspend fun awaitApproval(
        connection: DeviceConnection,
        pendingSince: Long,
    ) {
        val health = Request.Builder().url(PairedOrigin.mediaUrl(HEALTH_PATH)).build()
        var pause = approvalPollMillis
        while (state.value.isWaitingFor(connection)) {
            if (now() - pendingSince >= PENDING_TTL_MILLIS) {
                disconnect(connection, LostConnection.NOT_APPROVED)
                return
            }
            val approved =
                try {
                    connection.client
                        .newCall(health)
                        .execute()
                        .use { it.isSuccessful }
                } catch (_: IOException) {
                    false
                }
            if (approved) {
                approve(connection)
                return
            }
            delay(pause)
            pause = minOf(pause * 2, approvalPollMillis * MAX_BACKOFF_FACTOR)
        }
    }

    private suspend fun approve(connection: DeviceConnection) {
        changeState {
            if (!state.value.isWaitingFor(connection)) return@changeState state.value
            // The server holds the approval; a failed save only means asking it again after a restart.
            storageResult { store.write(connection.record.copy(pending = null)) }
            PairingState.Connected(connection)
        }
    }

    private fun revoked(connection: DeviceConnection) {
        scope.launch { disconnect(connection, LostConnection.REVOKED) }
    }

    private suspend fun disconnect(
        connection: DeviceConnection,
        reason: LostConnection?,
    ) {
        changeState {
            if (current !== connection) return@changeState state.value
            val cleared = storageResult(store::clear)
            if (reason == null && cleared.isFailure) {
                throw IOException("Pairing storage removal failed", cleared.exceptionOrNull())
            }
            storageResult(connection::close)
            PairingState.Unpaired(if (cleared.isSuccess) reason else LostConnection.STORAGE)
        }
    }

    /**
     * Publishes the new state, then starts polling for a newly pending device.
     * The poller stops once the state moves on, so it must not start before
     * the state that it waits on is visible.
     */
    private suspend fun changeState(change: suspend () -> PairingState) {
        withContext(io) {
            mutex.withLock {
                val previous = state.value
                val next = change()
                mutableState.value = next
                if (next is PairingState.AwaitingApproval && next != previous) {
                    val since = checkNotNull(next.connection.record.pending).sinceMillis
                    scope.launch(io) { awaitApproval(next.connection, since) }
                }
            }
        }
    }

    private inline fun <T> storageResult(block: () -> T): Result<T> =
        runCatching(block).onFailure { error ->
            if (error is CancellationException || error !is Exception) throw error
        }

    private companion object {
        const val HEALTH_PATH = "/api/v1/system/health"
        const val APPROVAL_POLL_MILLIS = 5_000L
        const val MAX_BACKOFF_FACTOR = 12 // polls at most once a minute
        const val PENDING_TTL_MILLIS = 24 * 60 * 60 * 1000L // the server's PendingTTL
    }
}

private fun PairingState.isWaitingFor(connection: DeviceConnection): Boolean =
    (this as? PairingState.AwaitingApproval)?.connection === connection
