package com.ensignenterprises.audio.pairing

import androidx.annotation.StringRes
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.connection.DeviceConnection
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.io.IOException
import javax.net.ssl.SSLException

internal data class PairingProgress(
    val busy: Boolean = false,
    @param:StringRes val error: Int? = null,
    val forgetFailed: Boolean = false,
)

internal class PairingActions(
    private val pairing: PairingRepository,
    private val scope: CoroutineScope,
    private val deviceName: String,
) {
    val state = pairing.state
    private val mutableProgress = MutableStateFlow(PairingProgress())
    val progress = mutableProgress.asStateFlow()

    fun pair(text: String) {
        if (progress.value.busy) return
        mutableProgress.value = PairingProgress(busy = true)
        scope.launch {
            mutableProgress.value = PairingProgress(error = pairError(text))
        }
    }

    fun forget(connection: DeviceConnection) {
        scope.launch {
            mutableProgress.value =
                try {
                    pairing.forget(connection)
                    PairingProgress()
                } catch (_: IOException) {
                    PairingProgress(forgetFailed = true)
                }
        }
    }

    @StringRes
    private suspend fun pairError(text: String): Int? =
        try {
            pairing.pair(text, deviceName)
            null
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
