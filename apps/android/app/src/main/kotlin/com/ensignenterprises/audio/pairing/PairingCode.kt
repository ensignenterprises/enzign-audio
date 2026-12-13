package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.PinnedServer
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** A scanned or pasted enzign-audio://pair link. */
internal sealed interface PairingCode {
    val code: String

    companion object {
        private const val MAX_LINK_LENGTH = 4096

        /**
         * Parses a pairing link. An HTTPS address is a home-only code with a
         * TLS pin; any other address is a tailcat invite (ADR 0014).
         */
        fun parse(text: String): PairingCode {
            val trimmed = text.trim()
            require(trimmed.length <= MAX_LINK_LENGTH)
            val link = URI.create(trimmed)
            require(link.scheme == "enzign-audio" && link.rawAuthority == "pair")
            require(link.rawPath.isEmpty() && link.rawFragment == null)

            val fields = mutableMapOf<String, String>()
            val known = setOf("addr", "pin", "id", "code")
            for (entry in requireNotNull(link.rawQuery).split('&')) {
                val key = decode(entry.substringBefore('='))
                if (key in known) {
                    val value = decode(entry.substringAfter('=', ""))
                    require(value.isNotBlank() && fields.put(key, value) == null)
                }
            }

            fun field(name: String) = requireNotNull(fields[name])
            val address = field("addr")
            return if (address.startsWith("https://")) {
                HomePairingCode(PinnedServer(address, field("pin")), field("id"), field("code"))
            } else {
                require(':' !in address && '/' !in address)
                RemotePairingCode(address, field("code"))
            }
        }

        private fun decode(value: String): String = URLDecoder.decode(value, StandardCharsets.UTF_8.name())
    }
}

internal class HomePairingCode(
    val server: PinnedServer,
    val id: String,
    override val code: String,
) : PairingCode

/** A tailcat invite: the pairing-only address and its single-use code. */
internal class RemotePairingCode(
    val address: String,
    override val code: String,
) : PairingCode
