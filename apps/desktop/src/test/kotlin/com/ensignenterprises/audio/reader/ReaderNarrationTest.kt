package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.NoTunnels
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.SyntheticHttpsServer
import com.ensignenterprises.audio.platform.DesktopPreferences
import com.ensignenterprises.audio.playback.DesktopPlaybackEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderNarrationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val book = ReaderDocument(
        ReaderBook(1, "Story", ReaderPosition(), 0),
        listOf(ReaderChapter("Chapter", listOf("First sentence. Next sentence."))),
    )

    @Test
    fun musicTakesTheControlsAndReaderCanResumeAtTheSameWord() = runBlocking {
        val speech = WaitingNarrator()
        val narration = ReaderNarration(this, { speech })
        val at = book.words.position(0, 1, 2)
        narration.voice = "Offline"
        narration.start(book, at, persist = {})
        withTimeout(2000) { speech.started.await() }
        narration.yieldControls()
        withTimeout(2000) { speech.cancelled.await() }
        assertFalse(narration.playing)
        assertNull(narration.controlsDocument)
        assertEquals(at, narration.position)
        narration.play()
        assertEquals(book, narration.controlsDocument)
        assertEquals(at, narration.position)
        narration.close()
    }

    @Test
    fun mediaSeekSupersedesBothQueuedAndDisposalScrollSaves() = runBlocking {
        val speech = WaitingNarrator()
        val narration = ReaderNarration(this, { speech })
        val saves = mutableListOf<ReaderPosition>()
        val initial = book.words.position(0, 1)
        val persist: suspend (ReaderPosition) -> Unit = { saves.add(it) }
        narration.voice = "Offline"
        narration.start(book, initial, persist)
        withTimeout(2000) { speech.started.await() }
        narration.pause()
        val scrolled = book.words.position(0, 1, 1)
        val pending = ReaderScroll(scrolled, narration.latestSeek)
        narration.updateWhenPaused(book, scrolled)
        narration.persistScroll(book, pending, persist)
        narration.skip(forward = true)
        val sought = book.words.position(0, 1, 2)
        narration.persistScroll(book, pending, persist)
        yield()
        assertEquals(sought, narration.position)
        assertEquals(listOf(initial, sought), saves)

        val nextScroll = ReaderScroll(book.words.position(0, 1, 3), narration.latestSeek)
        narration.updateWhenPaused(book, nextScroll.position)
        narration.persistScroll(book, nextScroll, persist)
        yield()
        assertEquals(nextScroll.position, saves.last())
        narration.close()
    }

    @Test
    fun attachingPairedPlayerStopsSpeechThatStartedUnpaired() = runBlocking {
        val speech = WaitingNarrator()
        val narration = ReaderNarration(this, { speech })
        val initial = book.words.position(0, 1)
        narration.voice = "Offline"
        narration.start(book, initial, persist = {})
        withTimeout(2000) { speech.started.await() }
        try {
            SyntheticHttpsServer().use { server ->
                DeviceConnection(PairingRecord(lan = server.record), NoTunnels) {}.use { connection ->
                    val preferences = DesktopPreferences(folder.root.toPath().resolve("playback.properties"))
                    DesktopPlaybackEngine(connection, preferences).use { playback ->
                        narration.attachPlayback(playback)
                        withTimeout(2000) { speech.cancelled.await() }
                        assertFalse(narration.playing)
                        assertNull(narration.document)
                        assertEquals(initial, narration.spotFor(book))
                    }
                }
            }
        } finally {
            narration.close()
        }
    }
}

internal class WaitingNarrator : Narrator {
    val started = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()

    override suspend fun voices() = listOf("Offline")

    override suspend fun speak(voice: String, text: String, speed: Float, onWord: (Int) -> Unit) {
        started.complete(Unit)
        try {
            awaitCancellation()
        } finally {
            cancelled.complete(Unit)
        }
    }

    override fun close() = Unit
}
