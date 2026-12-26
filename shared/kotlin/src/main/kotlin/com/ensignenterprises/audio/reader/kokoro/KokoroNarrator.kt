package com.ensignenterprises.audio.reader.kokoro

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.reader.NarrationBlock
import com.ensignenterprises.audio.reader.NarrationPassage
import com.ensignenterprises.audio.reader.Narrator
import com.ensignenterprises.audio.reader.ReaderPosition
import com.ensignenterprises.audio.reader.narrationPassages
import com.ensignenterprises.audio.reader.speakPassage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer

/** The model speaks about 200 words a minute, which is hurried for a book. At 1x we ask for a calmer voice. */
internal const val BOOK_PACE = 0.9f

internal class NoOfflineVoice : IOException("An offline voice is needed")

/** Thrown when there is no model to synthesize with. */
internal class NoKokoroModel : Exception()

internal class KokoroNarrator(
    private val system: Narrator,
    private val model: KokoroSynthesis,
    private val playback: SpeechPlayback,
    private val heat: () -> Heat = { Heat.COOL },
) : Narrator {
    private val available get() = runCatching(model::voices).getOrDefault(emptyList())
    private val modelLock = Mutex()
    private var failed = false
    private var invalidModel = false

    override var fallbackNotice: String? by mutableStateOf(null)
        private set

    override fun measuredWords(voice: String) = KokoroVoice.isBundledLabel(voice) || KokoroVoice.isCustom(voice)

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
        val script = SpeechScript(narrationPassages(blocks).iterator(), enter, onWord)
        val natural = naturalVoices().firstOrNull { it.label == voice }
        val reader = SystemReader(speed, enter, onWord)
        val able = natural != null && !failed && !invalidModel
        if (able) fallbackNotice = null
        val finished = able && coroutineScope { Reading(this, script, natural.id, speed, reader).run() }
        if (!finished) reader.readAll(script.rest())
    }

    /** Reads what the natural voice can't. */
    private inner class SystemReader(
        private val speed: Float,
        private val enter: (NarrationBlock) -> Boolean,
        private val onWord: (NarrationBlock, Int) -> Unit,
    ) {
        suspend fun readAll(passages: Sequence<NarrationPassage>) {
            for (passage in passages) {
                if (!read(passage, passage.language())) break
            }
        }

        /** Returns false when the listener wanted to stop. */
        suspend fun read(
            passage: NarrationPassage,
            language: String?,
        ): Boolean {
            if (passage.startCharacter == null) return enter(passage.blocks.first())
            val voice = offlineVoice(language) ?: offlineVoice(null)?.takeUnless { needsItsOwnVoice(passage.unread) }
            if (voice == null) {
                fallbackNotice = "Install an offline system voice to continue narration."
                throw NoOfflineVoice()
            }
            fallbackNotice = "Using an offline system voice."
            return system.speakPassage(voice, passage, speed, enter, onWord)
        }

        suspend fun hasVoice(language: String) = offlineVoice(language) != null

        private suspend fun offlineVoice(language: String?): String? =
            try {
                system.fallbackVoice(language)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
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
        scope: CoroutineScope,
        private val script: SpeechScript,
        private val voice: String,
        private val speed: Float,
        private val reader: SystemReader,
    ) {
        private var style: ByteBuffer? = null
        private val pronunciation by lazy { model.pronunciation(british = voice.startsWith('b')) }
        private val queue = SpeechQueue(scope, script, heat, reader::hasVoice, { pronunciation.words(it) }, ::render)

        /** Returns false when a system voice has to continue. */
        suspend fun run(): Boolean {
            val error = runCatching { play() }.exceptionOrNull()
            queue.cancel()
            model.interrupt()
            when (error) {
                null, is CancellationException -> Unit
                is SpeechTooHot, is NoOfflineVoice -> queue.stop()
                is Exception, is LinkageError -> recover(error)
            }
            val handsOver = error is Exception && error !is CancellationException && error !is NoOfflineVoice
            if (error != null && !handsOver && error !is LinkageError) throw error
            return error == null
        }

        private suspend fun play() {
            var wanted = true
            while (true) {
                playback.play(queue) { word -> script.reach(word.offset).also { wanted = it } }
                val foreign = queue.foreign ?: break
                if (!wanted || !reader.read(foreign.passage, foreign.language)) return
                fallbackNotice = null
                script.skip(foreign.start)
                queue.resume()
            }
            if (wanted) script.finish()
        }

        private suspend fun render(piece: SpeechPiece): PacedSpeech =
            modelLock.withLock {
                val tokens = speechTokens(piece, model.vocabulary())
                if (tokens.spans.all(IntRange::isEmpty)) return PacedSpeech(FloatArray(0), emptyList())
                model.prepare()
                currentCoroutineContext().ensureActive()
                val sound = style ?: model.voice(voice).also { style = it }
                paceSpeech(model.render(tokens.ids, sound, speed * BOOK_PACE), piece, tokens, speed)
            }

        private suspend fun recover(error: Throwable) {
            currentCoroutineContext().ensureActive()
            failed = true
            if (error is InvalidKokoroModel) invalidModel = true
            withContext(NonCancellable) {
                queue.stop()
                withContext(Dispatchers.IO) { modelLock.withLock { runCatching(model::close) } }
            }
        }
    }

    override suspend fun releaseModel() = modelLock.withLock { model.close() }

    override fun close() {
        try {
            model.close()
        } finally {
            system.close()
        }
    }
}
