package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.DeviceConnection
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.IOException
import javax.net.ssl.SSLException

internal data class PairingProgress(
    val busy: Boolean = false,
    val error: String? = null,
)

internal class PairingActions(
    private val pairing: PairingRepository,
    private val scope: CoroutineScope,
    private val deviceName: String,
) {
    val state = pairing.state
    val saved = pairing.saved
    private val mutableProgress = MutableStateFlow(PairingProgress())
    val progress = mutableProgress.asStateFlow()

    fun refreshProfile() {
        scope.launch { pairing.refreshActiveProfile() }
    }

    fun clearError() {
        if (!progress.value.busy) mutableProgress.value = PairingProgress()
    }

    val playsOnDevice get() = pairing.playsOnDevice

    fun pair(text: String) = run { pairing.pairError(text, deviceName) }

    /** Opens the library inside this app, which needs no server. */
    fun openOnDevice() =
        run {
            try {
                pairing.openOnDevice()
                null
            } catch (_: PairingLimitReached) {
                PairingText.PROFILE_LIMIT
            } catch (_: IOException) {
                PairingText.ON_DEVICE_FAILED
            }
        }

    fun switchTo(
        id: String,
        unlock: ProfileUnlock?,
    ) = run {
        var error: String? = null
        try {
            pairing.switchTo(
                id,
                unlock?.let { verifier ->
                    { entry ->
                        val name = entry.displayName.orEmpty()
                        val result = withContext(Dispatchers.Main.immediate) { verifier.verify(name) }
                        when (result) {
                            UnlockResult.GRANTED -> true
                            UnlockResult.CANCELLED -> false
                            UnlockResult.NO_SCREEN_LOCK -> {
                                error = PairingText.ADMIN_SCREEN_LOCK_REQUIRED
                                false
                            }
                        }
                    }
                },
            )
        } catch (_: IOException) {
            error = PairingText.PROFILE_SWITCH_FAILED
        } catch (_: JsonDataException) {
            error = PairingText.PROFILE_SWITCH_FAILED
        }
        error
    }

    fun remove(id: String) = remove { pairing.remove(id) }

    fun cancelPending(connection: DeviceConnection) = remove { pairing.cancelPending(connection) }

    fun forgetUnreadable() = remove { pairing.forgetUnreadable() }

    private fun remove(action: suspend () -> Unit) =
        run {
            try {
                action()
                null
            } catch (_: IOException) {
                PairingText.PAIRING_REMOVAL_FAILED
            }
        }

    private fun run(action: suspend () -> String?) {
        if (progress.value.busy) return
        mutableProgress.value = PairingProgress(busy = true)
        scope.launch {
            try {
                mutableProgress.value = PairingProgress(error = action())
            } finally {
                if (progress.value.busy) mutableProgress.value = PairingProgress()
            }
        }
    }
}

private suspend fun PairingRepository.pairError(
    text: String,
    deviceName: String,
): String? =
    try {
        pair(text, deviceName)
        null
    } catch (_: PairingLimitReached) {
        PairingText.PROFILE_LIMIT
    } catch (_: IllegalArgumentException) {
        PairingText.INVALID_QR
    } catch (_: SSLException) {
        PairingText.PAIRING_TLS_FAILURE
    } catch (_: HttpException) {
        PairingText.PAIRING_REJECTED
    } catch (_: IOException) {
        PairingText.PAIRING_UNAVAILABLE
    } catch (_: JsonDataException) {
        PairingText.PAIRING_REJECTED
    }
