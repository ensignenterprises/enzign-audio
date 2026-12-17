package com.ensignenterprises.audio.reader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException

/** Local system voices only. Passage text goes through stdin, never process arguments. */
internal class DesktopNarrator : Narrator {
    private val windows = System.getProperty("os.name").startsWith("Windows")
    private val init = """
        Add-Type -AssemblyName System.Speech
        ${'$'}speaker = New-Object System.Speech.Synthesis.SpeechSynthesizer
        [Console]::InputEncoding = [Console]::OutputEncoding = [Text.Encoding]::UTF8
    """.trimIndent()
    private fun powershell(script: String) =
        ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", "$init\n$script")

    override suspend fun voices(): List<String> = runInterruptible(Dispatchers.IO) {
        val builder = if (windows) powershell("${'$'}speaker.GetInstalledVoices() | ForEach-Object { ${'$'}_.VoiceInfo.Name }")
        else ProcessBuilder("espeak-ng", "--voices")
        val process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val lines = process.inputStream.bufferedReader().readLines()
            if (windows) lines.filter(String::isNotBlank)
            else lines.drop(1).mapNotNull { it.trim().split(Regex("\\s+")).getOrNull(1) }.distinct()
        } finally {
            process.destroyForcibly()
        }
    }

    override suspend fun speak(voice: String, text: String) = runInterruptible(Dispatchers.IO) {
        val builder = if (windows) powershell("""
            ${'$'}ErrorActionPreference = 'Stop'
            ${'$'}speaker.SelectVoice([Console]::ReadLine())
            ${'$'}speaker.Speak([Console]::ReadToEnd())
        """.trimIndent()) else ProcessBuilder("espeak-ng", "-v", voice, "--stdin")
        val process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            process.outputStream.bufferedWriter().use { it.write(if (windows) "$voice\n$text" else text) }
            if (process.waitFor() != 0) throw IOException()
        } finally {
            process.destroyForcibly()
        }
    }

    override fun close() = Unit
}
