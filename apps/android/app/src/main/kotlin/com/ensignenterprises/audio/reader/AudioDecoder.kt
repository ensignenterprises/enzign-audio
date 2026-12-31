@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import android.content.ContentResolver
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.ensignenterprises.audio.reader.voices.DAMAGED_AUDIO
import com.ensignenterprises.audio.reader.voices.MAX_CLIP_SECONDS
import com.ensignenterprises.audio.reader.voices.PcmClip
import com.ensignenterprises.audio.reader.voices.PcmFormat
import com.ensignenterprises.audio.reader.voices.VoiceClip
import com.ensignenterprises.audio.reader.voices.VoiceProblem
import com.ensignenterprises.audio.reader.voices.readWav
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.ByteOrder

/** Reads the start of an audio file into memory: WAV directly, M4A and the rest with the phone's decoders. */
internal fun readAudio(resolver: ContentResolver, uri: Uri): VoiceClip {
    val wav = resolver.open(uri).use { input ->
        val header = ByteArray(4)
        var filled = 0
        while (filled < header.size) {
            val got = input.read(header, filled, header.size - filled)
            if (got < 0) break
            filled += got
        }
        header.decodeToString() == "RIFF"
    }
    return if (wav) resolver.open(uri).use(::readWav) else decodeFile(resolver, uri)
}

private fun ContentResolver.open(uri: Uri): InputStream = openInputStream(uri) ?: throw FileNotFoundException()

private fun decodeFile(resolver: ContentResolver, uri: Uri): VoiceClip {
    val extractor = MediaExtractor()
    try {
        resolver.openAssetFileDescriptor(uri, "r")?.use(extractor::setDataSource) ?: throw FileNotFoundException()
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
        } ?: throw VoiceProblem("That file has no audio. Choose an M4A or WAV recording.")
        extractor.selectTrack(track)
        return decode(extractor, extractor.getTrackFormat(track))
    } finally {
        extractor.release()
    }
}

private fun decode(extractor: MediaExtractor, format: MediaFormat): VoiceClip {
    val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
    try {
        codec.configure(format, null, null, 0)
        codec.start()
        return TrackDecoder(extractor, codec).read()
    } catch (_: MediaCodec.CodecException) {
        throw VoiceProblem(DAMAGED_AUDIO)
    } finally {
        codec.release()
    }
}

/** Tells when a track has played past the limit. Its first timestamp can be anything. */
internal class ImportLimit {
    private var first: Long? = null

    fun passed(micros: Long): Boolean {
        val start = first ?: micros.also { first = it }
        // A little past the limit is enough to know there was more.
        return micros - start > (MAX_CLIP_SECONDS + 2) * 1_000_000L
    }
}

private class TrackDecoder(private val extractor: MediaExtractor, private val codec: MediaCodec) {
    private val info = MediaCodec.BufferInfo()
    private val limit = ImportLimit()
    private var fed = false
    private var format: PcmFormat? = null
    private var clip: PcmClip? = null

    fun read(): VoiceClip {
        var idle = 0
        while (true) {
            // The file is untrusted, so neither a stalled decoder nor closing the screen may leave this running.
            if (Thread.interrupted()) throw InterruptedException()
            if (!fed) feed()
            val index = codec.dequeueOutputBuffer(info, POLL_MICROS)
            idle = if (index >= 0) 0 else idle + 1
            val overflow = index >= 0 && take(index)
            val ended = index >= 0 && info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (overflow || ended || idle > MAX_IDLE_POLLS) {
                return clip?.takeIf { overflow || ended }?.finish(overflow) ?: throw VoiceProblem(DAMAGED_AUDIO)
            }
        }
    }

    private fun feed() {
        val index = codec.dequeueInputBuffer(POLL_MICROS)
        if (index < 0) return
        val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(index)), 0)
        fed = size < 0 || limit.passed(extractor.sampleTime)
        if (fed) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        } else {
            codec.queueInputBuffer(index, 0, size, maxOf(0, extractor.sampleTime), 0)
            extractor.advance()
        }
    }

    /** Returns true once there is more audio than a voice can use. */
    private fun take(index: Int): Boolean {
        try {
            if (info.size == 0) return false
            val current = pcmFormat(codec.getOutputFormat(index))
            if (format != null && format != current) throw VoiceProblem(DAMAGED_AUDIO)
            format = current
            val target = clip ?: PcmClip(current).also { clip = it }
            val samples = checkNotNull(codec.getOutputBuffer(index)).order(ByteOrder.nativeOrder())
            val frames = info.size / current.frameBytes
            return target.add(samples, info.offset, frames) < frames
        } finally {
            codec.releaseOutputBuffer(index, false)
        }
    }

    private fun pcmFormat(output: MediaFormat): PcmFormat {
        val encoding = output.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        val floating = encoding == AudioFormat.ENCODING_PCM_FLOAT
        val pcm = PcmFormat(
            floating,
            output.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
            output.getInteger(MediaFormat.KEY_SAMPLE_RATE),
            if (floating) 4 else 2,
        )
        val known = floating || encoding == AudioFormat.ENCODING_PCM_16BIT
        if (!known || !pcm.supported) {
            throw VoiceProblem("This kind of audio isn’t supported. Choose an M4A or WAV recording.")
        }
        return pcm
    }
}

private const val POLL_MICROS = 10_000L
private const val MAX_IDLE_POLLS = 500
