package com.ensignenterprises.audio.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalProfileRemovalMenu =
    staticCompositionLocalOf<@Composable (String, () -> Unit, @Composable () -> Unit) -> Unit> {
        { _, _, content -> content() }
    }
