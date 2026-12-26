@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.PlaybackProgress
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

internal interface Narrator : Closeable {
    val reportsWords: Boolean get() = true
    val fallbackNotice: String? get() = null

    fun measuredWords(voice: String): Boolean = false

    fun resetFailures() = Unit

    suspend fun releaseModel() = Unit

    suspend fun voices(): List<String>

    suspend fun fallbackVoice(language: String?): String? = voices().firstOrNull()

    /** Reads [blocks] in order. [enter] hears of each block as it starts, and stops the reading by returning false. */
    suspend fun speakBlocks(
        voice: String,
        blocks: Sequence<NarrationBlock>,
        speed: Float,
        enter: (NarrationBlock) -> Boolean,
        onWord: (NarrationBlock, Int) -> Unit,
    ) {
        for (passage in narrationPassages(blocks)) {
            if (!speakPassage(voice, passage, speed, enter, onWord)) return
        }
    }

    /** Returns after the local engine finishes this passage. Cancellation stops speech. */
    suspend fun speak(
        voice: String,
        text: String,
        speed: Float,
        onWord: (Int) -> Unit,
    )
}

/** Returns false when [enter] stops the reading. */
internal suspend fun Narrator.speakPassage(
    voice: String,
    passage: NarrationPassage,
    speed: Float,
    enter: (NarrationBlock) -> Boolean,
    onWord: (NarrationBlock, Int) -> Unit,
): Boolean {
    var block = passage.blocks.first()
    val from = passage.startCharacter
    val wanted = enter(block)
    if (!wanted || from == null) return wanted
    for (part in speechParts(passage.text, from)) {
        speakWithEstimates(voice, passage.text.substring(part), speed) { character ->
            val place = passage.place(part.first + character)
            if (place.block !== block) {
                block = place.block
                enter(block)
            }
            onWord(block, place.character)
        }
    }
    return true
}

/** Older system voices need estimates until they emit real word boundaries. */
internal suspend fun Narrator.speakWithEstimates(
    voice: String,
    text: String,
    speed: Float,
    onWord: (Int) -> Unit,
) = coroutineScope {
    if (measuredWords(voice)) {
        speak(voice, text, speed, onWord)
        return@coroutineScope
    }
    val words = readerWords(text)
    var hasBoundary = false
    val estimate =
        launch {
            if (reportsWords) delay(650)
            for (index in 1..words.lastIndex) {
                val characters = words[index].first - words[index - 1].first
                delay((characters * 1000f / (15 * speed)).toLong())
                if (hasBoundary) break
                onWord(words[index].first)
            }
        }
    try {
        speak(voice, text, speed) { offset ->
            if (words.boundaryWord(offset) != null) hasBoundary = true
            onWord(offset)
        }
    } finally {
        estimate.cancel()
    }
}

/** A hardware Play command can restart the library while the reader is visible. */
internal suspend fun withSpeechOwner(
    player: PlaybackEngine?,
    speak: suspend () -> Unit,
): Boolean {
    if (player == null) {
        speak()
        return false
    }
    if (!player.currentProgress().showPlay) player.togglePlayback()
    check(withTimeoutOrNull(PAUSE_TIMEOUT) { player.progress.first { it.showPlay } } != null)
    return stopSpeechOnPlayback(player.progress, speak)
}

internal suspend fun stopSpeechOnPlayback(
    progress: StateFlow<PlaybackProgress>,
    speak: suspend () -> Unit,
): Boolean =
    coroutineScope {
        var interrupted = false
        val speech = launch { speak() }
        val listener =
            launch {
                progress.first { !it.showPlay }
                interrupted = true
                speech.cancel()
            }
        speech.join()
        listener.cancel()
        interrupted
    }

private const val PAUSE_TIMEOUT = 5000L
