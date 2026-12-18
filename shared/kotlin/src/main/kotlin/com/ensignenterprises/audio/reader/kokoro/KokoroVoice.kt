package com.ensignenterprises.audio.reader.kokoro

internal data class KokoroVoice(
    val id: String,
) {
    val region: String get() = if (id.startsWith('b')) "UK" else "US"
    val label: String get() = "$PREFIX${id.substringAfter('_').replaceFirstChar(Char::uppercase)} ($region)"

    companion object {
        private const val PREFIX = "Kokoro · "

        fun isBundledLabel(voice: String): Boolean = voice.startsWith(PREFIX)
    }
}
