package com.ensignenterprises.audio.profile

import androidx.compose.runtime.Composable

internal class InviteSharing(
    val share: (String) -> Unit,
    val label: String = "Share link",
    val protect: @Composable () -> Unit = {},
)
