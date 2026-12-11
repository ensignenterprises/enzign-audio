package com.ensignenterprises.audio.pairing

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.LANConnection
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface CredentialStore {
    fun read(): LANConnection?

    fun write(record: LANConnection)

    fun clear()
}

internal class KeystoreCredentialStore(
    context: Context,
) : CredentialStore {
    private val file = AtomicFile(File(context.noBackupFilesDir, "paired-server"))
    private val json = Serializer.moshi.adapter(LANConnection::class.java)

    override fun read(): LANConnection? {
        val encrypted =
            try {
                file.readFully()
            } catch (_: FileNotFoundException) {
                return null
            }
        if (encrypted.size <= IV_SIZE) throw IOException("Invalid pairing record")
        val params = GCMParameterSpec(GCM_TAG_BITS, encrypted, 0, IV_SIZE)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), params)
        val plaintext = cipher.doFinal(encrypted, IV_SIZE, encrypted.size - IV_SIZE)
        return requireNotNull(json.fromJson(plaintext.decodeToString()))
    }

    override fun write(record: LANConnection) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        check(cipher.iv.size == IV_SIZE)
        val encrypted = cipher.iv + cipher.doFinal(json.toJson(record).encodeToByteArray())
        val output = file.startWrite()
        var written = false
        try {
            output.write(encrypted)
            written = true
        } finally {
            if (written) file.finishWrite(output) else file.failWrite(output)
        }
        // AtomicFile reports rename errors through the system log instead of throwing.
        if (!file.readFully().contentEquals(encrypted)) throw IOException("Could not save pairing")
    }

    override fun clear() {
        file.delete()
        if (file.baseFile.exists()) throw IOException("Could not clear pairing")
    }

    private fun key(create: Boolean): SecretKey {
        val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keystore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) throw IOException("Pairing encryption key is missing")

        val spec =
            KeyGenParameterSpec
                .Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(AES_KEY_BITS)
                .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val KEY_ALIAS = "enzign-paired-server-v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val GCM_TAG_BITS = 128
        const val AES_KEY_BITS = 256
    }
}
