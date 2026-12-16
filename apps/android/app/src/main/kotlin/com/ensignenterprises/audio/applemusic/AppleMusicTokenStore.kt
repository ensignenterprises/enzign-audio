package com.ensignenterprises.audio.applemusic

import com.ensignenterprises.audio.streaming.SealedFile
import java.io.IOException

/** The Music User Token, sealed in one file whose key is in the Android Keystore. */
internal class AppleMusicTokenStore(
    private val file: SealedFile,
) {
    fun read(): String? {
        val token = file.read()?.decodeToString() ?: return null
        if (token.isBlank()) throw IOException("Unreadable Apple Music sign-in")
        return token
    }

    fun write(token: String) = file.write(token.encodeToByteArray())

    fun clear() = file.delete()
}
