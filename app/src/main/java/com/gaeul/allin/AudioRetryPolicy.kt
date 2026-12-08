package com.gaeul.allin

/**
 * Bounded exponential backoff policy for experimental silent-audio keep-alive restarts.
 *
 * Allows transient audio focus interruptions to recover (2s -> 4s -> 8s -> 16s -> 32s, max 5
 * retries) while capping retry loops on permanently failing devices. External refreshes and
 * confirmed playback reset the budget; scheduled timer retries consume the budget without resetting.
 */
internal class AudioRetryPolicy {
    private var attempts = 0

    fun nextDelayMs(): Long {
        if (attempts >= DELAYS_MS.size) return -1L
        return DELAYS_MS[attempts++]
    }

    /** After exhausting fast exponential retries, allow slow background re-check rather than dying forever. */
    fun nextDelayWithExtendedMs(): Long {
        val fast = nextDelayMs()
        return if (fast > 0L) fast else EXTENDED_RECOVERY_DELAY_MS
    }

    fun onPlaying() { attempts = 0 }

    fun onExternalRefresh() { attempts = 0 }

    fun onCallOrFocusResumed() { attempts = 0 }

    fun reset() { attempts = 0 }

    fun attemptsUsed(): Int = attempts

    companion object {
        @JvmField
        val DELAYS_MS: LongArray = longArrayOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L)

        @JvmField
        val CALL_RESUME_DELAY_MS: Long = 15_000L

        @JvmField
        val EXTENDED_RECOVERY_DELAY_MS: Long = 60_000L
    }
}