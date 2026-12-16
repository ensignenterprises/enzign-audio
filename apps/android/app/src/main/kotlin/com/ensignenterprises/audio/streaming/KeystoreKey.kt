package com.ensignenterprises.audio.streaming

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** An AES-256 key held by the Android Keystore under [alias]; its bytes never enter the app. */
internal class KeystoreKey(
    private val alias: String,
) : SealingKey {
    override fun get(create: Boolean): SecretKey? {
        val existing = keystore().getKey(alias, null) as? SecretKey
        return when {
            existing != null -> existing
            create -> generate()
            else -> null
        }
    }

    private fun generate(): SecretKey {
        val spec =
            KeyGenParameterSpec
                .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(AES_KEY_BITS)
                .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    override fun destroy() {
        keystore().deleteEntry(alias)
    }

    private fun keystore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val AES_KEY_BITS = 256
    }
}
