package com.ensignenterprises.audio.streaming

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The AES key that seals a file. On a phone it lives in the Android Keystore and never leaves it. */
internal interface SealingKey {
    /** The key, or null when it doesn't exist and [create] is false. */
    fun get(create: Boolean): SecretKey?

    /** Destroys the key, so anything it sealed can never be opened again. */
    fun destroy()
}

/**
 * A small file encrypted with AES-GCM under a [SealingKey]. The file's name is bound in
 * as associated data, so a sealed file can't be swapped for another one.
 */
internal class SealedFile(
    private val file: File,
    private val key: SealingKey,
) {
    private val label = file.name.encodeToByteArray()

    @Suppress("ThrowsCount")
    fun read(): ByteArray? {
        if (!file.exists()) return null
        val sealed = file.readBytes()
        if (sealed.size <= IV_SIZE) throw IOException("Sealed file is truncated")
        return usingKeyStore {
            val secret = key.get(create = false) ?: throw IOException("Sealing key is missing")
            Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(GCM_TAG_BITS, sealed, 0, IV_SIZE))
                updateAAD(label)
                doFinal(sealed, IV_SIZE, sealed.size - IV_SIZE)
            }
        }
    }

    fun write(plaintext: ByteArray) {
        val sealed =
            usingKeyStore {
                val secret = key.get(create = true) ?: throw IOException("Sealing key is missing")
                Cipher.getInstance(TRANSFORMATION).run {
                    // The cipher picks a fresh random IV; the Keystore refuses caller-chosen ones.
                    init(Cipher.ENCRYPT_MODE, secret)
                    updateAAD(label)
                    check(iv.size == IV_SIZE)
                    iv + doFinal(plaintext)
                }
            }
        file.parentFile?.mkdirs()
        val staged = File(file.parentFile, file.name + ".new")
        staged.writeBytes(sealed)
        Files.move(staged.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Deletes the file and its key. */
    fun delete() {
        val staged = File(file.parentFile, file.name + ".new")
        staged.delete()
        file.delete()
        usingKeyStore { key.destroy() }
        if (file.exists() || staged.exists()) throw IOException("Couldn't delete the sealed file")
    }

    private inline fun <T> usingKeyStore(action: () -> T): T =
        try {
            action()
        } catch (e: GeneralSecurityException) {
            throw IOException("Sealed storage operation failed", e)
        } catch (e: ProviderException) {
            throw IOException("Sealed storage provider failed", e)
        }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val GCM_TAG_BITS = 128
    }
}
