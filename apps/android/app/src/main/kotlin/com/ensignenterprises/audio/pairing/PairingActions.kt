package com.ensignenterprises.audio.pairing

import androidx.annotation.StringRes
import com.ensignenterprises.audio.R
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
    @param:StringRes val error: Int? = null,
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

    fun pair(text: String) = run { pairError(text) }

    fun switchTo(
        id: String,
        unlock: AdminUnlock,
    ) = run {
        var error: Int? = null
        try {
            pairing.switchTo(id) { entry ->
                when (withContext(Dispatchers.Main.immediate) { unlock.verify(entry.displayName.orEmpty()) }) {
                    UnlockResult.GRANTED -> true
                    UnlockResult.CANCELLED -> false
                    UnlockResult.NO_SCREEN_LOCK -> {
                        error = R.string.admin_screen_lock_required
                        false
                    }
                }
            }
        } catch (_: IOException) {
            error = R.string.profile_switch_failed
        } catch (_: JsonDataException) {
            error = R.string.profile_switch_failed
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
                R.string.pairing_removal_failed
            }
        }

    private fun run(action: suspend () -> Int?) {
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

    @StringRes
    private suspend fun pairError(text: String): Int? =
        try {
            pairing.pair(text, deviceName)
            null
        } catch (_: PairingLimitReached) {
            R.string.profile_limit
        } catch (_: IllegalArgumentException) {
            R.string.invalid_qr
        } catch (_: SSLException) {
            R.string.pairing_tls_failure
        } catch (_: HttpException) {
            R.string.pairing_rejected
        } catch (_: IOException) {
            R.string.pairing_unavailable
        } catch (_: JsonDataException) {
            R.string.pairing_rejected
        }
}
