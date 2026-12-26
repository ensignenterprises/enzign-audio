package com.ensignenterprises.audio.applemusic

import android.content.Intent

/** MusicKit as the tests need it: records what it was asked to do. */
internal class FakeMusicKit(
    var installed: Boolean = true,
) : AppleMusicSdk {
    val played = mutableListOf<Pair<AppleMusicKind, String>>()
    val songs = mutableListOf<List<String>>()
    var pauses = 0
    var resumes = 0
    var onTokensChanged: () -> Unit = {}
    var starts = true
    var audible = false
    override var onEvent: (AppleMusicEvent) -> Unit = {}

    override fun isPlaying() = audible

    override fun appInstalled() = installed

    override fun signInIntent(developerToken: String): Intent? = null

    override fun grant(data: Intent?): AppleMusicGrant = AppleMusicGrant.Failed

    override fun play(
        kind: AppleMusicKind,
        catalogId: String,
    ): Boolean {
        played += kind to catalogId
        return starts
    }

    override fun playSongs(catalogIds: List<String>): Boolean {
        songs += catalogIds
        return starts
    }

    override fun pause() {
        pauses++
    }

    override fun resume() {
        resumes++
    }

    override fun tokensChanged() {
        onTokensChanged()
    }
}
