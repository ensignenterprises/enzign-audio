@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs

/** Enrollment runs once, off the UI thread. Only the resulting Kokoro rows are persisted. */
internal object VoiceEncoder {
    private const val RATE = 16_000
    private const val SIZE = 510 * 256
    private const val MIN_VOICED_FRAMES = 100f // Two seconds of periodic speech at 20 ms per frame.

    fun encode(
        samples: FloatArray,
        assets: KokoroAssets,
    ): ByteArray {
        checkRecording(samples)
        val env = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL, "reader")
        env.setTelemetry(false)
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(minOf(4, Runtime.getRuntime().availableProcessors()))
            options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            assets.model(env, options, "voice.onnx").use { session ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(samples), longArrayOf(samples.size.toLong())).use { pcm ->
                    session.run(mapOf("pcm" to pcm)).use(::pack)
                }
            }
        }
    }

    internal fun checkRecording(samples: FloatArray) {
        require(samples.size in 5 * RATE..30 * RATE) { "Use a recording between 5 and 30 seconds long." }
        require(samples.all { it.isFinite() }) { "This recording could not be read." }
        require(samples.any { abs(it) > 0.01f }) { "Too quiet. Move closer to the microphone and try again." }
        require(samples.count { abs(it) >= 0.999f } < samples.size / 100) {
            "The recording is distorted. Move a little farther from the microphone and try again."
        }
    }

    private fun pack(result: OrtSession.Result): ByteArray {
        val voiced = (result.get("voiced").orElseThrow() as OnnxTensor).floatBuffer.get()
        require(voiced >= MIN_VOICED_FRAMES) { "Read a little longer in a quiet room, then try again." }
        val rows = (result.get("pack").orElseThrow() as OnnxTensor).floatBuffer
        check(rows.remaining() == SIZE)
        val output = ByteBuffer.allocate(SIZE * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        repeat(SIZE) {
            val value = rows.get()
            check(value.isFinite())
            output.putFloat(value)
        }
        return output.array()
    }
}
