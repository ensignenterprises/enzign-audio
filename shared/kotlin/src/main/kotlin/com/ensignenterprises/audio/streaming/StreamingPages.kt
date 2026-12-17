package com.ensignenterprises.audio.streaming

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The streaming services' own pages, each null when this build can't sign in to that service. */
internal data class StreamingPages(
    val spotify: (@Composable (Modifier) -> Unit)? = null,
    val appleMusic: (@Composable (Modifier) -> Unit)? = null,
)
