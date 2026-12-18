package com.ensignenterprises.audio.reader.kokoro

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.reader.NarrationBlock
import com.ensignenterprises.audio.reader.Narrator
import com.ensignenterprises.audio.reader.ReaderPosition
import com.ensignenterprises.audio.reader.speakWithEstimates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer

internal class KokoroNarrator(
    private val system: Narrator,
    private val model: KokoroSynthesis,
    private val playback: KokoroPlayback,
    private val canSynthesize: () -> Boolean = { true },
) : Narrator {
    private val available by lazy { runCatching(model::voices).getOrDefault(emptyList()) }
    private val modelLock = Mutex()
    private var failed = false
    private var invalidModel = false

    override var fallbackNotice: String? by mutableStateOf(null)
        private set

    override fun measuredWords(voice: String): Boolean = KokoroVoice.isBundledLabel(voice)

    override val reportsWords get() = system.reportsWords

    override fun resetFailures() {
        failed = false
        fallbackNotice = null
    }

    override suspend fun voices(): List<String> = naturalVoices().map(KokoroVoice::label) + systemVoices()

    override suspend fun speak(
        voice: String,
        text: String,
        speed: Float,
        onWord: (Int) -> Unit,
    ) {
        if (measuredWords(voice)) {
            speakBlocks(voice, sequenceOf(NarrationBlock(ReaderPosition(), text)), speed, { true }) { _, offset ->
                onWord(offset)
            }
        } else {
            fallbackNotice = null
            system.speak(voice, text, speed, onWord)
        }
    }

    override suspend fun speakBlocks(
        voice: String,
        blocks: Sequence<NarrationBlock>,
        speed: Float,
        enter: (NarrationBlock) -> Boolean,
        onWord: (NarrationBlock, Int) -> Unit,
    ) {
        if (!measuredWords(voice)) {
            fallbackNotice = null
            system.speakBlocks(voice, blocks, speed, enter, onWord)
            return
        }
        val natural = naturalVoices().firstOrNull { it.label == voice }
        coroutineScope {
            val run = natural?.let { Reading(this, it.id, speed) }
            val iterator = blocks.iterator()
            var upcoming = iterator.nextBlock()
            try {
                while (upcoming != null) {
                    val block = upcoming
                    if (!enter(block)) break
                    upcoming = iterator.nextBlock()
                    val from = block.startCharacter
                    if (from != null) {
                        var resume: Int = from
                        val played =
                            run?.tryPlay(block, upcoming) { offset ->
                                resume = offset
                                onWord(block, offset)
                            } == true
                        if (!played) speakOffline(block, resume, speed) { onWord(block, it) }
                    }
                }
            } finally {
                run?.cancelPrefetch()
            }
        }
    }

    private suspend fun speakOffline(
        block: NarrationBlock,
        resume: Int,
        speed: Float,
        onWord: (Int) -> Unit,
    ) {
        val language =
            withContext(Dispatchers.Default) {
                nonEnglishLanguage(block.text.substring(checkNotNull(block.startCharacter)))
            }
        val offline =
            try {
                system.fallbackVoice(language)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        if (offline == null) {
            fallbackNotice = "Install an offline system voice to continue narration."
            throw IOException("An offline voice is needed")
        }
        fallbackNotice = "Using an offline system voice."
        val from = if (block.text.getOrNull(resume - 1) == '$') resume - 1 else resume
        system.speakWithEstimates(offline, block.text.substring(from), speed) { onWord(from + it) }
    }

    private suspend fun naturalVoices() = withContext(Dispatchers.IO) { available }

    private suspend fun systemVoices(): List<String> =
        try {
            system.voices()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }

    private inner class Reading(
        private val scope: CoroutineScope,
        private val voice: String,
        private val speed: Float,
    ) {
        private var style: ByteBuffer? = null
        private var pending: Deferred<Result<Chunk>>? = null
        private var played = false
        private var underruns = 0

        suspend fun tryPlay(
            block: NarrationBlock,
            following: NarrationBlock?,
            onWord: (Int) -> Unit,
        ): Boolean {
            if (failed || invalidModel) return false
            val error = runCatching { play(block, following, onWord) }.exceptionOrNull()
            when (error) {
                null -> Unit
                is CancellationException -> throw error
                is UnsupportedPronunciation -> discardPrefetch()
                is Exception, is LinkageError -> recover(error)
                else -> throw error
            }
            return error == null
        }

        private suspend fun play(
            block: NarrationBlock,
            following: NarrationBlock?,
            onWord: (Int) -> Unit,
        ) {
            val passage = Passage(block)
            var prepared = pending ?: queue(passage).also { pending = it }
            while (true) {
                underruns = if (played && !prepared.isCompleted) underruns + 1 else 0
                if (underruns >= MAX_UNDERRUNS) throw IOException("Synthesis cannot keep up")
                val chunk = prepared.await().getOrThrow()
                if (!canSynthesize()) throw UnsupportedPronunciation()
                pending =
                    if (chunk.last) {
                        following?.takeIf { it.startCharacter != null }?.let { queue(Passage(it)) }
                    } else {
                        queue(chunk.passage)
                    }
                playback.play(chunk.audio, onWord)
                played = pending != null
                if (chunk.last) return
                prepared = checkNotNull(pending)
            }
        }

        private fun queue(passage: Passage): Deferred<Result<Chunk>> =
            scope.async(Dispatchers.Default) {
                runCatching {
                    modelLock.withLock {
                        if (!canSynthesize()) throw UnsupportedPronunciation()
                        val input = passage.chunks.next()
                        model.prepare()
                        val voiceStyle = style ?: model.voice(voice).also { style = it }
                        Chunk(passage, model.render(input, voiceStyle, speed), input.offsets.contains(passage.lastWord))
                    }
                }
            }

        private suspend fun recover(error: Throwable) {
            currentCoroutineContext().ensureActive()
            failed = true
            if (error is InvalidKokoroModel) invalidModel = true
            withContext(NonCancellable) {
                discardPrefetch()
                style = null
                withContext(Dispatchers.IO) { modelLock.withLock { runCatching(model::close) } }
            }
        }

        private suspend fun discardPrefetch() {
            pending?.cancelAndJoin()
            pending = null
            played = false
            underruns = 0
        }

        fun cancelPrefetch() {
            pending?.cancel()
        }

        private inner class Passage(
            private val block: NarrationBlock,
        ) {
            val lastWord get() = block.words.last().first
            val chunks by lazy {
                val excerpt = block.text.substring(checkNotNull(block.startCharacter))
                if (nonEnglishLanguage(excerpt) != null) throw UnsupportedPronunciation()
                val pronunciation = model.pronunciation(british = voice.startsWith('b'))
                kokoroChunks(pronunciation.words(block.text, block.words, block.position.offset), model.vocabulary())
            }
        }

        private inner class Chunk(
            val passage: Passage,
            val audio: KokoroAudio,
            val last: Boolean,
        )
    }

    override suspend fun releaseModel() = modelLock.withLock { model.close() }

    override fun close() {
        try {
            model.close()
        } finally {
            system.close()
        }
    }

    private companion object {
        const val MAX_UNDERRUNS = 2

        fun Iterator<NarrationBlock>.nextBlock() = if (hasNext()) next() else null
    }
}
