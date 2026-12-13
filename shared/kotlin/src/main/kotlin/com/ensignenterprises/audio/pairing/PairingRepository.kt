package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.apis.DevicesApi
import com.ensignenterprises.audio.api.models.RedeemPairingRequest
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.PinnedServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

internal sealed interface PairingState {
    data object Restoring : PairingState

    data class Unpaired(
        val reason: LostConnection? = null,
    ) : PairingState

    data class Connected(
        val connection: DeviceConnection,
    ) : PairingState
}

internal enum class LostConnection { REVOKED, STORAGE }

internal class PairingRepository(
    private val store: CredentialStore,
    private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<PairingState>(PairingState.Restoring)
    val state = mutableState.asStateFlow()
    val connection: DeviceConnection?
        get() = (state.value as? PairingState.Connected)?.connection

    init {
        scope.launch {
            changeState {
                val stored = storageResult { store.read()?.let { DeviceConnection(it, ::revoked) } }
                stored.fold(
                    onSuccess = { it?.let(PairingState::Connected) ?: PairingState.Unpaired() },
                    onFailure = { PairingState.Unpaired(LostConnection.STORAGE) },
                )
            }
        }
    }

    suspend fun pair(
        text: String,
        deviceName: String,
    ) {
        val qr = HomePairingCode.parse(text)
        changeState {
            if (connection != null) return@changeState state.value
            val device =
                qr.server
                    .api(qr.server.client())
                    .createService(DevicesApi::class.java)
                    .redeemPairing(RedeemPairingRequest(code = qr.code, deviceName = deviceName, pairingId = qr.id))
            val record =
                device.lan?.takeIf {
                    val returned = PinnedServer(it.address, it.pin)
                    qr.server.origin == returned.origin && qr.server.pin == returned.pin
                } ?: throw IOException("Server did not return the pinned home connection")
            val paired = DeviceConnection(record, ::revoked)
            storageResult { store.write(record) }.onFailure { throw IOException("Pairing storage failed", it) }
            PairingState.Connected(paired)
        }
    }

    suspend fun forget(connection: DeviceConnection) {
        disconnect(connection, null)
    }

    suspend fun forgetUnreadable() {
        changeState {
            if (state.value != PairingState.Unpaired(LostConnection.STORAGE)) return@changeState state.value
            store.clear()
            PairingState.Unpaired()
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
            if (this.connection !== connection) return@changeState state.value
            val cleared = storageResult(store::clear)
            if (reason == null && cleared.isFailure) {
                throw IOException("Pairing storage removal failed", cleared.exceptionOrNull())
            }
            PairingState.Unpaired(if (cleared.isSuccess) reason else LostConnection.STORAGE)
        }
    }

    private suspend fun changeState(change: suspend () -> PairingState) {
        withContext(Dispatchers.IO) {
            mutex.withLock { mutableState.value = change() }
        }
    }

    private inline fun <T> storageResult(block: () -> T): Result<T> =
        runCatching(block).onFailure { error ->
            if (error is CancellationException || error !is Exception) throw error
        }
}
