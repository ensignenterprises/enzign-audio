package com.ensignenterprises.audio.controls

import org.freedesktop.dbus.DBusPath
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MprisTest {
    @Test
    fun setPositionMatchesTrackAcrossBusSendersButRejectsStaleIds() {
        val requested = DBusPath(":1.43", "/org/mpris/MediaPlayer2/track/01")
        assertTrue(sameTrack(requested, DBusPath("/org/mpris/MediaPlayer2/track/01")))
        assertFalse(sameTrack(requested, DBusPath("/org/mpris/MediaPlayer2/track/02")))
    }
}
