package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.PinnedServer
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

internal class HomePairingCode private constructor(
    val server: PinnedServer,
    val id: String,
    val code: String,
) {
    companion object {
        private const val MAX_QR_LENGTH = 2048

        fun parse(text: String): HomePairingCode {
            require(text.length <= MAX_QR_LENGTH)
            val link = URI.create(text)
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
            return HomePairingCode(PinnedServer(field("addr"), field("pin")), field("id"), field("code"))
        }

        private fun decode(value: String): String = URLDecoder.decode(value, StandardCharsets.UTF_8.name())
    }
}
