@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

internal const val KOKORO_RATE = 24_000
private const val FRAME_SAMPLES = 600
private const val TARGET_PHONES = 140
private const val MAX_PHONES = 498
private const val MAX_AUDIO_SAMPLES = 45 * KOKORO_RATE

internal data class KokoroInput(
    val ids: LongArray,
    val offsets: IntArray,
)

internal data class KokoroBoundary(
    val sample: Int,
    val offset: Int,
)

internal data class KokoroAudio(
    val samples: FloatArray,
    val words: List<KokoroBoundary>,
)

internal data class KokoroOutput(
    val samples: FloatArray,
    val frames: LongArray,
)

internal fun kokoroChunks(
    words: Sequence<KokoroWord>,
    vocab: Map<Char, Long>,
): Iterator<KokoroInput> =
    sequence {
        val ids = mutableListOf(0L)
        val offsets = mutableListOf(-1)
        var opening = true

        fun chunk(): KokoroInput = KokoroInput((ids + 0L).toLongArray(), (offsets + -1).toIntArray())

        fun add(
            text: String,
            offset: Int,
        ) {
            text.forEach { phone ->
                ids.add(vocab.getValue(phone))
                offsets.add(if (phone == ' ') -1 else offset)
            }
        }

        fun clear() {
            ids.subList(1, ids.size).clear()
            offsets.subList(1, offsets.size).clear()
            opening = false
        }

        for (word in words) {
            val count = word.phones.length + word.after.length
            if (count > MAX_PHONES) throw UnsupportedPronunciation()
            if (ids.size > 1 && ids.size + count + 1 > TARGET_PHONES) {
                yield(chunk())
                clear()
            }
            if (ids.size > 1) add(" ", -1)
            add(word.phones, word.offset)
            add(word.after, -1)
            val naturalBreak = chunkBreak(word, opening)
            if (naturalBreak && ids.size >= 18) {
                yield(chunk())
                clear()
            }
        }
        if (ids.size > 1) yield(chunk())
    }.iterator()

private fun chunkBreak(
    word: KokoroWord,
    opening: Boolean,
): Boolean = word.sentenceEnd || (opening && word.after.any { it in ",;:—" })

internal fun alignKokoro(
    input: KokoroInput,
    output: KokoroOutput,
): KokoroAudio {
    val (samples, frames) = output
    require(samples.isNotEmpty() && samples.size <= MAX_AUDIO_SAMPLES && samples.all(Float::isFinite))
    require(frames.size == input.ids.size && frames.size == input.offsets.size)
    require(frames.all { it in 0..(MAX_AUDIO_SAMPLES / FRAME_SAMPLES).toLong() })
    require(frames.sum() * FRAME_SAMPLES == samples.size.toLong())
    val boundaries = mutableListOf<KokoroBoundary>()
    var cursor = 0
    for (index in frames.indices) {
        val offset = input.offsets[index]
        if (offset >= 0 && frames[index] > 0 && boundaries.lastOrNull()?.offset != offset) {
            boundaries += KokoroBoundary(cursor, offset)
        }
        cursor += frames[index].toInt() * FRAME_SAMPLES
    }
    return KokoroAudio(samples, boundaries)
}
