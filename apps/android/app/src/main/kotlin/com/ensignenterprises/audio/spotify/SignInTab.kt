package com.ensignenterprises.audio.spotify

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

/** Opens Spotify's sign-in page in a Custom Tab, so the password goes to Spotify and never through this app. */
internal fun openSignInTab(
    context: Context,
    url: String,
) {
    CustomTabsIntent
        .Builder()
        .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
        .build()
        .launchUrl(context, Uri.parse(url))
}
