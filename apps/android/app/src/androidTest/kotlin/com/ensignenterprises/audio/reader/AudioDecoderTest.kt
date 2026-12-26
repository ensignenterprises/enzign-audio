package com.ensignenterprises.audio.reader

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.reader.voices.MAX_CLIP_SECONDS
import com.ensignenterprises.audio.reader.voices.VOICE_RATE
import com.ensignenterprises.audio.reader.voices.VoiceClip
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioDecoderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File.createTempFile("tone", ".m4a", context.cacheDir)

    @After
    fun remove() {
        file.delete()
    }

    @Test
    fun anM4aBecomesMonoSpeechAtTheVoiceRate() {
        writeTone(seconds = 6)
        val clip = read()
        assertFalse(clip.shortened)
        // AAC pads the start and end with up to a few frames.
        assertEquals(6f, clip.samples.size.toFloat() / VOICE_RATE, 0.2f)
        val middle = clip.samples.copyOfRange(VOICE_RATE, 5 * VOICE_RATE)
        assertEquals(0.5f, middle.maxOf { abs(it) }, 0.1f)
        val rises = (1 until middle.size).count { middle[it - 1] < 0 && middle[it] >= 0 }
        assertEquals(440f, rises / 4f, 5f)
    }

    @Test
    fun aLongM4aStopsAtTheLimit() {
        writeTone(seconds = MAX_CLIP_SECONDS + 10)
        val clip = read()
        assertTrue(clip.shortened)
        assertEquals(MAX_CLIP_SECONDS * VOICE_RATE, clip.samples.size)
    }

    @Test
    fun aDamagedFileFailsInsteadOfHanging() {
        writeTone(seconds = 6)
        file.writeBytes(file.readBytes().copyOf(2_000))
        assertTrue(runCatching { read() }.isFailure)
    }

    private fun read(): VoiceClip = readAudio(context.contentResolver, Uri.fromFile(file))

    private fun writeTone(seconds: Int) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val total = seconds * RATE
        var frame = 0
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        try {
            do {
                if (frame < total) frame += feedTone(codec, frame, total)
            } while (!drain(codec, muxer))
            muxer.stop()
        } finally {
            codec.release()
            muxer.release()
        }
    }

    /** Queues the next stretch of the tone and returns how many frames it held. */
    private fun feedTone(
        codec: MediaCodec,
        from: Int,
        total: Int,
    ): Int {
        val index = codec.dequeueInputBuffer(10_000)
        if (index < 0) return 0
        val pcm = checkNotNull(codec.getInputBuffer(index)).order(ByteOrder.nativeOrder())
        val count = minOf(pcm.remaining() / 4, total - from)
        repeat(count) {
            val value = (16_384 * sin(2 * PI * 440 * (from + it) / RATE)).toInt().toShort()
            pcm.putShort(value).putShort(value)
        }
        val flags = if (from + count == total) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
        codec.queueInputBuffer(index, 0, count * 4, from * 1_000_000L / RATE, flags)
        return count
    }

    private fun drain(
        codec: MediaCodec,
        muxer: MediaMuxer,
    ): Boolean {
        val info = MediaCodec.BufferInfo()
        val index = codec.dequeueOutputBuffer(info, 10_000)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            muxer.addTrack(codec.outputFormat)
            muxer.start()
        }
        if (index < 0) return false
        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        if (!config && info.size > 0) muxer.writeSampleData(0, checkNotNull(codec.getOutputBuffer(index)), info)
        codec.releaseOutputBuffer(index, false)
        return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
    }

    private companion object {
        const val RATE = 44_100
    }
}
