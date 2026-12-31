@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.voices

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Reads the first [MAX_CLIP_SECONDS] of a WAV file. The header is untrusted: nothing is
 * allocated or skipped beyond fixed limits, whatever sizes it claims.
 */
internal fun readWav(input: InputStream): VoiceClip =
    try {
        WavReader(input.buffered()).read()
    } catch (_: EOFException) {
        throw VoiceProblem(DAMAGED_AUDIO)
    }

private class WavReader(
    private val input: InputStream,
) {
    fun read(): VoiceClip {
        val riff = tag() == "RIFF"
        size()
        if (!riff || tag() != "WAVE") throw VoiceProblem(NOT_WAV)
        var format: PcmFormat? = null
        var skippable = MAX_SKIPPED
        while (true) {
            // Damage of any kind ends as the EOFException a cut-off file gives; readWav explains it.
            val name = tag()
            val size = size()
            if (name == "data" && format != null) return samples(format, size)
            skippable -= size + CHUNK_HEADER
            val misplaced = name == "data" || (name == "fmt " && size !in 16..1024)
            if (misplaced || skippable < 0) throw EOFException()
            if (name == "fmt ") {
                format = format(exactly(size.toInt()))
                skip(size % 2)
            } else {
                skip(size + size % 2)
            }
        }
    }

    private fun format(header: ByteBuffer): PcmFormat {
        val declared = header.getShort(0).toInt() and 0xFFFF
        val extended = declared == EXTENSIBLE && header.limit() >= 40
        val code = if (extended) header.getShort(24).toInt() and 0xFFFF else declared
        val bits = header.getShort(14).toInt()
        val format = PcmFormat(code == FLOAT, header.getShort(2).toInt(), header.getInt(4), bits / 8)
        val known = (code == PCM || code == FLOAT) && bits % 8 == 0 && format.supported
        if (!known || header.getShort(12).toInt() != format.frameBytes) {
            throw VoiceProblem("This kind of WAV isn’t supported. Export it as 16-bit PCM and try again.")
        }
        return format
    }

    private fun samples(
        format: PcmFormat,
        size: Long,
    ): VoiceClip {
        // Recorders that stream leave the size unset. Read those to the end of the file.
        val endless = size == 0L || size == UNKNOWN_SIZE
        val frames = if (endless) Long.MAX_VALUE else size / format.frameBytes
        val clip = PcmClip(format, frames)
        val block = ByteArray(BLOCK_FRAMES * format.frameBytes)
        val values = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        while (clip.space > 0) {
            val wanted = min(BLOCK_FRAMES, clip.space)
            val got = fill(block, wanted * format.frameBytes) / format.frameBytes
            clip.add(values, 0, got)
            if (got < wanted) return clip.finish(shortened = false)
        }
        val more = if (endless) input.read() >= 0 else frames > MAX_CLIP_SECONDS.toLong() * format.rate
        return clip.finish(more)
    }

    private fun tag() = String(exactly(4).array(), Charsets.ISO_8859_1)

    private fun size() = exactly(4).getInt(0).toLong() and 0xFFFF_FFFFL

    private fun exactly(count: Int): ByteBuffer {
        val bytes = ByteArray(count)
        if (fill(bytes, count) < count) throw EOFException()
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun fill(
        bytes: ByteArray,
        count: Int,
    ): Int {
        var filled = 0
        while (filled < count) {
            val got = input.read(bytes, filled, count - filled)
            if (got < 0) break
            filled += got
        }
        return filled
    }

    private fun skip(count: Long) {
        val scrap = ByteArray(8_192)
        var left = count
        while (left > 0) {
            val got = input.read(scrap, 0, min(left, scrap.size.toLong()).toInt())
            if (got < 0) throw EOFException()
            left -= got
        }
    }
}

private const val PCM = 1
private const val FLOAT = 3
private const val EXTENSIBLE = 0xFFFE
private const val UNKNOWN_SIZE = 0xFFFF_FFFFL
private const val CHUNK_HEADER = 8
private const val MAX_SKIPPED = 16L * 1024 * 1024
private const val BLOCK_FRAMES = 4_096
private const val NOT_WAV = "That isn’t a WAV file. Choose a WAV recording."
