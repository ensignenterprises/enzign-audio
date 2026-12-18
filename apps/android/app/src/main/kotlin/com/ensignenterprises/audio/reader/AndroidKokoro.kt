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
import com.ensignenterprises.audio.reader.kokoro.KOKORO_RATE
import com.ensignenterprises.audio.reader.kokoro.KokoroAssets
import com.ensignenterprises.audio.reader.kokoro.KokoroAudio
import com.ensignenterprises.audio.reader.kokoro.KokoroModel
import com.ensignenterprises.audio.reader.kokoro.KokoroNarrator
import com.ensignenterprises.audio.reader.kokoro.kokoroAudioPlayback
import kotlinx.coroutines.delay
import java.nio.channels.FileChannel

internal fun androidNarration(application: AudioApplication): Narrator {
    val power = application.getSystemService(PowerManager::class.java)
    val model = KokoroModel(AndroidKokoroAssets(application.assets))
    return KokoroNarrator(AndroidNarrator(application), model, kokoroAudioPlayback(play = ::playKokoro)) {
        power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE
    }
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

    override fun model(environment: OrtEnvironment, options: OrtSession.SessionOptions): OrtSession =
        assets.openFd("kokoro/model.onnx").use { descriptor ->
            descriptor.createInputStream().use { stream ->
                val buffer = stream.channel.map(
                    FileChannel.MapMode.READ_ONLY, descriptor.startOffset, descriptor.length,
                )
                environment.createSession(buffer, options)
            }
        }
}

private suspend fun playKokoro(audio: KokoroAudio, onWord: suspend (Int) -> Unit) {
    val format = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
        .setSampleRate(KOKORO_RATE)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()
    val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    val track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
        .setTransferMode(AudioTrack.MODE_STREAM).build()
    try {
        check(track.state == AudioTrack.STATE_INITIALIZED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            track.setStartThresholdInFrames(minOf(track.bufferSizeInFrames, audio.samples.size))
        }
        var written = 0
        var word = 0
        var lastHead = 0
        var stalled = 0
        while (true) {
            written = writeSamples(track, audio.samples, written)
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            val head = track.playbackHeadPosition
            while (word < audio.words.size && audio.words[word].sample <= head) {
                onWord(audio.words[word++].offset)
            }
            if (head >= audio.samples.size) break
            stalled = if (head == lastHead && written > head) stalled + 1 else 0
            check(stalled < 250) { "Reader audio stopped advancing" }
            lastHead = head
            delay(8)
        }
    } finally {
        if (track.state == AudioTrack.STATE_INITIALIZED) {
            track.pause()
            track.flush()
        }
        track.release()
    }
}

private fun writeSamples(track: AudioTrack, samples: FloatArray, from: Int): Int {
    if (from == samples.size) return from
    val written = track.write(samples, from, samples.size - from, AudioTrack.WRITE_NON_BLOCKING)
    check(written >= 0)
    return from + written
}
