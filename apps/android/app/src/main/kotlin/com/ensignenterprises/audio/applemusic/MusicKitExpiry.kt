package com.ensignenterprises.audio.applemusic

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.IOException
import java.util.Base64

internal class ExpiryJson(
    val exp: Long?,
)

internal enum class MusicKitExpiry { CURRENT, UPDATE_SOON, EXPIRED }

private const val NOTICE_SECONDS = 30L * 24 * 60 * 60
private const val JWT_PARTS = 3
private val expiryAdapter by lazy {
    Moshi.Builder().add(KotlinJsonAdapterFactory()).build().adapter(ExpiryJson::class.java)
}

/** Only a local update reminder. Apple authenticates the token and enforces entitlement. */
internal fun musicKitExpiry(
    token: String,
    now: Long,
): MusicKitExpiry {
    val expires =
        try {
            val claims = token.split('.').takeIf { it.size == JWT_PARTS }?.get(1).orEmpty()
            expiryAdapter.fromJson(Base64.getUrlDecoder().decode(claims).decodeToString())?.exp
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: JsonDataException) {
            null
        }
    return when {
        expires == null || expires <= now -> MusicKitExpiry.EXPIRED
        expires <= now + NOTICE_SECONDS -> MusicKitExpiry.UPDATE_SOON
        else -> MusicKitExpiry.CURRENT
    }
}
