package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.DeviceConnection
import java.io.IOException

internal sealed interface PairingState {
    data object Restoring : PairingState

    data class Unpaired(
        val reason: LostConnection? = null,
    ) : PairingState

    data class AwaitingApproval(
        val connection: DeviceConnection,
        val fingerprint: String,
    ) : PairingState

    data class Connected(
        val connection: DeviceConnection,
    ) : PairingState
}

internal enum class LostConnection { REVOKED, STORAGE, NOT_APPROVED, ON_DEVICE }

internal class PairingLimitReached : IOException("This device already has eight saved profiles.")
