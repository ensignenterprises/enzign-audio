@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.KokoroAssets
import com.ensignenterprises.audio.reader.kokoro.KokoroModel
import com.ensignenterprises.audio.reader.kokoro.KokoroNarrator
import com.ensignenterprises.audio.reader.kokoro.SPEECH_CUSHION
import com.ensignenterprises.audio.reader.kokoro.SpeechOutput
import com.ensignenterprises.audio.reader.kokoro.streamingPlayback
import com.ensignenterprises.audio.reader.voices.CustomVoiceStore
import com.ensignenterprises.audio.reader.voices.VoiceStudio
import com.ensignenterprises.audio.reader.voices.enrollment
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem

internal fun desktopNarration(studio: VoiceStudio): Narrator =
    KokoroNarrator(DesktopNarrator(), studio.model, studio.playback)

internal fun desktopVoiceStudio(directory: Path): VoiceStudio {
    val assets = DesktopKokoroAssets()
    return VoiceStudio(
        KokoroModel(assets), streamingPlayback { DesktopSpeechOutput() }, CustomVoiceStore(directory), DesktopMicrophone(),
        assets.enrollment(),
    )
}

internal class DesktopKokoroAssets(
    private val root: Path = System.getProperty("enzign.kokoro")?.let(Path::of)
        ?: Path.of(DesktopKokoroAssets::class.java.protectionDomain.codeSource.location.toURI())
            .resolveSibling("kokoro"),
) : KokoroAssets {
    override fun available(): Boolean = Files.isRegularFile(root.resolve("model.onnx"))
    override fun open(name: String) = Files.newInputStream(root.resolve(name))
    override fun model(environment: OrtEnvironment, options: OrtSession.SessionOptions, name: String): OrtSession =
        environment.createSession(root.resolve(name).toString(), options)
}

/** One line for a whole reading. */
private class DesktopSpeechOutput : SpeechOutput {
    private val format = AudioFormat(KOKORO_RATE.toFloat(), 16, 1, true, false)
    private val line = AudioSystem.getSourceDataLine(format)

    init {
        line.open(format, SPEECH_CUSHION * 2 * format.frameSize)
        line.start()
    }

    override fun write(samples: FloatArray, from: Int): Int {
        val count = minOf(line.available() / format.frameSize, samples.size - from)
        if (count <= 0) return 0
        val pcm = ByteBuffer.allocate(count * format.frameSize).order(ByteOrder.LITTLE_ENDIAN)
        for (index in from until from + count) {
            pcm.putShort((samples[index].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort())
        }
        return line.write(pcm.array(), 0, pcm.capacity()) / format.frameSize
    }

    override fun heard(): Long = line.longFramePosition

    override fun close() {
        if (line.isOpen) {
            line.stop()
            line.flush()
        }
        line.close()
    }
}
