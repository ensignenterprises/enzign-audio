@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.runtime.Composable
import com.ensignenterprises.audio.reader.voices.Microphone
import com.ensignenterprises.audio.reader.voices.VOICE_RATE
import com.ensignenterprises.audio.reader.voices.VoiceClip
import com.ensignenterprises.audio.reader.voices.VoicePlatform
import com.ensignenterprises.audio.reader.voices.VoiceProblem
import com.ensignenterprises.audio.reader.voices.VoiceStudio
import com.ensignenterprises.audio.reader.voices.collectSpeech
import com.ensignenterprises.audio.reader.voices.readWav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.TargetDataLine

internal class DesktopVoices(private val frame: Frame, override val studio: VoiceStudio) : VoicePlatform {
    override val importLabel = "Import WAV"

    // Desktop systems have no permission prompt for the app to request. A blocked microphone fails to open.
    @Composable
    override fun rememberMicrophone(onReady: () -> Unit, onDenied: () -> Unit): () -> Unit = onReady

    @Composable
    override fun rememberAudioImport(onImport: (suspend () -> Unit) -> Unit,
        consume: suspend (() -> VoiceClip) -> Unit, onUnavailable: () -> Unit): () -> Unit = {
        val dialog = FileDialog(frame, "Import a WAV recording", FileDialog.LOAD)
        try {
            dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in setOf("wav", "wave") }
            dialog.isVisible = true
            val filename = dialog.file
            if (filename != null) {
                val file = File(dialog.directory, filename)
                onImport { consume { file.inputStream().use(::readWav) } }
            }
        } catch (_: IllegalStateException) {
            onUnavailable()
        } finally {
            dialog.dispose()
        }
    }
}

internal class DesktopMicrophone : Microphone {
    override suspend fun record(onElapsed: (Float) -> Boolean): FloatArray = withContext(Dispatchers.IO) {
        val line = formats.firstNotNullOfOrNull(::open)
            ?: throw VoiceProblem("No microphone is available. Check that it’s connected and allowed in settings.")
        try {
            line.start()
            val format = line.format
            val rate = format.sampleRate.toInt()
            val pcm = ByteArray(rate / 10 * format.frameSize)
            val values = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            collectSpeech(rate, onElapsed) { block ->
                val ready = line.available() / format.frameSize * format.frameSize
                val frames = line.read(pcm, 0, minOf(ready, pcm.size)) / format.frameSize
                for (frame in 0 until frames) {
                    val sum = (0 until format.channels).sumOf { values.getShort(frame * format.frameSize + it * 2).toInt() }
                    block[frame] = sum / (32_768f * format.channels)
                }
                frames
            }
        } finally {
            line.close()
        }
    }

    private fun open(format: AudioFormat): TargetDataLine? {
        val info = DataLine.Info(TargetDataLine::class.java, format)
        if (!AudioSystem.isLineSupported(info)) return null
        val line = AudioSystem.getLine(info) as TargetDataLine
        return try {
            line.also { it.open(format) }
        } catch (_: LineUnavailableException) {
            line.close()
            null
        }
    }

    private companion object {
        // Prefer the rate the voice needs, then what sound cards offer natively.
        val formats = listOf(VOICE_RATE, 48_000, 44_100).flatMap { rate ->
            listOf(1, 2).map { AudioFormat(rate.toFloat(), 16, it, true, false) }
        }
    }
}
