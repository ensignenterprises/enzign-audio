package com.ensignenterprises.audio.reader.voices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class WavReaderTest {
    @Test
    fun everySupportedEncodingBecomesTheSameMonoSpeech() {
        for ((code, bits) in listOf(1 to 8, 1 to 16, 1 to 24, 1 to 32, 3 to 32, 3 to 64)) {
            val clip = readWav(wav(tone(48_000, 6), rate = 48_000, channels = 2, code = code, bits = bits).inputStream())
            assertEquals("$bits-bit", 6 * VOICE_RATE, clip.samples.size)
            assertFalse(clip.shortened)
            val expected = tone(VOICE_RATE, 6)
            for (index in 1_000 until 20_000) assertEquals("$bits-bit", expected[index], clip.samples[index], 0.02f)
        }
    }

    @Test
    fun unrelatedChunksAndExtensibleHeadersAreAccepted() {
        val file = wav(tone(VOICE_RATE, 6), extensible = true, extra = chunk("LIST", ByteArray(35)))
        assertEquals(6 * VOICE_RATE, readWav(file.inputStream()).samples.size)
    }

    @Test
    fun longAndUnsizedRecordingsStopAtTheLimit() {
        val file = wav(tone(VOICE_RATE, MAX_CLIP_SECONDS + 3))
        for (size in listOf(null, 0, -1)) {
            val bytes = file.copyOf()
            if (size != null) ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(40, size)
            val clip = readWav(bytes.inputStream())
            assertEquals(MAX_CLIP_SECONDS * VOICE_RATE, clip.samples.size)
            assertTrue(clip.shortened)
        }
    }

    @Test
    fun hugeClaimedSizeStillReadsOnlyWhatIsThere() {
        val bytes = wav(tone(VOICE_RATE, 6))
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(40, Int.MAX_VALUE)
        assertEquals(6 * VOICE_RATE, readWav(bytes.inputStream()).samples.size)
    }

    @Test
    fun malformedFilesAreRefusedWithAMessage() {
        val good = wav(tone(VOICE_RATE, 1))
        fun changed(change: ByteBuffer.() -> Unit) =
            good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).change() }
        val bad = listOf(
            byteArrayOf(),
            "not audio at all".toByteArray(),
            good.copyOf(20),
            changed { putInt(16, Int.MAX_VALUE) },
            changed { putShort(20, 85) },
            changed { putShort(22, 0) },
            changed { putInt(24, 0) },
            changed { putInt(24, Int.MAX_VALUE) },
            changed { putShort(32, 7) },
            good.copyOf(12) + good.copyOfRange(36, good.size),
            good.copyOf(12) + "junk".toByteArray() + byteArrayOf(-1, -1, -1, 127),
            wav(FloatArray(100) { Float.NaN }, code = 3, bits = 32),
        )
        bad.forEach { file ->
            val problem = assertThrows(VoiceProblem::class.java) { readWav(file.inputStream()) }
            assertTrue(problem.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun loweringTheRateRemovesWhatWouldAlias() {
        val high = FloatArray(48_000) { sin(2 * PI * 12_000 * it / 48_000).toFloat() }
        val converted = resample(high, 48_000, VOICE_RATE)
        assertEquals(VOICE_RATE, converted.size)
        assertTrue(converted.drop(200).dropLast(200).all { abs(it) < 0.01f })
    }
}

internal fun tone(rate: Int, seconds: Int) =
    FloatArray(rate * seconds) { (0.5 * sin(2 * PI * 440 * it / rate)).toFloat() }

private fun chunk(name: String, body: ByteArray): ByteArray =
    ByteBuffer.allocate(8 + body.size + body.size % 2).order(ByteOrder.LITTLE_ENDIAN)
        .put(name.toByteArray()).putInt(body.size).put(body).array()

@Suppress("LongParameterList")
internal fun wav(
    mono: FloatArray, rate: Int = VOICE_RATE, channels: Int = 1, code: Int = 1, bits: Int = 16,
    extensible: Boolean = false, extra: ByteArray = byteArrayOf(),
): ByteArray {
    val frame = channels * bits / 8
    val header = ByteBuffer.allocate(if (extensible) 40 else 16).order(ByteOrder.LITTLE_ENDIAN)
        .putShort((if (extensible) 0xFFFE else code).toShort()).putShort(channels.toShort())
        .putInt(rate).putInt(rate * frame).putShort(frame.toShort()).putShort(bits.toShort())
    if (extensible) header.putShort(22).putShort(bits.toShort()).putInt(0).putShort(code.toShort())
    val data = ByteBuffer.allocate(mono.size * frame).order(ByteOrder.LITTLE_ENDIAN)
    for (value in mono) repeat(channels) {
        when {
            code == 3 && bits == 64 -> data.putDouble(value.toDouble())
            code == 3 -> data.putFloat(value)
            bits == 8 -> data.put((value * 127 + 128).toInt().toByte())
            bits == 16 -> data.putShort((value * 32_767).toInt().toShort())
            bits == 24 -> (value * 8_388_607).toInt().let { data.putShort(it.toShort()).put((it shr 16).toByte()) }
            else -> data.putInt((value * 2_147_483_000.0).toInt())
        }
    }
    val body = "WAVE".toByteArray() + chunk("fmt ", header.array()) + extra + chunk("data", data.array())
    return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(body.size).array() + body
}
