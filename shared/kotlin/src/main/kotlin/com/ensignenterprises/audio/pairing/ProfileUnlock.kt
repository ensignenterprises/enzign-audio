package com.ensignenterprises.audio.pairing

internal enum class UnlockResult { GRANTED, CANCELLED, NO_SCREEN_LOCK }

internal fun interface ProfileUnlock {
    suspend fun verify(name: String): UnlockResult
}
