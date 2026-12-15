package com.ensignenterprises.audio.spotify

import com.ensignenterprises.audio.streaming.SealedFile
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import java.io.IOException

/** Where the Spotify tokens live: one sealed file whose key is in the Android Keystore. */
internal class SpotifyTokenStore(
    private val file: SealedFile,
) {
    private val json = spotifyMoshi.adapter(SpotifyTokens::class.java)

    fun read(): SpotifyTokens? {
        val plaintext = file.read() ?: return null
        val tokens =
            try {
                json.fromJson(plaintext.decodeToString())
            } catch (_: JsonDataException) {
                null
            } catch (_: JsonEncodingException) {
                null
            }
        return tokens ?: throw IOException("Unreadable Spotify sign-in")
    }

    fun write(tokens: SpotifyTokens) = file.write(json.toJson(tokens).encodeToByteArray())

    fun clear() = file.delete()
}
