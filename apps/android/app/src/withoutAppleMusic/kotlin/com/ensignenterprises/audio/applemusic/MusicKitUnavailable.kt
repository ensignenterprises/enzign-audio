package com.ensignenterprises.audio.applemusic

import android.content.Context

/**
 * This build has no MusicKit for Android SDK: Apple ships it only behind an Apple Developer
 * sign-in and forbids republishing it, so only the publisher's release builds include it.
 * the app leaves Apple Music out.
 */
@Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
internal fun musicKit(
    context: Context,
    developerToken: String,
    userToken: () -> String?,
): AppleMusicSdk? = null
