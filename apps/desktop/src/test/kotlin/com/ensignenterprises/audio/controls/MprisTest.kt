package com.ensignenterprises.audio.controls

import androidx.compose.runtime.snapshots.Snapshot
import com.ensignenterprises.audio.playback.DesktopPlaybackEngine
import com.ensignenterprises.audio.reader.ReaderBook
import com.ensignenterprises.audio.reader.ReaderChapter
import com.ensignenterprises.audio.reader.ReaderDocument
import com.ensignenterprises.audio.reader.ReaderNarration
import com.ensignenterprises.audio.reader.ReaderPosition
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.types.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MprisTest {
    @Test
    fun setPositionMatchesTrackAcrossBusSendersButRejectsStaleIds() {
        val requested = DBusPath(":1.43", "/org/mpris/MediaPlayer2/track/01")
        assertTrue(sameTrack(requested, DBusPath("/org/mpris/MediaPlayer2/track/01")))
        assertFalse(sameTrack(requested, DBusPath("/org/mpris/MediaPlayer2/track/02")))
    }

    @Test
    fun mprisTargetsPausedNarrationWithoutAPairedLibrary() = runBlocking {
        val book = ReaderDocument(
            ReaderBook(1, "Story", ReaderPosition(), 0),
            listOf(ReaderChapter("Chapter", listOf("First sentence. Next sentence."))),
        )
        val narration = ReaderNarration(this, { error("No speech engine needed") })
        narration.start(book, book.words.position(0, 1), persist = {})
        val test = launch {
            val controls = DesktopMediaControls(this, MutableStateFlow<DesktopPlaybackEngine?>(null), narration)
            val mpris = Mpris(controls)
            try {
                val player = "org.mpris.MediaPlayer2.Player"
                assertEquals("Paused", mpris.Get<Variant<String>>(player, "PlaybackStatus").value)
                assertEquals(false, mpris.Get<Variant<Boolean>>(player, "CanSeek").value)
                mpris.Next()
                yield()
                assertEquals(book.words.position(0, 1, 2), narration.position)
                mpris.Previous()
                yield()
                assertEquals(book.words.position(0, 1), narration.position)
                mpris.Stop()
                yield()
                Snapshot.sendApplyNotifications()
                assertEquals("Stopped", withTimeout(2000) {
                    val state = controls.state.first { it.reading == null }
                    mpris.playback(state).getValue("PlaybackStatus").value
                })
                assertNull(narration.document)
            } finally {
                coroutineContext.cancelChildren()
            }
        }
        test.join()
    }
}
