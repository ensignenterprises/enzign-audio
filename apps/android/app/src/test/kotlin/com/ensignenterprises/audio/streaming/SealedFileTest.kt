package com.ensignenterprises.audio.streaming

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.SecretKey

class SealedFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val key = SoftwareKey()
    private val secret = "refresh-token-synthetic-0123456789".encodeToByteArray()

    @Test
    fun aSealedFileRoundTripsAndNeverHoldsThePlaintext() {
        val file = folder.root.resolve("sealed")
        val sealed = SealedFile(file, key)
        assertNull(sealed.read())
        sealed.write(secret)
        assertArrayEquals(secret, sealed.read())
        assertFalse(file.readBytes().decodeToString(throwOnInvalidSequence = false).contains("refresh-token"))
    }

    @Test
    fun eachWriteUsesAFreshNonce() {
        val file = folder.root.resolve("sealed")
        val sealed = SealedFile(file, key)
        sealed.write(secret)
        val first = file.readBytes()
        sealed.write(secret)
        assertFalse(first.contentEquals(file.readBytes()))
    }

    @Test(expected = IOException::class)
    fun aTamperedFileIsRefused() {
        val file = folder.root.resolve("sealed")
        SealedFile(file, key).write(secret)
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes.last().toInt() xor 1).toByte()
        file.writeBytes(bytes)
        SealedFile(file, key).read()
    }

    @Test(expected = IOException::class)
    fun aSealedFileCannotBeSwappedForAnotherNamedOne() {
        val other = folder.root.resolve("other")
        SealedFile(other, key).write(secret)
        val target = folder.root.resolve("sealed")
        other.copyTo(target)
        SealedFile(target, key).read()
    }

    @Test
    fun deletingRemovesTheFileAndDestroysTheKey() {
        val file = folder.root.resolve("sealed")
        val sealed = SealedFile(file, key)
        sealed.write(secret)
        sealed.delete()
        assertFalse(file.exists())
        assertNull(key.key)
        assertEquals(1, key.destroyed)
        assertNull(sealed.read())
    }

    @Test(expected = IOException::class)
    fun aFileWhoseKeyIsGoneCannotBeOpened() {
        val file = folder.root.resolve("sealed")
        SealedFile(file, key).write(secret)
        key.key = null
        SealedFile(file, key).read()
    }

    @Test
    fun keyLookupAndGenerationFailuresAreStorageErrors() {
        val file = folder.root.resolve("sealed")
        SealedFile(file, key).write(secret)
        val unavailable =
            object : SealingKey {
                override fun get(create: Boolean): SecretKey =
                    if (create) throw ProviderException("Generation failed") else throw KeyStoreException("Locked")

                override fun destroy() = Unit
            }
        val sealed = SealedFile(file, unavailable)
        assertThrows(IOException::class.java) { sealed.read() }
        assertThrows(IOException::class.java) { sealed.write(secret) }
        assertArrayEquals(secret, SealedFile(file, key).read())
    }
}
