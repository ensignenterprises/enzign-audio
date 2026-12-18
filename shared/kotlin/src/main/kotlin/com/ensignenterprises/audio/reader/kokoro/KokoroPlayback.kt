package com.ensignenterprises.audio.reader.kokoro

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

internal fun interface KokoroPlayback {
    suspend fun play(
        audio: KokoroAudio,
        onWord: (Int) -> Unit,
    )
}

/** Keep device I/O serial and deliver only word positions on the caller's dispatcher. */
internal fun kokoroAudioPlayback(
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    play: suspend (KokoroAudio, suspend (Int) -> Unit) -> Unit,
): KokoroPlayback =
    KokoroPlayback { audio, onWord ->
        val caller = currentCoroutineContext().minusKey(Job)
        withContext(dispatcher) {
            play(audio) { offset -> withContext(caller) { onWord(offset) } }
        }
    }
