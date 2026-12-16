package com.ensignenterprises.audio.pairing

import org.junit.Assert.assertEquals
import org.junit.Test

class AdminUnlockTest {
    @Test
    fun refusesAdminSwitchWithoutSecureDeviceCredential() {
        assertEquals(UnlockMethod.UNAVAILABLE, adminUnlockMethod(29, secure = false, strongBiometric = false))
        assertEquals(UnlockMethod.UNAVAILABLE, adminUnlockMethod(30, secure = false, strongBiometric = true))
    }

    @Test
    fun androidTenUsesSeparateBiometricAndCredentialPrompts() {
        assertEquals(UnlockMethod.BIOMETRICS_WITH_CREDENTIAL_FALLBACK, adminUnlockMethod(29, true, true))
        assertEquals(UnlockMethod.CREDENTIAL, adminUnlockMethod(29, true, false))
        assertEquals(UnlockMethod.COMBINED_PROMPT, adminUnlockMethod(30, true, false))
    }
}
