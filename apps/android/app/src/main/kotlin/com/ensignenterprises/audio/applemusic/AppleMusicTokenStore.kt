package com.ensignenterprises.audio.applemusic

import com.ensignenterprises.audio.streaming.SealedFile
import java.io.IOException

/**
 * The Music User Token, sealed in one file whose key is in the Android Keystore. MusicKit
 * saves its own copy once it has made a player; [deleteMusicKitCopy] deletes that one.
 */
internal class AppleMusicTokenStore(
    private val file: SealedFile,
    private val deleteMusicKitCopy: () -> Unit,
) {
    /** The token, or null when signed out, which also deletes a MusicKit copy left behind. */
    fun read(): String? {
        val token = file.read()?.decodeToString()
        if (token == null) {
            deleteMusicKitCopy()
            return null
        }
        if (token.isBlank()) throw IOException("Unreadable Apple Music sign-in")
        return token
    }

    fun write(token: String) = file.write(token.encodeToByteArray())

    /** Deletes both copies, and still tries the second when the first can't be deleted. */
    fun clear() {
        try {
            deleteMusicKitCopy()
        } finally {
            file.delete()
        }
    }
}
