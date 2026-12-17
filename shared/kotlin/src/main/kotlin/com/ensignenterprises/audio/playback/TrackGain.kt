package com.ensignenterprises.audio.playback

import kotlin.math.pow

private const val MIN_GAIN = -24.0
private const val DECIBEL_DIVISOR = 20.0

internal fun trackMultiplier(gain: Double): Float =
    if (gain.isFinite()) {
        10.0.pow(gain.coerceIn(MIN_GAIN, 0.0) / DECIBEL_DIVISOR).toFloat()
    } else {
        1f
    }
