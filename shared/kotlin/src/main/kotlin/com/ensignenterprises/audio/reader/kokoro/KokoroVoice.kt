package com.ensignenterprises.audio.reader.kokoro

import java.util.UUID

internal data class KokoroVoice(
    val id: String,
) {
    val region: String get() = if (id.startsWith('b')) "UK" else "US"

    /** Custom names are for display. The reader remembers the stable ID. */
    val label: String
        get() = if (isCustom(id)) id else "$PREFIX${id.substringAfter('_').replaceFirstChar(Char::uppercase)} ($region)"

    companion object {
        private const val PREFIX = "Kokoro · "
        private val CUSTOM = Regex("custom-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        fun isBundledLabel(voice: String): Boolean = voice.startsWith(PREFIX)

        fun newCustomId(): String = "custom-${UUID.randomUUID()}"

        fun isCustom(voice: String): Boolean = CUSTOM.matches(voice)
    }
}
