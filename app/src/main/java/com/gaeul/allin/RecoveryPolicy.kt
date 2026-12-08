package com.gaeul.allin

/** State is owned by the service's single worker; times use elapsed realtime. */
internal class RecoveryPolicy {
    private var healthFailures = 0
    private var startFailures = 0
    private var lastRecovery = -1L
    private var nextStart = 0L

    fun probeSucceeded() { healthFailures = 0 }

    fun probeFailed() {
        if (healthFailures < Int.MAX_VALUE) healthFailures++
    }

    fun failures(): Int = healthFailures

    fun mayRecover(now: Long): Boolean =
        healthFailures >= 3 && (lastRecovery < 0 || now - lastRecovery >= 120000L)

    fun recoveryStarted(now: Long) { lastRecovery = now }

    fun mayStart(now: Long): Boolean = now >= nextStart

    fun startFailed(now: Long): Long {
        if (startFailures < 4) startFailures++
        val delay = longArrayOf(2000L, 10000L, 30000L, 120000L)[startFailures - 1]
        nextStart = now + delay
        return delay
    }

    fun startSucceeded() { startFailures = 0; nextStart = 0 }

    fun resetStartBackoff() { startFailures = 0; nextStart = 0 }
}