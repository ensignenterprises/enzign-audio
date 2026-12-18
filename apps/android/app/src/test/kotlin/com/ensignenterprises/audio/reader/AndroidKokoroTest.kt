package com.ensignenterprises.audio.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidKokoroTest {
    @Test
    fun armv7ProcessDoesNotOfferKokoroEvenOnA64BitDevice() {
        val available =
            androidKokoroRuntimeAvailable(false, arrayOf("arm64-v8a", "armeabi-v7a")) {
                error("The 32-bit process should never try to load ONNX Runtime")
            }
        assertFalse(available)
    }

    @Test
    fun supportedAbiStillRequiresWorkingNativeRuntime() {
        assertFalse(androidKokoroRuntimeAvailable(true, arrayOf("arm64-v8a")) { throw UnsatisfiedLinkError() })
        assertTrue(androidKokoroRuntimeAvailable(true, arrayOf("x86_64")) {})
    }
}
