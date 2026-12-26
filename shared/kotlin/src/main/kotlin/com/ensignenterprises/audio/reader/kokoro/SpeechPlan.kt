@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.kokoro

import kotlin.math.abs
import kotlin.math.min

// Lengths are in model tokens, about 17 to a second of speech. The voices sound best at 100 to 200, sound flat
// below 20 and rush above 400.
private const val FULL = 180
private const val LONGEST = 280
private const val SHORT = 60
private const val FIRST = 110
private const val LEAST = 35

/** Words that the model speaks in one go. */
internal typealias SpeechPiece = List<SpeechWord>

/**
 * Groups words so that the voice never stops inside a phrase. Sentences stay whole and short ones share a piece.
 * Only a very long sentence is divided, at the punctuation nearest its middle.
 *
 * The first pieces are short and grow, because each has to be ready before the one in front of it ends. A chapter
 * often starts with two words and then a very long sentence.
 */
internal fun speechPlan(words: Sequence<SpeechWord>): Sequence<SpeechPiece> =
    sequence {
        var piece = emptyList<SpeechWord>()
        var planned = 0
        for (sentence in sentences(words)) {
            if (piece.isNotEmpty() && (planned == 0 || !fits(piece, sentence, allowed(planned)))) {
                yield(piece)
                planned += cost(piece)
                piece = emptyList()
            }
            var left = sentence
            while (piece.isEmpty() && allowed(planned) < LONGEST && cost(left) > allowed(planned)) {
                val clause = firstClause(left, allowed(planned)) ?: break
                yield(clause)
                planned += cost(clause)
                left = left.drop(clause.size)
            }
            if (cost(left) > LONGEST) {
                yieldAll(divide(left))
                planned += cost(left)
            } else {
                piece = piece + left
            }
        }
        if (piece.isNotEmpty()) yield(piece)
    }

/** How long the next piece may be while little speech is ready. */
private fun allowed(planned: Int): Int = if (planned == 0) FIRST else (planned * 3 / 2).coerceIn(SHORT, LONGEST)

private fun cost(word: SpeechWord): Int = word.sounds.length + if (word.glued) 0 else 1

private fun cost(words: List<SpeechWord>): Int = words.sumOf(::cost)

private fun sentences(words: Sequence<SpeechWord>): Sequence<SpeechPiece> =
    sequence {
        var sentence = mutableListOf<SpeechWord>()
        for (word in words) {
            sentence += word
            if (word.rest >= Rest.SENTENCE) {
                yield(sentence)
                sentence = mutableListOf()
            }
        }
        if (sentence.isNotEmpty()) yield(sentence)
    }

private fun fits(
    piece: SpeechPiece,
    sentence: SpeechPiece,
    full: Int,
): Boolean {
    val length = cost(piece)
    val rest = piece.last().rest
    val together = length + cost(sentence) <= min(full, FULL)
    return together && rest != Rest.HEADING && (rest != Rest.PARAGRAPH || length < SHORT)
}

/** As much of a sentence as [most] allows, up to a mark, or the first part that ends with one. */
private fun firstClause(
    sentence: SpeechPiece,
    most: Int,
): SpeechPiece? {
    val total = cost(sentence)
    var length = 0
    var best = 0
    for (at in 1 until sentence.size) {
        length += cost(sentence[at - 1])
        // The rest has to be worth a piece of its own.
        val ends = sentence[at - 1].rest >= Rest.CLAUSE && length >= LEAST && total - length >= LEAST
        if (ends && length <= if (best == 0) LONGEST else most) best = at
    }
    return sentence.take(best).takeIf { best > 0 }
}

private fun divide(sentence: SpeechPiece): List<SpeechPiece> {
    val total = cost(sentence)
    if (total <= LONGEST || sentence.size < 2) return listOf(sentence)
    var before = 0
    var best = sentence.size / 2
    var lowest = Int.MAX_VALUE
    for (at in 1 until sentence.size) {
        before += cost(sentence[at - 1])
        if (sentence[at].glued || before < LEAST || total - before < LEAST) continue
        val awkwardness = abs(before - total / 2) + breakCost(sentence[at - 1], sentence[at])
        if (awkwardness < lowest) {
            lowest = awkwardness
            best = at
        }
    }
    return divide(sentence.take(best)) + divide(sentence.drop(best))
}

private fun breakCost(
    left: SpeechWord,
    right: SpeechWord,
): Int =
    when {
        left.after.any { it in ";:—" } -> 0
        left.rest > Rest.NONE -> 25
        right.joiner -> 120
        else -> 200
    }

/** The model's input for a piece, with where each word's sounds begin and end in it. */
internal class SpeechTokens(
    val ids: LongArray,
    val spans: List<IntRange>,
)

internal fun speechTokens(
    piece: SpeechPiece,
    vocabulary: Map<Char, Long>,
): SpeechTokens {
    val ids = mutableListOf(0L)

    fun add(sounds: String) = sounds.forEach { sound -> vocabulary[sound]?.let(ids::add) }
    val spans =
        piece.map { word ->
            if (ids.size > 1 && !word.glued && word.sounds.isNotEmpty()) add(" ")
            add(word.lead)
            val start = ids.size
            add(word.phones)
            val end = ids.size
            add(word.after)
            start until end
        }
    return SpeechTokens((ids + 0L).toLongArray(), spans)
}
