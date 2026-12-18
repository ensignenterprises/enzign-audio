@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.KokoroAssets
import com.ensignenterprises.audio.reader.kokoro.KokoroAudio
import com.ensignenterprises.audio.reader.kokoro.KokoroModel
import com.ensignenterprises.audio.reader.kokoro.KokoroNarrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem

internal fun desktopNarration(): Narrator =
    KokoroNarrator(DesktopNarrator(), KokoroModel(DesktopKokoroAssets()), ::playKokoro)

internal class DesktopKokoroAssets(
    private val root: Path = System.getProperty("enzign.kokoro")?.let(Path::of)
        ?: Path.of(DesktopKokoroAssets::class.java.protectionDomain.codeSource.location.toURI())
            .resolveSibling("kokoro"),
) : KokoroAssets {
    override fun available(): Boolean = Files.isRegularFile(root.resolve("model.onnx"))
    override fun open(name: String) = Files.newInputStream(root.resolve(name))
    override fun model(environment: OrtEnvironment, options: OrtSession.SessionOptions): OrtSession =
        environment.createSession(root.resolve("model.onnx").toString(), options)
}

private suspend fun playKokoro(audio: KokoroAudio, onWord: (Int) -> Unit) {
    val format = AudioFormat(KOKORO_RATE.toFloat(), 16, 1, true, false)
    val pcm = withContext(Dispatchers.IO) {
        ByteBuffer.allocate(audio.samples.size * format.frameSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            audio.samples.forEach { putShort((it.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()) }
        }.array()
    }
    val line = AudioSystem.getSourceDataLine(format)
    try {
        line.open(format, KOKORO_RATE * format.frameSize / 10)
        line.start()
        var written = 0
        var word = 0
        var lastHead = 0L
        var stalled = 0
        while (true) {
            val count = minOf(line.available(), pcm.size - written)
            if (count > 0) written += line.write(pcm, written, count)
            val head = line.longFramePosition
            while (word < audio.words.size && audio.words[word].sample <= head) {
                onWord(audio.words[word++].offset)
            }
            if (head >= audio.samples.size) break
            stalled = if (head == lastHead) stalled + 1 else 0
            check(stalled < 250) { "Reader audio stopped advancing" }
            lastHead = head
            delay(8)
        }
    } finally {
        if (line.isOpen) {
            line.stop()
            line.flush()
        }
        line.close()
    }
}
