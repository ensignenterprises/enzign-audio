package com.ensignenterprises.audio.playback

/** One retry budget for an interruption. Only sustained playback earns another budget. */
internal class PlaybackRecovery {
    private var attempts = 0
    private var lastPosition = -1L
    private var lastAdvanceMs: Long? = null
    private var stableSinceMs: Long? = null

    fun reset() {
        attempts = 0
        suspendWatch()
    }

    fun suspendWatch() {
        lastPosition = -1L
        lastAdvanceMs = null
        stableSinceMs = null
    }

    fun retryDelayMs(): Long? {
        suspendWatch()
        return retryDelays.getOrNull(attempts++)
    }

    fun stalled(
        nowMs: Long,
        positionMs: Long,
        advancing: Boolean,
    ): Boolean {
        val previousAdvance = lastAdvanceMs ?: nowMs
        val moved = advancing && positionMs > lastPosition
        if (moved) {
            val since = stableSinceMs?.takeIf { nowMs - previousAdvance <= STABLE_TICK_GAP_MS } ?: nowMs
            stableSinceMs = since
            if (nowMs - since >= STABLE_PLAYBACK_MS) attempts = 0
        } else {
            stableSinceMs = null
        }
        val last = if (moved) nowMs else previousAdvance
        lastAdvanceMs = last
        lastPosition = positionMs
        return nowMs - last >= STALL_MS
    }
}

@Suppress("MagicNumber")
internal fun transientMediaStatus(code: Int): Boolean = code == 408 || code == 429 || code in 500..599

@Suppress("MagicNumber")
private val retryDelays = listOf(1000L, 2000L, 4000L)
private const val STALL_MS = 20_000L
private const val STABLE_PLAYBACK_MS = 10_000L
private const val STABLE_TICK_GAP_MS = 2_500L
