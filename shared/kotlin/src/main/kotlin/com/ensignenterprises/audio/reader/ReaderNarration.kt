@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.playback.PlaybackEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class ReaderSleep(
    val label: String,
    val minutes: Long? = null,
) {
    OFF("Off"),
    FIFTEEN("15 minutes", 15),
    THIRTY("30 minutes", 30),
    CHAPTER("End of chapter"),
}

// Identity distinguishes repeated seeks to the same word.
internal class ReaderSeek(
    val bookKey: String,
    val position: ReaderPosition,
)

internal data class ReaderScroll(
    val position: ReaderPosition,
    val precedingSeek: ReaderSeek?,
)

@Suppress("TooManyFunctions")
internal class ReaderNarration(
    private val scope: CoroutineScope,
    engine: () -> Narrator,
    private val onPlay: suspend () -> Unit = {},
    private val holdSpeaker: suspend (suspend () -> Unit) -> Unit = { it() },
    savedVoice: String? = null,
    private val saveVoice: (String?) -> Unit = {},
) {
    private val engine = lazy(engine)
    private val saveLock = Mutex()
    private val speechLock = Mutex()
    private var speech: Job? = null
    private var solo: Job? = null
    private var timer: Job? = null
    private var player: PlaybackEngine? = null

    private data class DetachedSpot(
        val bookKey: String,
        val revision: Int?,
        val position: ReaderPosition,
    )

    private var detachedSpot: DetachedSpot? = null
    var latestSeek by mutableStateOf<ReaderSeek?>(null)
        private set
    private var save: (suspend (ReaderPosition) -> Unit)? = null

    private var yielded by mutableStateOf(false)
    val controlsDocument get() = document?.takeUnless { yielded }

    fun yieldControls() {
        pause()
        solo?.cancel()
        setSleepTimer(ReaderSleep.OFF)
        yielded = true
    }

    var openRequest by mutableStateOf(false)
        private set
    var sharedReading: SharedReading? = null
        private set

    fun requestBook() {
        if (document != null) openRequest = true
    }

    fun bookOpened() {
        openRequest = false
    }

    var document by mutableStateOf<ReaderDocument?>(null)
        private set
    var position by mutableStateOf<ReaderPosition?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var selectedVoice by mutableStateOf(savedVoice)
    var voice: String?
        get() = selectedVoice
        set(value) {
            if (engine.isInitialized()) engine.value.resetFailures()
            selectedVoice = value
            saveVoice(value)
        }
    val fallbackNotice get() = if (engine.isInitialized()) engine.value.fallbackNotice else null
    var speed by mutableStateOf(1f)
        private set
    var sleep by mutableStateOf(ReaderSleep.OFF)
        private set

    suspend fun voices(): List<String> = engine.value.voices()

    fun attachPlayback(playback: PlaybackEngine?) {
        if (player === playback) return
        stop()
        player = playback
    }

    fun start(
        book: ReaderDocument,
        at: ReaderPosition,
        persist: suspend (ReaderPosition) -> Unit,
        shared: SharedReading? = null,
    ) {
        if (document?.key != book.key) {
            if (document != null) stop()
            if (engine.isInitialized()) engine.value.resetFailures()
        }
        speech?.cancel()
        playing = false
        document = book
        sharedReading = shared
        save = persist
        val start = book.words.position(at)
        position = start
        latestSeek = ReaderSeek(book.key, start)
        if (detachedSpot?.bookKey == book.key) detachedSpot = null
        play()
    }

    fun play() {
        val book = document ?: return
        val at = position
        val selectedVoice = voice
        if (playing || at == null || selectedVoice == null) return
        solo?.cancel()
        failed = false
        yielded = false
        playing = true
        speech =
            scope.launch {
                try {
                    val interrupted =
                        speechLock.withLock {
                            onPlay()
                            withSpeechOwner(player) { read(book, at, selectedVoice) }
                        }
                    if (interrupted) {
                        yieldControls()
                        return@launch
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                }
                playing = false
                persist()
            }
    }

    fun pause() {
        if (!playing) return
        playing = false
        speech?.cancel()
        persist()
    }

    fun toggle() = if (playing) pause() else play()

    /** Runs [block], which records or plays a clip, with everything else quiet. False if something took over. */
    suspend fun solo(block: suspend () -> Unit): Boolean {
        pause()
        solo?.cancelAndJoin()
        var finished = false
        coroutineScope {
            solo =
                launch {
                    speechLock.withLock {
                        holdSpeaker {
                            withSpeechOwner(player) {
                                block()
                                finished = true
                            }
                        }
                    }
                }
        }
        return finished
    }

    fun stop(rememberSpot: Boolean = true) {
        pause()
        solo?.cancel()
        val key = document?.key
        val at = position
        if (key != null && at != null) {
            detachedSpot = if (rememberSpot) DetachedSpot(key, sharedReading?.revision, at) else null
        }
        timer?.cancel()
        sleep = ReaderSleep.OFF
        document = null
        sharedReading = null
        openRequest = false
        position = null
        save = null
    }

    fun updateSave(
        book: ReaderDocument,
        persist: suspend (ReaderPosition) -> Unit,
    ) {
        if (document?.key == book.key) save = persist
    }

    fun spotFor(
        book: ReaderDocument,
        shared: SharedReading? = null,
    ): ReaderPosition? {
        if (document?.key == book.key && sharedReading === shared) return position
        val spot = detachedSpot?.takeIf { it.bookKey == book.key }
        return if (spot == null || spot.revision == shared?.revision) {
            spot?.position
        } else {
            detachedSpot = null
            null
        }
    }

    fun updateWhenPaused(
        book: ReaderDocument,
        at: ReaderPosition,
    ) {
        if (!playing && document?.key == book.key) position = at
        if (detachedSpot?.bookKey == book.key) detachedSpot = null
    }

    fun stopShared() {
        if (document?.key?.startsWith("shared:") == true) stop(rememberSpot = false)
    }

    fun seek(
        at: ReaderPosition,
        play: Boolean = playing,
    ) {
        val book = document ?: return
        latestSeek = ReaderSeek(book.key, at)
        if (position != at) {
            speech?.cancel()
            playing = false
            position = at
        }
        persist()
        if (play) play()
    }

    fun skip(forward: Boolean) {
        val book = document ?: return
        val at = position ?: return
        seek(book.words.skipSentence(at, forward))
    }

    fun rate(value: Float) {
        speed = value.coerceIn(0.5f, 3f)
        if (playing) {
            speech?.cancel()
            playing = false
            play()
        }
    }

    fun setSleepTimer(value: ReaderSleep) {
        timer?.cancel()
        sleep = value
        value.minutes?.let { minutes ->
            timer =
                scope.launch {
                    delay(minutes * 60_000)
                    sleep = ReaderSleep.OFF
                    pause()
                }
        }
    }

    fun persist() {
        val write = save ?: return
        val at = position ?: return
        persist(at, write)
    }

    fun persist(
        at: ReaderPosition,
        write: suspend (ReaderPosition) -> Unit,
    ) {
        scope.launch { saveLock.withLock { write(at) } }
    }

    /** Runs [send] beyond the page that asked for it, so that closing a book doesn't stop its save. */
    fun deliver(send: suspend () -> Unit) {
        scope.launch { send() }
    }

    fun persistScroll(
        book: ReaderDocument,
        scroll: ReaderScroll,
        write: suspend (ReaderPosition) -> Unit,
    ) {
        scope.launch {
            saveLock.withLock {
                if (latestSeek === scroll.precedingSeek && (document?.key != book.key || !playing)) {
                    write(scroll.position)
                }
            }
        }
    }

    fun close() {
        stop()
        speech?.cancel()
        if (engine.isInitialized()) {
            val active = speech
            // Composition disposal also cancels its scope.
            CoroutineScope(Dispatchers.IO).launch {
                active?.join()
                speechLock.withLock { engine.value.close() }
            }
        }
    }

    private suspend fun read(
        book: ReaderDocument,
        start: ReaderPosition,
        voice: String,
    ) = coroutineScope {
        val saver =
            launch {
                while (true) {
                    delay(12_000)
                    persist()
                }
            }
        try {
            val blocks =
                generateSequence(start, book.words::nextNarrationBlock).map {
                    NarrationBlock(it, book.words.text(it.chapter, it.item), book.words.lineWidth(it.chapter))
                }
            var chapter = start.chapter
            var stoppedAtChapter = false
            engine.value.speakBlocks(voice, blocks, speed, enter = { block ->
                val next = block.position
                position = next
                if (next.chapter != chapter) {
                    chapter = next.chapter
                    if (sleep == ReaderSleep.CHAPTER) {
                        setSleepTimer(ReaderSleep.OFF)
                        stoppedAtChapter = true
                        pause()
                    } else {
                        persist()
                    }
                }
                !stoppedAtChapter
            }) { block, character ->
                block.words.boundaryWord(character)?.let {
                    val at = block.position
                    position = book.words.position(at.chapter, at.item, it)
                }
            }
            if (!stoppedAtChapter) position = position?.copy(percent = 100)
        } finally {
            saver.cancel()
        }
    }

    fun releaseModel() {
        if (engine.isInitialized()) scope.launch(Dispatchers.IO) { engine.value.releaseModel() }
    }
}
