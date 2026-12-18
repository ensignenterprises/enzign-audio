@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlinx.coroutines.runInterruptible
import java.io.IOException

/** Local system voices only. Passage text goes through stdin, never process arguments. */
internal class DesktopNarrator : Narrator {
    private val windows = System.getProperty("os.name").startsWith("Windows")
    override val reportsWords get() = windows

    private val init = """
        Add-Type -AssemblyName System.Speech
        ${'$'}speaker = New-Object System.Speech.Synthesis.SpeechSynthesizer
        [Console]::InputEncoding = [Console]::OutputEncoding = [Text.Encoding]::UTF8
    """.trimIndent()
    private fun powershell(script: String) =
        ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", "$init\n$script")

    override suspend fun voices(): List<String> = installedVoices(null)

    override suspend fun fallbackVoice(language: String?): String? {
        if (!windows && language != null) return null
        return installedVoices(language).firstOrNull()
    }

    private suspend fun installedVoices(language: String?): List<String> = runInterruptible(Dispatchers.IO) {
        val builder = if (windows) powershell("""
            ${'$'}speaker.GetInstalledVoices() | Where-Object {
                -not ${'$'}env:ENZIGN_READER_LANGUAGE -or
                ${'$'}_.VoiceInfo.Culture.TwoLetterISOLanguageName -eq ${'$'}env:ENZIGN_READER_LANGUAGE
            } | ForEach-Object { ${'$'}_.VoiceInfo.Name }
        """.trimIndent())
        else ProcessBuilder("flite", "-lv")
        if (language != null) builder.environment()["ENZIGN_READER_LANGUAGE"] = language
        val process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val lines = process.inputStream.bufferedReader().readLines()
            if (windows) lines.filter(String::isNotBlank)
            else lines.firstOrNull { it.startsWith("Voices available:") }
                ?.substringAfter(':')?.trim()?.split(Regex("\\s+")).orEmpty()
                .filter { it.matches(Regex("[a-z0-9_-]+")) }
        } finally {
            process.destroyForcibly()
        }
    }

    override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) = coroutineScope {
        val offsets = Channel<Int>(Channel.UNLIMITED)
        val listener = launch { for (offset in offsets) onWord(offset) }
        try {
            runInterruptible(Dispatchers.IO) {
                val builder = if (windows) powershell("""
                    ${'$'}ErrorActionPreference = 'Stop'
                    ${'$'}speaker.SelectVoice([Console]::ReadLine())
                    ${'$'}speaker.Rate = ${((speed - 1) * 6).roundToInt().coerceIn(-10, 10)}
                    Register-ObjectEvent ${'$'}speaker SpeakProgress -SourceIdentifier word | Out-Null
                    Register-ObjectEvent ${'$'}speaker SpeakCompleted -SourceIdentifier finished | Out-Null
                    ${'$'}speaker.SpeakAsync([Console]::ReadToEnd()) | Out-Null
                    while (${'$'}true) {
                        ${'$'}speechEvent = Wait-Event
                        Remove-Event -EventIdentifier ${'$'}speechEvent.EventIdentifier
                        if (${'$'}speechEvent.SourceIdentifier -eq 'finished') {
                            if (${'$'}speechEvent.SourceEventArgs.Error) { throw ${'$'}speechEvent.SourceEventArgs.Error }
                            break
                        }
                        [Console]::WriteLine(${'$'}speechEvent.SourceEventArgs.CharacterPosition)
                    }
                """.trimIndent()) else ProcessBuilder("flite", "-voice", voice, "--setf", "duration_stretch=${1 / speed}", "-f", "/dev/stdin", "-o", "play")
                val process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start()
                try {
                    process.outputStream.bufferedWriter().use { it.write(if (windows) "$voice\n$text" else text) }
                    val line = process.inputStream.bufferedReader()
                    while (process.isAlive || line.ready()) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        if (line.ready()) {
                            line.readLine()?.toIntOrNull()?.let { offsets.trySend(it) }
                        } else {
                            Thread.sleep(15)
                        }
                    }
                    if (process.waitFor() != 0) throw IOException()
                } finally {
                    process.destroyForcibly()
                }
            }
        } finally {
            offsets.close()
            listener.join()
        }
    }

    override fun close() = Unit
}
