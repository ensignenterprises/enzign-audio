@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.PowerManager
import android.os.Process
import com.ensignenterprises.audio.AudioApplication
import com.ensignenterprises.audio.reader.kokoro.Heat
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
import java.nio.channels.FileChannel

internal fun androidNarration(application: AudioApplication): Narrator {
    val power = application.getSystemService(PowerManager::class.java)
    val studio = application.voiceStudio
    return KokoroNarrator(AndroidNarrator(application), studio.model, studio.playback) {
        when (power.currentThermalStatus) {
            in 0 until PowerManager.THERMAL_STATUS_SEVERE -> Heat.COOL
            PowerManager.THERMAL_STATUS_SEVERE -> Heat.WARM
            else -> Heat.HOT
        }
    }
}

internal fun androidVoiceStudio(application: AudioApplication): VoiceStudio {
    val assets = AndroidKokoroAssets(application.assets)
    val power = application.getSystemService(PowerManager::class.java)
    return VoiceStudio(
        KokoroModel(assets),
        streamingPlayback { AndroidSpeechOutput() },
        CustomVoiceStore(application.noBackupFilesDir.toPath().resolve("voices")),
        AndroidMicrophone(),
        assets.enrollment { power.currentThermalStatus < PowerManager.THERMAL_STATUS_CRITICAL },
    )
}

internal fun androidKokoroRuntimeAvailable(
    process64Bit: Boolean,
    abis: Array<String>,
    load: () -> Unit,
): Boolean =
    process64Bit && abis.any { it == "arm64-v8a" || it == "x86_64" } && runCatching(load).isSuccess

internal class AndroidKokoroAssets(private val assets: AssetManager) : KokoroAssets {
    override fun available(): Boolean =
        assets.list("kokoro").orEmpty().contains("model.onnx") &&
            androidKokoroRuntimeAvailable(Process.is64Bit(), Build.SUPPORTED_ABIS) {
                OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL, "reader").setTelemetry(false)
            }

    override fun open(name: String) = assets.open("kokoro/$name")

    override fun model(environment: OrtEnvironment, options: OrtSession.SessionOptions, name: String): OrtSession =
        assets.openFd("kokoro/$name").use { descriptor ->
            descriptor.createInputStream().use { stream ->
                val buffer = stream.channel.map(
                    FileChannel.MapMode.READ_ONLY, descriptor.startOffset, descriptor.length,
                )
                environment.createSession(buffer, options)
            }
        }
}

/** One track for a whole reading. */
internal class AndroidSpeechOutput : SpeechOutput {
    private val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(KOKORO_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(bufferFrames() * Float.SIZE_BYTES)
        .build()

    init {
        check(track.state == AudioTrack.STATE_INITIALIZED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            track.setStartThresholdInFrames(minOf(track.bufferSizeInFrames, SPEECH_CUSHION / 2))
        } else {
            // Without a threshold of its own, a track starts only once its buffer is full.
            track.setBufferSizeInFrames(SPEECH_CUSHION)
        }
        track.play()
    }

    private fun bufferFrames(): Int {
        val least = AudioTrack.getMinBufferSize(
            KOKORO_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT,
        ) / Float.SIZE_BYTES
        return maxOf(least, SPEECH_CUSHION * 2)
    }

    override fun write(samples: FloatArray, from: Int): Int {
        if (from == samples.size) return 0
        val written = track.write(samples, from, samples.size - from, AudioTrack.WRITE_NON_BLOCKING)
        check(written >= 0) { "The audio track stopped" }
        return written
    }

    override fun heard(): Long = track.playbackHeadPosition.toUInt().toLong()

    override fun close() {
        if (track.state == AudioTrack.STATE_INITIALIZED) {
            track.pause()
            track.flush()
        }
        track.release()
    }
}
