package com.ensignenterprises.audio.streaming

import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** A stand-in for the Android Keystore on the JVM: an AES key held in memory. */
internal class SoftwareKey : SealingKey {
    var key: SecretKey? = null
    var destroyed = 0

    override fun get(create: Boolean): SecretKey? {
        if (key == null && create) key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return key
    }

    override fun destroy() {
        destroyed++
        key = null
    }
}
