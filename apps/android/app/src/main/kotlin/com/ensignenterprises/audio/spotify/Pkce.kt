package com.ensignenterprises.audio.spotify

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** OAuth 2.0 PKCE (RFC 7636) with the S256 method: the app proves it started the sign-in it redeems. */
internal class Pkce private constructor(
    val verifier: String,
) {
    val challenge: String get() = challengeFor(verifier)

    companion object {
        private const val VERIFIER_BYTES = 64

        fun create(random: SecureRandom = SecureRandom()): Pkce = Pkce(randomUrlToken(random, VERIFIER_BYTES))

        fun challengeFor(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray())
            return base64Url(digest)
        }
    }
}

/** [bytes] random bytes as unpadded base64url, which uses only RFC 7636's unreserved characters. */
internal fun randomUrlToken(
    random: SecureRandom,
    bytes: Int,
): String = base64Url(ByteArray(bytes).also(random::nextBytes))

private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
