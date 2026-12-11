package com.ensignenterprises.audio

import android.app.Application
import android.os.Build
import com.ensignenterprises.audio.pairing.KeystoreCredentialStore
import com.ensignenterprises.audio.pairing.PairingActions
import com.ensignenterprises.audio.pairing.PairingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AudioApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val pairing by lazy { PairingRepository(KeystoreCredentialStore(this), scope) }
    internal val pairingActions by lazy {
        val deviceName =
            Build.MODEL
                .trim()
                .take(MAX_DEVICE_NAME_LENGTH)
                .ifBlank { "Android" }
        PairingActions(pairing, scope, deviceName)
    }

    private companion object {
        const val MAX_DEVICE_NAME_LENGTH = 64
    }
}
